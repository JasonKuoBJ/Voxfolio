package com.jasonkuo.dailyrecorder.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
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
        val info = WavFile.readInfo(src) ?: throw IOException("无法读取：${src.name}")
        if (!info.isPcm16) throw IOException("仅支持 16 位 PCM WAV")
        if (info.dataSize <= 0) throw IOException("音频为空：${src.name}")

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
            if (!muxerStarted) throw IOException("编码失败：没有输出数据")
            muxer.stop()
            muxerStarted = false
            muxer.release()
            muxer = null
            if (!tmp.renameTo(dst)) throw IOException("无法写入：${dst.name}")
        } catch (e: Exception) {
            tmp.delete()
            throw if (e is IOException) e else IOException("M4A 编码失败：${e.message}", e)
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
            } ?: throw IOException("文件中没有音轨：${src.name}")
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
                            ) throw IOException("不支持的解码输出格式")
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
            throw if (e is IOException) e else IOException("解码失败：${e.message}", e)
        } finally {
            codec?.let {
                try { it.stop() } catch (_: Exception) {}
                it.release()
            }
            extractor.release()
        }
    }
}
