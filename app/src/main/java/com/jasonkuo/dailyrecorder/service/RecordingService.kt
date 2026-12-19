package com.jasonkuo.dailyrecorder.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.jasonkuo.dailyrecorder.MainActivity
import com.jasonkuo.dailyrecorder.R
import com.jasonkuo.dailyrecorder.audio.AacCodec
import com.jasonkuo.dailyrecorder.audio.AudioFocusHelper
import com.jasonkuo.dailyrecorder.audio.BluetoothMicManager
import com.jasonkuo.dailyrecorder.audio.WavFile
import com.jasonkuo.dailyrecorder.audio.WavRecorder
import com.jasonkuo.dailyrecorder.data.AppSettings
import com.jasonkuo.dailyrecorder.data.RecordingRepository
import com.jasonkuo.dailyrecorder.data.SaveFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 前台服务：保证锁屏/切到后台时录音不中断。 */
class RecordingService : Service() {

    enum class Status { IDLE, PREPARING, RECORDING, PAUSED, SAVING }

    data class RecorderState(
        val status: Status = Status.IDLE,
        val file: File? = null,
        val elapsedMs: Long = 0,
        val level: Float = 0f,
        val usingBluetooth: Boolean = false,
        val deviceName: String? = null,
        val sampleRate: Int = 0,
        val channels: Int = 1,
        val warning: String? = null,
        val error: String? = null,
        val lastSaved: File? = null,
    ) {
        val isActive: Boolean get() = status != Status.IDLE
    }

    companion object {
        private const val CHANNEL_ID = "recording"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_START = "start"
        private const val ACTION_STOP = "stop"
        private const val ACTION_PAUSE = "pause"
        private const val ACTION_RESUME = "resume"
        private const val EXTRA_USE_BT = "use_bt"

        private val _state = MutableStateFlow(RecorderState())
        val state: StateFlow<RecorderState> = _state.asStateFlow()

        fun start(context: Context, useBluetooth: Boolean) {
            val intent = Intent(context, RecordingService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_USE_BT, useBluetooth)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) = send(context, ACTION_STOP)
        fun pause(context: Context) = send(context, ACTION_PAUSE)
        fun resume(context: Context) = send(context, ACTION_RESUME)

        private fun send(context: Context, action: String) {
            if (!_state.value.isActive) return
            context.startService(Intent(context, RecordingService::class.java).setAction(action))
        }

        fun consumeError() = _state.update { it.copy(error = null) }
        fun consumeLastSaved() = _state.update { it.copy(lastSaved = null) }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var bt: BluetoothMicManager
    private lateinit var repo: RecordingRepository
    private lateinit var focus: AudioFocusHelper
    private var recorder: WavRecorder? = null
    private var startJob: Job? = null
    private var tickerJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        bt = BluetoothMicManager(this)
        repo = RecordingRepository(this)
        focus = AudioFocusHelper(this, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                // startForegroundService 之后必须尽快调用 startForeground
                if (!goForeground(if (_state.value.isActive) currentText() else "正在准备录音…")) {
                    return START_NOT_STICKY
                }
                if (!_state.value.isActive) startRecording(intent.getBooleanExtra(EXTRA_USE_BT, true))
            }
            ACTION_STOP -> stopRecording()
            ACTION_PAUSE -> setPaused(true)
            ACTION_RESUME -> setPaused(false)
            else -> if (!_state.value.isActive) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startRecording(useBluetooth: Boolean) {
        _state.value = RecorderState(status = Status.PREPARING, usingBluetooth = useBluetooth)
        startJob = scope.launch {
            var deviceName: String? = null
            val device = if (useBluetooth) {
                val ok = bt.routeToBluetooth()
                val input = bt.findBluetoothInput()
                if (!ok || input == null) {
                    fail("无法切换到蓝牙麦克风。请确认蓝牙麦克风已连接手机，并且没有被其它应用占用。")
                    return@launch
                }
                deviceName = input.productName?.toString()
                input
            } else null

            focus.request()
            val file = repo.newRecordingFile("wav")
            val quality = AppSettings.currentQuality(this@RecordingService)
            val rates = if (useBluetooth) intArrayOf(16000, 8000, 48000) else intArrayOf(48000, 44100, 16000)
            val preferStereo = !useBluetooth && quality.stereo
            val r = WavRecorder(file, device, rates, preferStereo = preferStereo)
            val started = try {
                withContext(Dispatchers.IO) { r.start() }
            } catch (e: CancellationException) {
                // 准备阶段被用户停止：确保录音线程不会泄漏
                withContext(NonCancellable + Dispatchers.IO) { r.stop() }
                throw e
            }
            if (!started) {
                fail("麦克风初始化失败，请检查录音权限或是否有其它应用正在录音。")
                return@launch
            }
            recorder = r
            _state.value = RecorderState(
                status = Status.RECORDING,
                file = file,
                usingBluetooth = useBluetooth,
                deviceName = deviceName ?: if (useBluetooth) "蓝牙麦克风" else "手机麦克风",
                sampleRate = r.sampleRate,
                channels = r.channels,
            )
            updateNotification()
            startTicker(r, useBluetooth)
        }
    }

    private fun startTicker(r: WavRecorder, useBluetooth: Boolean) {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            var tick = 0
            var warning: String? = null
            while (isActive) {
                if (useBluetooth && tick % 10 == 0) {
                    warning = if (bt.findBluetoothInput() == null) {
                        "蓝牙麦克风已断开，当前可能录到的是手机麦克风或静音"
                    } else null
                }
                val w = warning
                _state.update { it.copy(elapsedMs = r.durationMs, level = r.level, warning = w) }
                tick++
                delay(100)
            }
        }
    }

    private fun setPaused(paused: Boolean) {
        val r = recorder ?: return
        r.paused = paused
        _state.update { it.copy(status = if (paused) Status.PAUSED else Status.RECORDING) }
        updateNotification()
    }

    private fun stopRecording() {
        if (_state.value.status == Status.SAVING) return
        startJob?.cancel()
        tickerJob?.cancel()
        val r = recorder
        recorder = null
        scope.launch {
            val wavFile = withContext(Dispatchers.IO) { r?.stop() }
            bt.releaseRoute()
            focus.abandon()
            if (wavFile == null || !wavFile.exists() || wavFile.length() <= WavFile.HEADER_SIZE) {
                wavFile?.let { f ->
                    f.delete()
                    f.parentFile?.let { dir -> if (dir.listFiles().isNullOrEmpty()) dir.delete() }
                }
                _state.value = RecorderState(error = "录音时间过短，未保存")
                ServiceCompat.stopForeground(this@RecordingService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return@launch
            }
            var savedFile: File? = wavFile
            var encodeError: String? = null
            if (AppSettings.currentFormat(this@RecordingService) == SaveFormat.M4A) {
                _state.update { it.copy(status = Status.SAVING, level = 0f) }
                updateNotification()
                val quality = AppSettings.currentQuality(this@RecordingService)
                val m4aResult = withContext(Dispatchers.IO) {
                    runCatching {
                        val m4a = repo.uniqueFile(wavFile.parentFile!!, wavFile.nameWithoutExtension, "m4a")
                        val info = WavFile.readInfo(wavFile)
                        val bitrate = info?.let { quality.bitrateFor(it.sampleRate, it.channels) }
                        AacCodec.wavToM4a(wavFile, m4a, bitrate = bitrate)
                        wavFile.delete()
                        m4a
                    }
                }
                m4aResult
                    .onSuccess { savedFile = it }
                    .onFailure { encodeError = "M4A 转换失败，已保留 WAV：${it.message}" }
            }
            savedFile?.let { repo.notifyMediaScanner(it) }
            _state.value = RecorderState(lastSaved = savedFile, error = encodeError)
            ServiceCompat.stopForeground(this@RecordingService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun fail(message: String) {
        bt.releaseRoute()
        focus.abandon()
        _state.value = RecorderState(error = message)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        tickerJob?.cancel()
        recorder?.let { r ->
            recorder = null
            val file = r.stop()
            _state.value = RecorderState(lastSaved = file)
        }
        bt.releaseRoute()
        focus.abandon()
        scope.cancel()
        if (_state.value.isActive) _state.value = RecorderState()
        super.onDestroy()
    }

    // ---------------- 通知 ----------------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "录音", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun goForeground(text: String): Boolean = try {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(text),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        )
        true
    } catch (e: Exception) {
        _state.value = RecorderState(error = "无法启动录音服务：${e.message}")
        stopSelf()
        false
    }

    private fun currentText(): String {
        val s = _state.value
        return when (s.status) {
            Status.PAUSED -> "已暂停 · ${s.deviceName ?: ""}"
            Status.RECORDING -> "录音中 · ${s.deviceName ?: ""}"
            Status.SAVING -> "正在保存为 M4A…"
            else -> "正在准备录音…"
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        try {
            nm.notify(NOTIFICATION_ID, buildNotification(currentText()))
        } catch (_: SecurityException) {
        }
    }

    private fun buildNotification(text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        fun action(action: String, code: Int) = PendingIntent.getService(
            this, code,
            Intent(this, RecordingService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("VoiceBind")
            .setContentText(text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        when (_state.value.status) {
            Status.RECORDING -> builder.addAction(0, "暂停", action(ACTION_PAUSE, 1))
            Status.PAUSED -> builder.addAction(0, "继续", action(ACTION_RESUME, 2))
            else -> {}
        }
        if (_state.value.status == Status.RECORDING || _state.value.status == Status.PAUSED) {
            builder.addAction(0, "停止并保存", action(ACTION_STOP, 3))
        }
        return builder.build()
    }
}
