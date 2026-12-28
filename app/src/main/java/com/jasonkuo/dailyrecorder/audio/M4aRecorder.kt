package com.jasonkuo.dailyrecorder.audio

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Build
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.log10
import kotlin.math.min

/** 录音器统一接口，支持实时写入 WAV 或实时编码写入 M4A。 */
interface AudioRecorder {
    val sampleRate: Int
    val channels: Int
    var paused: Boolean
    val level: Float
    val durationMs: Long
    /** 实测当前 AudioRecord 路由到的设备是否为蓝牙麦克风；无法判断时返回 null。 */
    val routedToBluetooth: Boolean?
    fun start(): Boolean
    fun stop(): File
}

/**
 * 抗崩溃实时 M4A 录音器：
 * 1. 录音过程中通过系统 MediaCodec (AAC-LC) 实时编码，并逐帧加上 7 字节 ADTS 头写入暂存流（*.aac.rec），定期刷盘；
 *    即使进程被系统意外杀掉，已录内容仍完整保留在磁盘上，下次启动自动恢复为标准 M4A。
 * 2. 正常停止时通过 [AacCodec.adtsToM4a] 无损包拷贝秒级封装为标准 M4A 并清理暂存文件。
 */
class M4aRecorder(
    private val file: File,
    private val preferredDevice: AudioDeviceInfo?,
    private val candidateRates: IntArray,
    private val preferStereo: Boolean = false,
    private val bitrateProvider: (sampleRate: Int, channels: Int) -> Int,
    private val audioSource: Int = MediaRecorder.AudioSource.MIC,
    private val inputGain: Float = 1.0f,
    private val enableVoiceEnhance: Boolean = true,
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

    private val stagingFile = File(file.parentFile, "${file.nameWithoutExtension}$STAGING_SUFFIX")
    private var record: AudioRecord? = null
    private var effectsHandle: AutoCloseable? = null
    private var voiceDsp: VoiceDspProcessor? = null
    private var codec: MediaCodec? = null
    private var stagingOut: BufferedOutputStream? = null
    private var packetsSinceFlush = 0
    private var thread: Thread? = null

    override val durationMs: Long
        get() = if (sampleRate == 0) 0 else totalFrames * 1000L / sampleRate

    override val routedToBluetooth: Boolean?
        get() {
            val dev = runCatching { record?.routedDevice }.getOrNull() ?: return null
            val t = dev.type
            return t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && t == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }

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
            stagingOut = BufferedOutputStream(FileOutputStream(stagingFile), 32 * 1024)

            r.startRecording()
            if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                cleanupFailed()
                return false
            }
            if (enableVoiceEnhance) {
                effectsHandle = VoiceEnhancer.attachSystemEffects(r.audioSessionId, enableAgc = inputGain == 1.0f)
                voiceDsp = VoiceDspProcessor(sampleRate, channels)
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

                voiceDsp?.processInPlace(buf, n)
                if (inputGain != 1.0f) {
                    AudioGain.applyToPcm16Samples(buf, n, inputGain)
                }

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
            if (hasAudioData) {
                signalEndOfStream(c, bufferInfo)
            }
        } catch (_: Exception) {
        } finally {
            releaseCodecAndStream()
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
        var packetBuf = ByteArray(2048)
        while (true) {
            val outIdx = c.dequeueOutputBuffer(bufferInfo, timeout)
            when {
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) break
                }
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    // ADTS 头已包含采样率与声道信息，无需单独写入 csd-0
                }
                outIdx >= 0 -> {
                    val outBuf = c.getOutputBuffer(outIdx)
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        bufferInfo.size = 0
                    }
                    if (outBuf != null && bufferInfo.size > 0) {
                        val size = bufferInfo.size
                        if (packetBuf.size < size) packetBuf = ByteArray(size)
                        outBuf.position(bufferInfo.offset)
                        outBuf.get(packetBuf, 0, size)
                        stagingOut?.let { out ->
                            out.write(buildAdtsHeader(sampleRate, channels, size))
                            out.write(packetBuf, 0, size)
                            packetsSinceFlush++
                            if (packetsSinceFlush >= 40) {
                                out.flush()
                                packetsSinceFlush = 0
                            }
                        }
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
        runCatching { effectsHandle?.close() }
        effectsHandle = null
        voiceDsp = null
        thread?.join(1_500)
        thread = null
        if (!hasAudioData || !stagingFile.exists() || stagingFile.length() <= 7L) {
            stagingFile.delete()
            file.delete()
            return file
        }
        try {
            AacCodec.adtsToM4a(stagingFile, file)
            stagingFile.delete()
        } catch (_: Exception) {
            // 若封装失败，保留 ADTS 暂存文件以便下次启动重试恢复，避免音频丢失
            file.delete()
        }
        return file
    }

    private fun releaseCodecAndStream() {
        codec?.let {
            try { it.stop() } catch (_: Exception) {}
            try { it.release() } catch (_: Exception) {}
        }
        codec = null
        stagingOut?.let {
            try { it.flush() } catch (_: Exception) {}
            try { it.close() } catch (_: Exception) {}
        }
        stagingOut = null
    }

    private fun cleanupFailed() {
        runCatching { effectsHandle?.close() }
        effectsHandle = null
        voiceDsp = null
        record?.release()
        record = null
        releaseCodecAndStream()
        stagingFile.delete()
        file.delete()
    }

    companion object {
        const val STAGING_SUFFIX = ".aac.rec"

        private val ADTS_SAMPLE_RATES = intArrayOf(
            96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350
        )

        /** 构造 7 字节 MPEG-4 AAC-LC ADTS 帧头。 */
        fun buildAdtsHeader(sampleRate: Int, channels: Int, payloadSize: Int): ByteArray {
            val packetLen = payloadSize + 7
            val profile = 2 // AAC-LC
            val freqIdx = ADTS_SAMPLE_RATES.indexOf(sampleRate).takeIf { it >= 0 } ?: 3
            val chanCfg = channels.coerceIn(1, 2)
            return byteArrayOf(
                0xFF.toByte(),
                0xF1.toByte(),
                (((profile - 1) shl 6) or (freqIdx shl 2) or (chanCfg shr 2)).toByte(),
                (((chanCfg and 3) shl 6) or (packetLen shr 11)).toByte(),
                ((packetLen and 0x7FF) shr 3).toByte(),
                (((packetLen and 7) shl 5) or 0x1F).toByte(),
                0xFC.toByte(),
            )
        }
    }
}
