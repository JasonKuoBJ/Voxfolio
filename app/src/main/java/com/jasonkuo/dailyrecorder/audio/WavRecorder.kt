package com.jasonkuo.dailyrecorder.audio

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import kotlin.math.log10

/**
 * 使用 AudioRecord 采集 16bit PCM（支持单声道或立体声），直接写成 WAV 文件。
 * WAV 无损、可按字节精确剪裁与拼接，不依赖任何第三方库。
 */
class WavRecorder(
    private val file: File,
    private val preferredDevice: AudioDeviceInfo?,
    private val candidateRates: IntArray,
    private val preferStereo: Boolean = false,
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
    @Volatile private var dataBytes = 0L
    @Volatile private var running = false

    private var record: AudioRecord? = null
    private var effectsHandle: AutoCloseable? = null
    private var voiceDsp: VoiceDspProcessor? = null
    private var thread: Thread? = null

    override val durationMs: Long
        get() = if (sampleRate == 0) 0 else dataBytes * 1000 / (sampleRate * 2L * channels)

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
                } catch (e: Exception) {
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

        file.parentFile?.mkdirs()
        val out = BufferedOutputStream(FileOutputStream(file), 64 * 1024)
        out.write(WavFile.header(sampleRate, channels, 16, 0))
        try {
            r.startRecording()
        } catch (e: Exception) {
            out.close(); file.delete(); r.release(); record = null
            return false
        }
        if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            out.close(); file.delete(); r.release(); record = null
            return false
        }
        if (enableVoiceEnhance) {
            effectsHandle = VoiceEnhancer.attachSystemEffects(r.audioSessionId, enableAgc = inputGain == 1.0f)
            voiceDsp = VoiceDspProcessor(sampleRate, channels)
        }
        running = true
        thread = Thread({ loop(r, out) }, "WavRecorder").apply { start() }
        return true
    }

    private fun loop(r: AudioRecord, out: OutputStream) {
        val buf = ShortArray(maxOf(sampleRate / 20 * channels, 256 * channels)) // 约 50ms
        val bytes = ByteArray(buf.size * 2)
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
                    bytes[2 * i] = (s and 0xff).toByte()
                    bytes[2 * i + 1] = ((s shr 8) and 0xff).toByte()
                }
                level = if (peak <= 0) 0f else ((20 * log10(peak / 32768.0) + 60) / 60).toFloat().coerceIn(0f, 1f)
                if (!paused) {
                    out.write(bytes, 0, n * 2)
                    dataBytes += n * 2
                }
            }
        } finally {
            try { out.flush(); out.close() } catch (_: Exception) {}
        }
    }

    /** 停止录音并回填 WAV 头中的长度信息。 */
    override fun stop(): File {
        val wasStarted = thread != null
        running = false
        thread?.join(2_000)
        record?.let {
            try { it.stop() } catch (_: Exception) {}
            it.release()
        }
        record = null
        runCatching { effectsHandle?.close() }
        effectsHandle = null
        voiceDsp = null
        thread?.join(1_000)
        thread = null
        if (wasStarted && file.exists()) {
            try { WavFile.patchSizes(file, dataBytes) } catch (_: Exception) {}
        }
        return file
    }
}
