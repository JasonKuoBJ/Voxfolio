package com.jasonkuo.dailyrecorder.audio

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import java.io.File
import kotlin.math.log10
import kotlin.math.min

/** 录音器统一接口，支持实时写入 WAV 或实时编码写入 M4A。 */
interface AudioRecorder {
    val sampleRate: Int
    val channels: Int
    var paused: Boolean
    val level: Float
    val durationMs: Long
    fun start(): Boolean
    fun stop(): File
}

/**
 * 实时将 AudioRecord 采集的 PCM 通过系统 MediaCodec (AAC-LC) + MediaMuxer 直接写入 M4A。
 * 相比先录 WAV 再事后转码，停止录音后可在 0.2 秒内完成保存（即使录了数小时）。
 */
class M4aRecorder(
    private val file: File,
    private val preferredDevice: AudioDeviceInfo?,
    private val candidateRates: IntArray,
    private val preferStereo: Boolean = false,
    private val bitrateProvider: (sampleRate: Int, channels: Int) -> Int,
    private val audioSource: Int = MediaRecorder.AudioSource.MIC,
) : AudioRecorder {

    override var sampleRate: Int = 0
        private set
    override var channels: Int = 1
        private set

    @Volatile override var paused = false
    @Volatile override var level: Float = 0f
        private set
    @Volatile private var totalFrames = 0L
    @Volatile private var running = false
    @Volatile private var hasAudioData = false

    private var record: AudioRecord? = null
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var muxerStarted = false
    private var trackIndex = -1
    private var thread: Thread? = null

    override val durationMs: Long
        get() = if (sampleRate == 0) 0 else totalFrames * 1000L / sampleRate

    @SuppressLint("MissingPermission")
    override fun start(): Boolean {
        val channelConfigs = if (preferStereo) {
            listOf(AudioFormat.CHANNEL_IN_STEREO to 2, AudioFormat.CHANNEL_IN_MONO to 1)
        } else {
            listOf(AudioFormat.CHANNEL_IN_MONO to 1)
        }
        outer@ for ((chConfig, chCount) in channelConfigs) {
            for (rate in candidateRates) {
                val minBuf = AudioRecord.getMinBufferSize(
                    rate, chConfig, AudioFormat.ENCODING_PCM_16BIT
                )
                if (minBuf <= 0) continue
                val bufSize = maxOf(minBuf * 2, rate / 5 * 2 * chCount)
                val r = try {
                    AudioRecord(audioSource, rate, chConfig, AudioFormat.ENCODING_PCM_16BIT, bufSize)
                } catch (_: Exception) {
                    null
                } ?: continue
                if (r.state != AudioRecord.STATE_INITIALIZED) {
                    r.release()
                    continue
                }
                preferredDevice?.let { r.setPreferredDevice(it) }
                record = r
                sampleRate = rate
                channels = chCount
                break@outer
            }
        }
        val r = record ?: return false

        try {
            file.parentFile?.mkdirs()
            val bitrate = bitrateProvider(sampleRate, channels)
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32 * 1024)
            }
            val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            c.start()
            codec = c
            muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            r.startRecording()
            if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                cleanupFailed()
                return false
            }
            running = true
            thread = Thread({ loop(r, c) }, "M4aRecorder").apply { start() }
            return true
        } catch (_: Exception) {
            cleanupFailed()
            return false
        }
    }

    private fun loop(r: AudioRecord, c: MediaCodec) {
        val buf = ShortArray(maxOf(sampleRate / 20 * channels, 256 * channels)) // 约 50ms
        val pcmBytes = ByteArray(buf.size * 2)
        val bufferInfo = MediaCodec.BufferInfo()
        try {
            while (running) {
                val n = r.read(buf, 0, buf.size)
                if (n < 0) {
                    if (n == AudioRecord.ERROR_DEAD_OBJECT) break
                    Thread.sleep(10)
                    continue
                }
                if (n == 0) continue

                var peak = 0
                for (i in 0 until n) {
                    val s = buf[i].toInt()
                    val a = if (s < 0) -s else s
                    if (a > peak) peak = a
                    pcmBytes[2 * i] = (s and 0xff).toByte()
                    pcmBytes[2 * i + 1] = ((s shr 8) and 0xff).toByte()
                }
                level = if (peak <= 0) 0f else ((20 * log10(peak / 32768.0) + 60) / 60).toFloat().coerceIn(0f, 1f)

                if (!paused) {
                    feedEncoder(c, pcmBytes, n * 2, bufferInfo)
                }
            }
            // 发送 EOS 并刷出最后几帧 AAC 数据
            if (hasAudioData) {
                signalEndOfStream(c, bufferInfo)
            }
        } catch (_: Exception) {
        } finally {
            releaseCodecAndMuxer()
        }
    }

    private fun feedEncoder(c: MediaCodec, data: ByteArray, length: Int, bufferInfo: MediaCodec.BufferInfo) {
        var offset = 0
        val frameSize = channels * 2
        while (offset < length) {
            val inIdx = c.dequeueInputBuffer(10_000L)
            if (inIdx >= 0) {
                val inBuf = c.getInputBuffer(inIdx) ?: break
                inBuf.clear()
                val chunk = (min(inBuf.remaining(), length - offset) / frameSize) * frameSize
                if (chunk <= 0) break
                inBuf.put(data, offset, chunk)
                val pts = totalFrames * 1_000_000L / sampleRate
                c.queueInputBuffer(inIdx, 0, chunk, pts, 0)
                totalFrames += chunk / frameSize
                hasAudioData = true
                offset += chunk
            }
            drainEncoder(c, bufferInfo, endOfStream = false)
        }
    }

    private fun signalEndOfStream(c: MediaCodec, bufferInfo: MediaCodec.BufferInfo) {
        val pts = totalFrames * 1_000_000L / sampleRate
        var queued = false
        for (attempt in 0 until 20) {
            val inIdx = c.dequeueInputBuffer(10_000L)
            if (inIdx >= 0) {
                c.queueInputBuffer(inIdx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                queued = true
                break
            }
            drainEncoder(c, bufferInfo, endOfStream = false)
        }
        if (queued) {
            drainEncoder(c, bufferInfo, endOfStream = true)
        }
    }

    private fun drainEncoder(c: MediaCodec, bufferInfo: MediaCodec.BufferInfo, endOfStream: Boolean) {
        val timeout = if (endOfStream) 10_000L else 0L
        while (true) {
            val outIdx = c.dequeueOutputBuffer(bufferInfo, timeout)
            when {
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) break
                }
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val m = muxer
                    if (m != null && !muxerStarted) {
                        trackIndex = m.addTrack(c.outputFormat)
                        m.start()
                        muxerStarted = true
                    }
                }
                outIdx >= 0 -> {
                    val outBuf = c.getOutputBuffer(outIdx)
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        bufferInfo.size = 0
                    }
                    if (outBuf != null && bufferInfo.size > 0 && muxerStarted) {
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        muxer?.writeSampleData(trackIndex, outBuf, bufferInfo)
                    }
                    c.releaseOutputBuffer(outIdx, false)
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        }
    }

    override fun stop(): File {
        running = false
        thread?.join(3_000)
        record?.let {
            try { it.stop() } catch (_: Exception) {}
            it.release()
        }
        record = null
        thread?.join(1_500)
        thread = null
        if (!hasAudioData || !file.exists() || file.length() == 0L) {
            file.delete()
        }
        return file
    }

    private fun releaseCodecAndMuxer() {
        codec?.let {
            try { it.stop() } catch (_: Exception) {}
            try { it.release() } catch (_: Exception) {}
        }
        codec = null
        muxer?.let {
            try { if (muxerStarted) it.stop() } catch (_: Exception) {}
            try { it.release() } catch (_: Exception) {}
        }
        muxer = null
        muxerStarted = false
    }

    private fun cleanupFailed() {
        record?.release()
        record = null
        releaseCodecAndMuxer()
        file.delete()
    }
}
