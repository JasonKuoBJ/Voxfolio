package com.jasonkuo.dailyrecorder.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.min

/**
 * 基于系统 MediaCodec 的 AAC 编解码：
 *  - [wavToM4a]：16bit PCM WAV → AAC-LC M4A
 *  - [decodeToWav]：任意系统可解码的音频（M4A/AAC/MP3…）→ 16bit PCM WAV
 * 需在 IO 线程调用。
 */
object AacCodec {
    private const val TIMEOUT_US = 10_000L

    fun bitrateFor(sampleRate: Int, channels: Int): Int =
        (sampleRate * channels * 4).coerceIn(32_000, 192_000)

    fun wavToM4a(src: File, dst: File, bitrate: Int? = null, onProgress: (Float) -> Unit = {}) {
        val info = WavFile.readInfo(src) ?: throw IOException("Cannot read file: ${src.name}")
        if (!info.isPcm16) throw IOException("Only 16-bit PCM WAV is supported")
        if (info.dataSize <= 0) throw IOException("Audio is empty: ${src.name}")

        val targetBitrate = bitrate ?: bitrateFor(info.sampleRate, info.channels)
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, info.sampleRate, info.channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, targetBitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        }
        val tmp = File(dst.parentFile, dst.name + ".part")
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var track = -1

            RandomAccessFile(src, "r").use { raf ->
                raf.seek(info.dataOffset)
                val ba = info.blockAlign
                val chunk = ByteArray(32768 / ba * ba)
                var remaining = info.dataSize
                var frames = 0L
                var inputDone = false
                var outputDone = false
                val bufferInfo = MediaCodec.BufferInfo()

                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            val buf = codec.getInputBuffer(inIdx)!!
                            buf.clear()
                            val want = (min(min(buf.remaining(), chunk.size).toLong(), remaining).toInt() / ba) * ba
                            val n = if (want > 0) raf.read(chunk, 0, want) else -1
                            val pts = frames * 1_000_000L / info.sampleRate
                            if (n <= 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                buf.put(chunk, 0, n)
                                codec.queueInputBuffer(inIdx, 0, n, pts, 0)
                                frames += n / ba
                                remaining -= n
                                onProgress(1f - remaining.toFloat() / info.dataSize)
                            }
                        }
                    }

                    // 每次输入后循环排空所有可用输出缓冲，大幅加快长音频编码速度
                    while (!outputDone) {
                        val outIdx = codec.dequeueOutputBuffer(bufferInfo, if (inputDone) TIMEOUT_US else 0L)
                        when {
                            outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                track = muxer.addTrack(codec.outputFormat)
                                muxer.start()
                                muxerStarted = true
                            }
                            outIdx >= 0 -> {
                                val out = codec.getOutputBuffer(outIdx)!!
                                if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) bufferInfo.size = 0
                                if (bufferInfo.size > 0 && muxerStarted) {
                                    out.position(bufferInfo.offset)
                                    out.limit(bufferInfo.offset + bufferInfo.size)
                                    muxer.writeSampleData(track, out, bufferInfo)
                                }
                                codec.releaseOutputBuffer(outIdx, false)
                                if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                            }
                        }
                    }
                }
            }
            if (!muxerStarted) throw IOException("Encoding failed: no output produced")
            muxer.stop()
            muxerStarted = false
            muxer.release()
            muxer = null
            if (!tmp.renameTo(dst)) throw IOException("Cannot write file: ${dst.name}")
        } catch (e: Exception) {
            tmp.delete()
            throw if (e is IOException) e else IOException("M4A encoding failed: ${e.message}", e)
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            codec.release()
            muxer?.let {
                try { if (muxerStarted) it.stop() } catch (_: Exception) {}
                it.release()
            }
        }
    }

    fun decodeToWav(src: File, dst: File, onProgress: (Float) -> Unit = {}) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(src.absolutePath)
            val trackIndex = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No audio track found in: ${src.name}")
            extractor.selectTrack(trackIndex)
            val inFormat = extractor.getTrackFormat(trackIndex)
            val mime = inFormat.getString(MediaFormat.KEY_MIME)!!
            var sampleRate = inFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val durationUs = if (inFormat.containsKey(MediaFormat.KEY_DURATION)) inFormat.getLong(MediaFormat.KEY_DURATION) else 0L

            val c = MediaCodec.createDecoderByType(mime)
            codec = c
            c.configure(inFormat, null, null, 0)
            c.start()

            var written = 0L
            BufferedOutputStream(FileOutputStream(dst), 256 * 1024).use { out ->
                out.write(WavFile.header(sampleRate, channels, 16, 0))
                val bufferInfo = MediaCodec.BufferInfo()
                var bytes = ByteArray(16 * 1024)
                var inputDone = false
                var outputDone = false
                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = c.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            val buf = c.getInputBuffer(inIdx)!!
                            val size = extractor.readSampleData(buf, 0)
                            if (size < 0) {
                                c.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                c.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val outIdx = c.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val f = c.outputFormat
                            sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            if (f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                f.getInteger(MediaFormat.KEY_PCM_ENCODING) != android.media.AudioFormat.ENCODING_PCM_16BIT
                            ) throw IOException("Unsupported decoder output format")
                        }
                        outIdx >= 0 -> {
                            if (bufferInfo.size > 0) {
                                val buf = c.getOutputBuffer(outIdx)!!
                                buf.position(bufferInfo.offset)
                                buf.limit(bufferInfo.offset + bufferInfo.size)
                                if (bytes.size < bufferInfo.size) bytes = ByteArray(bufferInfo.size)
                                buf.get(bytes, 0, bufferInfo.size)
                                out.write(bytes, 0, bufferInfo.size)
                                written += bufferInfo.size
                                if (durationUs > 0) onProgress((bufferInfo.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 1f))
                            }
                            c.releaseOutputBuffer(outIdx, false)
                            if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                    }
                }
            }
            // 解码后才知道最终的采样率/声道，重写完整的 WAV 头
            RandomAccessFile(dst, "rw").use { raf ->
                raf.seek(0)
                raf.write(WavFile.header(sampleRate, channels, 16, written))
            }
            onProgress(1f)
        } catch (e: Exception) {
            dst.delete()
            throw if (e is IOException) e else IOException("Decoding failed: ${e.message}", e)
        } finally {
            codec?.let {
                try { it.stop() } catch (_: Exception) {}
                it.release()
            }
            extractor.release()
        }
    }

    /** 毫秒级读取 M4A 时长（无需解码）。 */
    fun readDurationMs(src: File): Long {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(src.absolutePath)
            val idx = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return 0L
            val fmt = extractor.getTrackFormat(idx)
            if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) / 1000L else 0L
        } catch (_: Exception) {
            0L
        } finally {
            extractor.release()
        }
    }

    /**
     * 零磁盘写入直接从 M4A 提取波形峰值：
     * - 3 分钟以内：全量内存流式解码（< 0.5s）；
     * - 超过 3 分钟：按桶均匀 seek 跳采，1 小时以上长音频也能在 1 秒内出波形。
     */
    fun extractPeaks(src: File, buckets: Int, onProgress: (Float) -> Unit = {}): FloatArray {
        if (buckets <= 0) return FloatArray(0)
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(src.absolutePath)
            val trackIndex = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return FloatArray(0)
            extractor.selectTrack(trackIndex)
            val inFormat = extractor.getTrackFormat(trackIndex)
            val mime = inFormat.getString(MediaFormat.KEY_MIME) ?: return FloatArray(0)
            val durationUs = if (inFormat.containsKey(MediaFormat.KEY_DURATION)) inFormat.getLong(MediaFormat.KEY_DURATION) else 0L
            var channels = if (inFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 1

            val c = MediaCodec.createDecoderByType(mime)
            codec = c
            c.configure(inFormat, null, null, 0)
            c.start()

            val result = FloatArray(buckets)
            val bufferInfo = MediaCodec.BufferInfo()

            if (durationUs > 180_000_000L) {
                // 长音频（> 3 分钟）：均匀跳采，避免全量解码耗时过长
                val sampleWindows = min(buckets, 600)
                for (w in 0 until sampleWindows) {
                    val targetUs = durationUs * w / sampleWindows
                    extractor.seekTo(targetUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    c.flush()
                    var peak = 0f
                    var fed = 0
                    var drained = 0
                    while (fed < 3 && drained < 4) {
                        val inIdx = c.dequeueInputBuffer(5_000L)
                        if (inIdx >= 0) {
                            val buf = c.getInputBuffer(inIdx)!!
                            val sz = extractor.readSampleData(buf, 0)
                            if (sz < 0) break
                            c.queueInputBuffer(inIdx, 0, sz, extractor.sampleTime, 0)
                            extractor.advance()
                            fed++
                        }
                        while (true) {
                            val outIdx = c.dequeueOutputBuffer(bufferInfo, 2_000L)
                            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                                val f = c.outputFormat
                                if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                }
                            } else if (outIdx >= 0) {
                                if (bufferInfo.size > 0) {
                                    val outBuf = c.getOutputBuffer(outIdx)!!
                                    val p = scanPeak(outBuf, bufferInfo.offset, bufferInfo.size, channels, stride = 4)
                                    if (p > peak) peak = p
                                }
                                c.releaseOutputBuffer(outIdx, false)
                                drained++
                            } else break
                        }
                    }
                    val startB = w * buckets / sampleWindows
                    val endB = ((w + 1) * buckets / sampleWindows).coerceAtLeast(startB + 1).coerceAtMost(buckets)
                    for (b in startB until endB) result[b] = peak
                    if (w % 20 == 0) onProgress(w.toFloat() / sampleWindows)
                }
            } else {
                // 短音频（≤ 3 分钟）：全量内存流式解码，零磁盘 I/O
                var inputDone = false
                var outputDone = false
                val totalUs = durationUs.coerceAtLeast(1L)
                var lastPct = 0
                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = c.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            val buf = c.getInputBuffer(inIdx)!!
                            val sz = extractor.readSampleData(buf, 0)
                            if (sz < 0) {
                                c.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                c.queueInputBuffer(inIdx, 0, sz, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    while (!outputDone) {
                        val outIdx = c.dequeueOutputBuffer(bufferInfo, if (inputDone) TIMEOUT_US else 0L)
                        when {
                            outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                val f = c.outputFormat
                                if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                }
                            }
                            outIdx >= 0 -> {
                                if (bufferInfo.size > 0) {
                                    val outBuf = c.getOutputBuffer(outIdx)!!
                                    val peak = scanPeak(outBuf, bufferInfo.offset, bufferInfo.size, channels, stride = 4)
                                    val b = ((bufferInfo.presentationTimeUs.coerceAtLeast(0L) * buckets) / totalUs)
                                        .toInt().coerceIn(0, buckets - 1)
                                    if (peak > result[b]) result[b] = peak
                                    val pct = ((bufferInfo.presentationTimeUs * 100) / totalUs).toInt().coerceIn(0, 100)
                                    if (pct >= lastPct + 5) {
                                        lastPct = pct
                                        onProgress(pct / 100f)
                                    }
                                }
                                c.releaseOutputBuffer(outIdx, false)
                                if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                            }
                        }
                    }
                }
            }

            val max = result.maxOrNull() ?: 0f
            if (max > 0f) for (i in result.indices) result[i] = result[i] / max
            onProgress(1f)
            return result
        } catch (_: Exception) {
            return FloatArray(0)
        } finally {
            codec?.let {
                try { it.stop() } catch (_: Exception) {}
                it.release()
            }
            extractor.release()
        }
    }

    /**
     * 无损高速剪裁 M4A：直接按时间拷贝 AAC 数据包，无需解码与重新编码（1 小时音频 < 0.3 秒完成）。
     */
    fun trimM4aFast(src: File, dst: File, startMs: Long, endMs: Long) {
        val extractor = MediaExtractor()
        val tmp = File(dst.parentFile, dst.name + ".part")
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            extractor.setDataSource(src.absolutePath)
            val trackIndex = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No audio track found")
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            val maxSize = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(64 * 1024)
            } else 256 * 1024

            muxer = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outTrack = muxer.addTrack(format)
            muxer.start()
            muxerStarted = true

            val startUs = startMs * 1000L
            val endUs = endMs * 1000L
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val buf = ByteBuffer.allocate(maxSize)
            val info = MediaCodec.BufferInfo()
            var basePts = -1L
            var written = 0

            while (true) {
                buf.clear()
                val size = extractor.readSampleData(buf, 0)
                if (size < 0) break
                val pts = extractor.sampleTime
                if (pts < 0) break
                if (pts > endUs) break
                if (pts >= startUs) {
                    if (basePts < 0) basePts = pts
                    info.offset = 0
                    info.size = size
                    info.presentationTimeUs = (pts - basePts).coerceAtLeast(0L)
                    info.flags = extractor.sampleFlags
                    buf.position(0)
                    buf.limit(size)
                    muxer.writeSampleData(outTrack, buf, info)
                    written++
                }
                extractor.advance()
            }
            if (written == 0) throw IOException("Empty trim range")
            muxer.stop()
            muxerStarted = false
            muxer.release()
            muxer = null
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) throw IOException("Failed to write trimmed M4A")
        } catch (e: Exception) {
            tmp.delete()
            throw if (e is IOException) e else IOException("Fast trim failed: ${e.message}", e)
        } finally {
            muxer?.let {
                try { if (muxerStarted) it.stop() } catch (_: Exception) {}
                it.release()
            }
            extractor.release()
        }
    }

    /**
     * 无损高速拼接 M4A：当所有输入均为相同采样率、声道数与编解码配置的 AAC M4A 时，
     * 直接按顺序拷贝数据包并顺延时间戳，无需解码/重编码，零音质损耗。
     * 若参数不一致则返回 null，由调用方回退到解码重编码流程。
     * 成功时返回每段音频实际写入的时长（毫秒），供后续写入章节。
     */
    fun concatM4aFast(
        sources: List<File>,
        dst: File,
        onProgress: (Float) -> Unit = {},
    ): List<Long>? {
        if (sources.size < 2) return null
        if (sources.any { !it.extension.equals("m4a", ignoreCase = true) }) return null

        // 第一步：探测所有文件的音轨格式，确认参数完全一致
        var baseFormat: MediaFormat? = null
        var baseSampleRate = 0
        var baseChannels = 0
        var baseCsd0: ByteArray? = null
        var maxInputSize = 256 * 1024

        for (src in sources) {
            val probe = MediaExtractor()
            try {
                probe.setDataSource(src.absolutePath)
                val trackIndex = (0 until probe.trackCount).firstOrNull {
                    probe.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                } ?: return null
                val fmt = probe.getTrackFormat(trackIndex)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: return null
                if (mime != MediaFormat.MIMETYPE_AUDIO_AAC) return null
                val sr = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else return null
                val ch = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else return null
                val csdBuf = fmt.getByteBuffer("csd-0") ?: return null
                val csd = ByteArray(csdBuf.remaining()).also { csdBuf.duplicate().get(it) }
                if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    maxInputSize = maxOf(maxInputSize, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                }
                if (baseFormat == null) {
                    baseFormat = fmt
                    baseSampleRate = sr
                    baseChannels = ch
                    baseCsd0 = csd
                } else if (sr != baseSampleRate || ch != baseChannels || !csd.contentEquals(baseCsd0)) {
                    return null
                }
            } catch (_: Exception) {
                return null
            } finally {
                probe.release()
            }
        }
        val outFormat = baseFormat ?: return null

        // 第二步：逐段直拷 AAC 数据包
        val tmp = File(dst.parentFile, dst.name + ".part")
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        val frameDurationUs = (1024L * 1_000_000L) / baseSampleRate.coerceAtLeast(8000)
        val durationsMs = ArrayList<Long>(sources.size)

        try {
            muxer = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outTrack = muxer.addTrack(outFormat)
            muxer.start()
            muxerStarted = true

            val buf = ByteBuffer.allocate(maxInputSize)
            val info = MediaCodec.BufferInfo()
            var ptsOffsetUs = 0L
            var prevWrittenPts = -1L

            sources.forEachIndexed { idx, src ->
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(src.absolutePath)
                    val trackIndex = (0 until extractor.trackCount).first {
                        extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                    }
                    extractor.selectTrack(trackIndex)

                    var firstPts = -1L
                    var lastWrittenPts = -1L
                    var written = 0
                    while (true) {
                        buf.clear()
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) break
                        val pts = extractor.sampleTime
                        if (pts < 0) break
                        if (firstPts < 0) firstPts = pts
                        var outPts = ptsOffsetUs + (pts - firstPts).coerceAtLeast(0L)
                        if (prevWrittenPts >= 0 && outPts <= prevWrittenPts) {
                            outPts = prevWrittenPts + frameDurationUs
                        }
                        info.offset = 0
                        info.size = size
                        info.presentationTimeUs = outPts
                        info.flags = extractor.sampleFlags
                        buf.position(0)
                        buf.limit(size)
                        muxer.writeSampleData(outTrack, buf, info)
                        prevWrittenPts = outPts
                        lastWrittenPts = outPts
                        written++
                        extractor.advance()
                    }
                    val segDurUs = if (written > 0 && lastWrittenPts >= ptsOffsetUs) {
                        (lastWrittenPts - ptsOffsetUs) + frameDurationUs
                    } else {
                        frameDurationUs
                    }
                    durationsMs += (segDurUs / 1000L).coerceAtLeast(1L)
                    if (lastWrittenPts >= 0) {
                        ptsOffsetUs = lastWrittenPts + frameDurationUs
                    }
                } finally {
                    extractor.release()
                }
                onProgress((idx + 1).toFloat() / sources.size)
            }

            if (prevWrittenPts < 0) throw IOException("No audio samples written")
            muxer.stop()
            muxerStarted = false
            muxer.release()
            muxer = null
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) throw IOException("Failed to write merged M4A")
            return durationsMs
        } catch (e: Exception) {
            tmp.delete()
            throw if (e is IOException) e else IOException("Fast concat failed: ${e.message}", e)
        } finally {
            muxer?.let {
                try { if (muxerStarted) it.stop() } catch (_: Exception) {}
                it.release()
            }
        }
    }

    internal data class AdtsHeader(
        val profile: Int,
        val freqIdx: Int,
        val sampleRate: Int,
        val channels: Int,
        val headerSize: Int,
        val frameLength: Int,
    ) {
        val payloadLength: Int get() = frameLength - headerSize
    }

    private val ADTS_SAMPLE_RATES = intArrayOf(
        96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350
    )

    internal fun parseAdtsHeader(hdr: ByteArray, offset: Int = 0): AdtsHeader? {
        if (hdr.size - offset < 7) return null
        val b0 = hdr[offset].toInt() and 0xFF
        val b1 = hdr[offset + 1].toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xF0) != 0xF0) return null
        val protectionAbsent = (b1 and 0x01) == 1
        val headerSize = if (protectionAbsent) 7 else 9
        val b2 = hdr[offset + 2].toInt() and 0xFF
        val b3 = hdr[offset + 3].toInt() and 0xFF
        val b4 = hdr[offset + 4].toInt() and 0xFF
        val b5 = hdr[offset + 5].toInt() and 0xFF
        val profile = ((b2 ushr 6) and 0x03) + 1
        val freqIdx = (b2 ushr 2) and 0x0F
        val sampleRate = ADTS_SAMPLE_RATES.getOrNull(freqIdx) ?: return null
        val channels = ((b2 and 0x01) shl 2) or ((b3 ushr 6) and 0x03)
        if (channels <= 0 || channels > 2) return null
        val frameLen = ((b3 and 0x03) shl 11) or (b4 shl 3) or ((b5 ushr 5) and 0x07)
        if (frameLen < headerSize) return null
        return AdtsHeader(
            profile = profile,
            freqIdx = freqIdx,
            sampleRate = sampleRate,
            channels = channels,
            headerSize = headerSize,
            frameLength = frameLen,
        )
    }

    /** 构造标准 2 字节 MPEG-4 AAC AudioSpecificConfig（csd-0）。 */
    internal fun buildAacCsd0(profile: Int, freqIdx: Int, chanCfg: Int): ByteArray = byteArrayOf(
        ((profile shl 3) or (freqIdx ushr 1)).toByte(),
        (((freqIdx and 0x01) shl 7) or (chanCfg shl 3)).toByte(),
    )

    private fun readFully(input: java.io.InputStream, dst: ByteArray, offset: Int, length: Int): Boolean {
        var pos = offset
        val end = offset + length
        while (pos < end) {
            val n = input.read(dst, pos, end - pos)
            if (n <= 0) return false
            pos += n
        }
        return true
    }

    /**
     * 将抗崩溃的 ADTS AAC 暂存流无损极速封装为标准 M4A（直接解析 ADTS 帧并打包，无需重编码）：
     * - 避免 MediaExtractor 读取 ADTS 时将 is-adts 等私有键带入 MediaMuxer 导致部分设备时长为 0 或无法播放；
     * - 生成干净的标准 AAC-LC MP4/M4A 轨配置（含规范 2 字节 csd-0）与严格单调的帧时间戳。
     */
    fun adtsToM4a(adtsFile: File, dst: File) {
        val tmp = File(dst.parentFile, dst.name + ".part")
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            BufferedInputStream(FileInputStream(adtsFile), 64 * 1024).use { input ->
                val hdrBuf = ByteArray(7)
                var payloadBuf = ByteArray(4096)
                val info = MediaCodec.BufferInfo()
                var outTrack = -1
                var sampleRate = 0
                var frameIndex = 0L

                while (readFully(input, hdrBuf, 0, 7)) {
                    val h = parseAdtsHeader(hdrBuf) ?: break
                    // 若存在 2 字节 CRC（protection_absent == 0），跳过剩余头部字节
                    if (h.headerSize > 7) {
                        val extra = ByteArray(h.headerSize - 7)
                        if (!readFully(input, extra, 0, extra.size)) break
                    }
                    val payloadLen = h.payloadLength
                    if (payloadLen <= 0) continue
                    if (payloadBuf.size < payloadLen) payloadBuf = ByteArray(payloadLen)
                    if (!readFully(input, payloadBuf, 0, payloadLen)) break

                    if (!muxerStarted) {
                        sampleRate = h.sampleRate
                        val csd0 = buildAacCsd0(h.profile, h.freqIdx, h.channels)
                        val outFormat = MediaFormat.createAudioFormat(
                            MediaFormat.MIMETYPE_AUDIO_AAC,
                            h.sampleRate,
                            h.channels,
                        ).apply {
                            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                            setByteBuffer("csd-0", ByteBuffer.wrap(csd0))
                            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(64 * 1024, payloadLen * 2))
                        }
                        muxer = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                        outTrack = muxer!!.addTrack(outFormat)
                        muxer!!.start()
                        muxerStarted = true
                    }

                    val ptsUs = (frameIndex * 1024L * 1_000_000L) / sampleRate
                    info.offset = 0
                    info.size = payloadLen
                    info.presentationTimeUs = ptsUs
                    info.flags = MediaCodec.BUFFER_FLAG_KEY_FRAME
                    muxer!!.writeSampleData(outTrack, ByteBuffer.wrap(payloadBuf, 0, payloadLen), info)
                    frameIndex++
                }
                if (frameIndex == 0L || !muxerStarted) {
                    throw IOException("Empty or invalid ADTS stream")
                }
            }
            muxer!!.stop()
            muxerStarted = false
            muxer!!.release()
            muxer = null
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) throw IOException("Failed to write M4A file")
        } catch (e: Exception) {
            tmp.delete()
            throw if (e is IOException) e else IOException("ADTS remux failed: ${e.message}", e)
        } finally {
            muxer?.let {
                try { if (muxerStarted) it.stop() } catch (_: Exception) {}
                it.release()
            }
        }
    }

    private fun scanPeak(buf: ByteBuffer, offset: Int, size: Int, channels: Int, stride: Int): Float {
        val ba = (channels.coerceAtLeast(1)) * 2
        val step = ba * stride.coerceAtLeast(1)
        var peak = 0
        var p = offset
        val limit = offset + size
        while (p + 2 <= limit) {
            val lo = buf.get(p).toInt() and 0xff
            val hi = buf.get(p + 1).toInt()
            val sample = (hi shl 8) or lo
            val a = abs(sample)
            if (a > peak) peak = a
            p += step
        }
        return peak / 32768f
    }
}
