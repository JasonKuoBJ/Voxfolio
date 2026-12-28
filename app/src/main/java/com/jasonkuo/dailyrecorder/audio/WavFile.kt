package com.jasonkuo.dailyrecorder.audio

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

data class WavInfo(
    val audioFormat: Int,
    val channels: Int,
    val sampleRate: Int,
    val bitsPerSample: Int,
    val dataOffset: Long,
    val dataSize: Long,
    val declaredDataSize: Long,
) {
    val blockAlign: Int get() = channels * bitsPerSample / 8
    val byteRate: Int get() = sampleRate * blockAlign
    val durationMs: Long get() = if (byteRate == 0) 0 else dataSize * 1000 / byteRate
    val isPcm16: Boolean get() = audioFormat == 1 && bitsPerSample == 16 && channels > 0
}

/** WAV 读写、剪裁、拼接、波形提取。全部为纯 Kotlin 实现，需在 IO 线程调用。 */
object WavFile {
    const val HEADER_SIZE = 44
    private const val CHUNK = 64 * 1024

    fun header(sampleRate: Int, channels: Int, bitsPerSample: Int, dataSize: Long): ByteArray {
        val blockAlign = channels * bitsPerSample / 8
        return ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt((36 + dataSize).toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(sampleRate * blockAlign)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize.toInt())
        }.array()
    }

    fun readInfo(file: File): WavInfo? {
        try {
            RandomAccessFile(file, "r").use { raf ->
                val len = raf.length()
                if (len < 12) return null
                val b4 = ByteArray(4)
                raf.readFully(b4)
                if (String(b4, Charsets.US_ASCII) != "RIFF") return null
                raf.skipBytes(4)
                raf.readFully(b4)
                if (String(b4, Charsets.US_ASCII) != "WAVE") return null

                var pos = 12L
                var fmt: IntArray? = null // format, channels, sampleRate, bits
                while (pos + 8 <= len) {
                    raf.seek(pos)
                    raf.readFully(b4)
                    val id = String(b4, Charsets.US_ASCII)
                    val size = readUInt32(raf)
                    when (id) {
                        "fmt " -> {
                            val f = ByteArray(16)
                            raf.readFully(f)
                            val bb = ByteBuffer.wrap(f).order(ByteOrder.LITTLE_ENDIAN)
                            val format = bb.short.toInt() and 0xffff
                            val ch = bb.short.toInt() and 0xffff
                            val rate = bb.int
                            bb.int // byteRate
                            bb.short // blockAlign
                            val bits = bb.short.toInt() and 0xffff
                            fmt = intArrayOf(format, ch, rate, bits)
                        }
                        "data" -> {
                            val f = fmt ?: return null
                            val offset = pos + 8
                            val available = len - offset
                            var actual = if (size == 0L || size > available) available else size
                            val ba = f[1] * f[3] / 8
                            if (ba > 0) actual = actual / ba * ba
                            return WavInfo(f[0], f[1], f[2], f[3], offset, actual, size)
                        }
                    }
                    pos += 8 + size + (size and 1L)
                }
                return null
            }
        } catch (e: IOException) {
            return null
        }
    }

    /** 回填 44 字节标准头中的 RIFF / data 长度。 */
    fun patchSizes(file: File, dataSize: Long) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(4)
            raf.write(le32(36 + dataSize))
            raf.seek(40)
            raf.write(le32(dataSize))
        }
    }

    /** App 被强杀时 WAV 头的长度可能是 0，这里根据文件实际大小修复。 */
    fun repairIfNeeded(file: File) {
        val info = readInfo(file) ?: return
        if (info.dataOffset == HEADER_SIZE.toLong() && info.declaredDataSize != info.dataSize) {
            try { patchSizes(file, info.dataSize) } catch (_: IOException) {}
        }
    }

    /** 截取 [startMs, endMs) 区间到新文件，可选施加线性软件增益（带软限幅防破音）。 */
    fun trim(src: File, dst: File, startMs: Long, endMs: Long, gain: Float = 1.0f) {
        val info = readInfo(src) ?: throw IOException("Unrecognized audio file")
        val ba = info.blockAlign
        if (ba <= 0) throw IOException("Invalid audio format")
        val startByte = (info.byteRate.toLong() * startMs / 1000) / ba * ba
        val endByte = min(info.dataSize, (info.byteRate.toLong() * endMs / 1000) / ba * ba)
        if (endByte <= startByte) throw IOException("Invalid trim range")
        val length = endByte - startByte
        val applyGain = gain != 1.0f && info.isPcm16

        try {
            RandomAccessFile(src, "r").use { raf ->
                BufferedOutputStream(FileOutputStream(dst), CHUNK).use { out ->
                    out.write(header(info.sampleRate, info.channels, info.bitsPerSample, length))
                    raf.seek(info.dataOffset + startByte)
                    val buf = ByteArray(CHUNK)
                    var remaining = length
                    while (remaining > 0) {
                        val n = raf.read(buf, 0, min(buf.size.toLong(), remaining).toInt())
                        if (n <= 0) break
                        if (applyGain) {
                            AudioGain.applyToPcm16Bytes(buf, n, gain)
                        }
                        out.write(buf, 0, n)
                        remaining -= n
                    }
                }
            }
        } catch (e: Exception) {
            dst.delete()
            throw e
        }
    }

    /**
     * 按列表顺序拼接。输出格式以第一段为准；若后续片段采样率/声道不同，会自动转换。
     */
    fun concat(sources: List<File>, dst: File, onProgress: (Float) -> Unit = {}) {
        if (sources.isEmpty()) throw IOException("No files to concatenate")
        val infos = sources.map { f -> readInfo(f) ?: throw IOException("Cannot read file: ${f.name}") }
        infos.forEachIndexed { i, info ->
            if (!info.isPcm16) throw IOException("Unsupported format (only 16-bit PCM WAV): ${sources[i].name}")
        }
        val target = infos.first()
        val totalIn = infos.sumOf { it.dataSize }.coerceAtLeast(1)
        var processedIn = 0L
        var written = 0L
        dst.parentFile?.mkdirs()
        try {
            BufferedOutputStream(FileOutputStream(dst), 256 * 1024).use { out ->
                out.write(header(target.sampleRate, target.channels, 16, 0))
                sources.forEachIndexed { idx, src ->
                    val info = infos[idx]
                    val base = processedIn
                    val progress: (Long) -> Unit = { done -> onProgress((base + done).toFloat() / totalIn) }
                    written += if (info.sampleRate == target.sampleRate && info.channels == target.channels) {
                        copyData(src, info, out, progress)
                    } else {
                        convertData(src, info, target.sampleRate, target.channels, out, progress)
                    }
                    processedIn += info.dataSize
                }
            }
            patchSizes(dst, written)
        } catch (e: Exception) {
            dst.delete()
            throw e
        }
        onProgress(1f)
    }

    /** 提取用于绘制波形的峰值（0..1）。长音频自动采用分段跳采，百兆 WAV 也能瞬间完成。 */
    fun peaks(file: File, buckets: Int): FloatArray {
        val info = readInfo(file) ?: return FloatArray(0)
        if (!info.isPcm16 || buckets <= 0) return FloatArray(0)
        val result = FloatArray(buckets)
        val ba = info.blockAlign
        val totalFrames = info.dataSize / ba
        if (totalFrames <= 0) return result
        val perBucket = totalFrames.toDouble() / buckets

        RandomAccessFile(file, "r").use { raf ->
            if (perBucket > 128.0) {
                // 长音频快速跳采：每个桶读取最多 64 帧样本，避免扫描数百 MB 全文
                val sampleFrames = 64
                val buf = ByteArray(ba * sampleFrames)
                for (b in 0 until buckets) {
                    val startFrame = (b * perBucket).toLong().coerceIn(0, totalFrames - 1)
                    val wantFrames = min(sampleFrames.toLong(), totalFrames - startFrame).toInt()
                    val wantBytes = wantFrames * ba
                    raf.seek(info.dataOffset + startFrame * ba)
                    val n = raf.read(buf, 0, wantBytes)
                    var peak = 0f
                    var p = 0
                    while (p + ba <= n) {
                        val v = abs(sampleAt(buf, p)) / 32768f
                        if (v > peak) peak = v
                        p += ba
                    }
                    result[b] = peak
                }
            } else {
                raf.seek(info.dataOffset)
                val buf = ByteArray(ba * 8192)
                var remaining = info.dataSize
                var frame = 0L
                while (remaining > 0) {
                    val want = (min(buf.size.toLong(), remaining).toInt() / ba) * ba
                    if (want <= 0) break
                    val n = raf.read(buf, 0, want)
                    if (n <= 0) break
                    remaining -= n
                    var p = 0
                    while (p + ba <= n) {
                        val v = abs(sampleAt(buf, p)) / 32768f
                        val b = min(buckets - 1, (frame / perBucket).toInt())
                        if (v > result[b]) result[b] = v
                        frame++
                        p += ba
                    }
                }
            }
        }
        val max = result.maxOrNull() ?: 0f
        if (max > 0f) for (i in result.indices) result[i] = result[i] / max
        return result
    }

    // ---------------- 内部工具 ----------------

    private fun copyData(src: File, info: WavInfo, out: OutputStream, progress: (Long) -> Unit): Long {
        var copied = 0L
        RandomAccessFile(src, "r").use { raf ->
            raf.seek(info.dataOffset)
            val buf = ByteArray(CHUNK)
            var remaining = info.dataSize
            while (remaining > 0) {
                val n = raf.read(buf, 0, min(buf.size.toLong(), remaining).toInt())
                if (n <= 0) break
                out.write(buf, 0, n)
                remaining -= n
                copied += n
                progress(copied)
            }
        }
        return copied
    }

    /** 声道转换 + 线性插值重采样（流式处理，内存占用固定）。 */
    private fun convertData(
        src: File, info: WavInfo, tRate: Int, tCh: Int,
        out: OutputStream, progress: (Long) -> Unit,
    ): Long {
        val sCh = info.channels
        val ba = info.blockAlign
        val step = info.sampleRate.toDouble() / tRate
        val chunkFrames = 4096
        val inBytes = ByteArray(chunkFrames * ba)
        val buf = ShortArray((chunkFrames + 1) * tCh)
        var bufFrames = 0
        var chunkStart = 0L
        var outIndex = 0L
        var written = 0L
        var readTotal = 0L

        val outBytes = ByteArray(16 * 1024)
        var outPos = 0
        fun emit(s: Int) {
            if (outPos + 2 > outBytes.size) {
                out.write(outBytes, 0, outPos)
                outPos = 0
            }
            outBytes[outPos++] = (s and 0xff).toByte()
            outBytes[outPos++] = ((s shr 8) and 0xff).toByte()
        }

        RandomAccessFile(src, "r").use { raf ->
            raf.seek(info.dataOffset)
            var remaining = info.dataSize
            while (remaining > 0) {
                val want = (min(inBytes.size.toLong(), remaining).toInt() / ba) * ba
                if (want <= 0) break
                val n = raf.read(inBytes, 0, want)
                if (n <= 0) break
                remaining -= n
                readTotal += n
                val frames = n / ba
                for (f in 0 until frames) {
                    val fb = f * ba
                    val dstBase = bufFrames * tCh
                    if (tCh == 1 && sCh > 1) {
                        var sum = 0
                        for (c in 0 until sCh) sum += sampleAt(inBytes, fb + c * 2)
                        buf[dstBase] = (sum / sCh).toShort()
                    } else {
                        for (c in 0 until tCh) buf[dstBase + c] = sampleAt(inBytes, fb + min(c, sCh - 1) * 2).toShort()
                    }
                    bufFrames++
                }
                while (true) {
                    val pos = outIndex * step
                    val ip = floor(pos).toLong()
                    val i = (ip - chunkStart).toInt()
                    if (i + 1 >= bufFrames) break
                    val frac = pos - ip
                    for (c in 0 until tCh) {
                        val a = buf[i * tCh + c].toInt()
                        val b = buf[(i + 1) * tCh + c].toInt()
                        emit((a + (b - a) * frac).roundToInt().coerceIn(-32768, 32767))
                    }
                    outIndex++
                    written += tCh * 2
                }
                if (bufFrames > 1) {
                    val keep = bufFrames - 1
                    for (c in 0 until tCh) buf[c] = buf[keep * tCh + c]
                    chunkStart += keep
                    bufFrames = 1
                }
                progress(readTotal)
            }
        }
        if (outPos > 0) out.write(outBytes, 0, outPos)
        return written
    }

    private fun sampleAt(bytes: ByteArray, i: Int): Int =
        (bytes[i + 1].toInt() shl 8) or (bytes[i].toInt() and 0xff)

    private fun readUInt32(raf: RandomAccessFile): Long {
        val b = ByteArray(4)
        raf.readFully(b)
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
    }

    private fun le32(v: Long): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v.toInt()).array()
}
