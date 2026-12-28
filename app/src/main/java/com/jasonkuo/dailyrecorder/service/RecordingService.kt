package com.jasonkuo.dailyrecorder.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.jasonkuo.dailyrecorder.MainActivity
import com.jasonkuo.dailyrecorder.R
import com.jasonkuo.dailyrecorder.audio.AacCodec
import com.jasonkuo.dailyrecorder.audio.AudioFocusHelper
import com.jasonkuo.dailyrecorder.audio.AudioRecorder
import com.jasonkuo.dailyrecorder.audio.BluetoothMicManager
import com.jasonkuo.dailyrecorder.audio.M4aRecorder
import com.jasonkuo.dailyrecorder.audio.WavFile
import com.jasonkuo.dailyrecorder.audio.WavRecorder
import com.jasonkuo.dailyrecorder.ui.formatDuration
import com.jasonkuo.dailyrecorder.data.AppSettings
import com.jasonkuo.dailyrecorder.data.LocaleHelper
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
        val interruptedNotice: String? = null,
    ) {
        val isActive: Boolean get() = status != Status.IDLE
    }

    companion object {
        private const val CHANNEL_ID = "recording_active"
        private const val CHANNEL_ID_INTERRUPTED = "recording_interrupted"
        private const val NOTIFICATION_ID = 1001
        private const val NOTIFICATION_ID_INTERRUPTED = 1002
        private const val ACTION_START = "start"
        private const val ACTION_STOP = "stop"
        private const val ACTION_PAUSE = "pause"
        private const val ACTION_RESUME = "resume"
        private const val EXTRA_USE_BT = "use_bt"
        private const val EXTRA_BT_ID = "bt_id"
        private const val EXTRA_BT_KEY = "bt_key"

        private val _state = MutableStateFlow(RecorderState())
        val state: StateFlow<RecorderState> = _state.asStateFlow()

        fun start(context: Context, useBluetooth: Boolean, btDeviceId: Int = -1, btDeviceKey: String? = null) {
            val intent = Intent(context, RecordingService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_USE_BT, useBluetooth)
                .putExtra(EXTRA_BT_ID, btDeviceId)
                .putExtra(EXTRA_BT_KEY, btDeviceKey)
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
        fun consumeInterruptedNotice() = _state.update { it.copy(interruptedNotice = null) }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var bt: BluetoothMicManager
    private lateinit var repo: RecordingRepository
    private lateinit var focus: AudioFocusHelper
    private var recorder: AudioRecorder? = null
    private var directM4a = false
    private var startJob: Job? = null
    private var tickerJob: Job? = null
    private var focusWarning: String? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrapContext(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        bt = BluetoothMicManager.getInstance(this)
        bt.startMonitoring()
        repo = RecordingRepository(this)
        focus = AudioFocusHelper(
            context = this,
            gainType = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE,
            onLoss = {
                scope.launch {
                    val st = _state.value.status
                    if (st == Status.RECORDING || st == Status.PAUSED) {
                        stopRecording(interruptedByCall = true)
                    }
                }
            },
        )
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                // startForegroundService 之后必须尽快调用 startForeground
                if (!goForeground(if (_state.value.isActive) currentText() else getString(R.string.notif_preparing))) {
                    return START_NOT_STICKY
                }
                if (!_state.value.isActive) {
                    startRecording(
                        useBluetooth = intent.getBooleanExtra(EXTRA_USE_BT, true),
                        btDeviceId = intent.getIntExtra(EXTRA_BT_ID, -1),
                        btDeviceKey = intent.getStringExtra(EXTRA_BT_KEY),
                    )
                }
            }
            ACTION_STOP -> stopRecording()
            ACTION_PAUSE -> setPaused(true)
            ACTION_RESUME -> setPaused(false)
            else -> if (!_state.value.isActive) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startRecording(useBluetooth: Boolean, btDeviceId: Int = -1, btDeviceKey: String? = null) {
        if (!repo.hasEnoughStorage()) {
            fail(getString(R.string.err_low_storage))
            return
        }
        runCatching { getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID_INTERRUPTED) }
        _state.value = RecorderState(status = Status.PREPARING, usingBluetooth = useBluetooth)
        startJob = scope.launch {
            if (useBluetooth) {
                focus.request(
                    usageOverride = AudioAttributes.USAGE_VOICE_COMMUNICATION,
                    gainTypeOverride = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
                    contentTypeOverride = AudioAttributes.CONTENT_TYPE_SPEECH,
                )
            } else {
                focus.request()
            }
            val quality = AppSettings.currentQuality(this@RecordingService)
            val saveFormat = AppSettings.currentFormat(this@RecordingService)
            val inputGain = if (useBluetooth) {
                AppSettings.currentBtGain(this@RecordingService).linearGain
            } else {
                AppSettings.currentPhoneGain(this@RecordingService).linearGain
            }
            val voiceEnhance = AppSettings.currentVoiceEnhance(this@RecordingService)
            val rates = if (useBluetooth) intArrayOf(16000, 8000, 48000) else intArrayOf(48000, 44100, 16000)
            val preferStereo = !useBluetooth && quality.stereo

            var deviceName: String? = null
            var activeBtKey: String? = btDeviceKey
            var preOpenedBt = if (useBluetooth) {
                val openedBt = withContext(Dispatchers.IO) {
                    bt.openBluetoothAudioRecord(rates, btDeviceId, btDeviceKey)
                }
                if (openedBt == null) {
                    fail(getString(R.string.err_bt_switch_failed))
                    return@launch
                }
                deviceName = openedBt.deviceName
                activeBtKey = openedBt.deviceKey
                openedBt.opened
            } else null

            var activeFile: File
            var activeRecorder: AudioRecorder? = null
            var usedDirectM4a = false

            if (saveFormat == SaveFormat.M4A) {
                val m4aFile = repo.newRecordingFile("m4a")
                val m4aRec = M4aRecorder(
                    file = m4aFile,
                    candidateRates = rates,
                    preferStereo = preferStereo,
                    bitrateProvider = { sr, ch -> quality.bitrateFor(sr, ch) },
                    useBluetooth = useBluetooth,
                    inputGain = inputGain,
                    enableVoiceEnhance = voiceEnhance,
                    preOpenedRecord = preOpenedBt,
                )
                preOpenedBt = null
                val ok = try {
                    withContext(Dispatchers.IO) { m4aRec.start() }
                } catch (e: CancellationException) {
                    withContext(NonCancellable + Dispatchers.IO) { m4aRec.stop() }
                    throw e
                }
                if (ok) {
                    activeFile = m4aFile
                    activeRecorder = m4aRec
                    usedDirectM4a = true
                } else {
                    m4aFile.delete()
                    activeFile = repo.newRecordingFile("wav")
                }
            } else {
                activeFile = repo.newRecordingFile("wav")
            }

            if (activeRecorder == null) {
                if (useBluetooth && preOpenedBt == null) {
                    val reopened = withContext(Dispatchers.IO) {
                        bt.openBluetoothAudioRecord(rates, btDeviceId, activeBtKey)
                    }
                    if (reopened == null) {
                        fail(getString(R.string.err_bt_switch_failed))
                        return@launch
                    }
                    preOpenedBt = reopened.opened
                }
                val wavRec = WavRecorder(
                    file = activeFile,
                    candidateRates = rates,
                    preferStereo = preferStereo,
                    useBluetooth = useBluetooth,
                    inputGain = inputGain,
                    enableVoiceEnhance = voiceEnhance,
                    preOpenedRecord = preOpenedBt,
                )
                val ok = try {
                    withContext(Dispatchers.IO) { wavRec.start() }
                } catch (e: CancellationException) {
                    withContext(NonCancellable + Dispatchers.IO) { wavRec.stop() }
                    throw e
                }
                if (!ok) {
                    fail(getString(R.string.err_mic_init_failed))
                    return@launch
                }
                activeRecorder = wavRec
            }

            recorder = activeRecorder
            directM4a = usedDirectM4a
            acquireWakeLock()
            _state.value = RecorderState(
                status = Status.RECORDING,
                file = activeFile,
                usingBluetooth = useBluetooth,
                deviceName = deviceName ?: getString(if (useBluetooth) R.string.mic_bluetooth else R.string.mic_phone),
                sampleRate = activeRecorder.sampleRate,
                channels = activeRecorder.channels,
                warning = focusWarning,
            )
            updateNotification()
            startTicker(activeRecorder, useBluetooth, activeBtKey)
        }
    }

    private fun startTicker(r: AudioRecorder, useBluetooth: Boolean, btDeviceKey: String?) {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            var tick = 0
            while (isActive) {
                if (useBluetooth && tick % 10 == 0) {
                    val present = bt.isBluetoothMicStillConnected(btDeviceKey)
                    val stillOnBt = r.routedToBluetooth != false
                    if (!present || !stillOnBt) {
                        if (_state.value.status == Status.RECORDING) {
                            focusWarning = getString(R.string.warn_bt_disconnected_paused)
                            setPaused(true)
                        }
                    } else if (focusWarning == getString(R.string.warn_bt_disconnected_paused)) {
                        focusWarning = null
                    }
                }
                val w = focusWarning
                _state.update { it.copy(elapsedMs = r.durationMs, level = r.level, warning = w) }
                tick++
                delay(100)
            }
        }
    }

    private fun setPaused(paused: Boolean) {
        val r = recorder ?: return
        r.paused = paused
        if (!paused) {
            focusWarning = null
            if (_state.value.usingBluetooth) {
                focus.request(
                    usageOverride = AudioAttributes.USAGE_VOICE_COMMUNICATION,
                    gainTypeOverride = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
                    contentTypeOverride = AudioAttributes.CONTENT_TYPE_SPEECH,
                )
            } else {
                focus.request()
            }
        }
        _state.update {
            it.copy(
                status = if (paused) Status.PAUSED else Status.RECORDING,
                warning = if (!paused) null else (focusWarning ?: it.warning),
            )
        }
        updateNotification()
    }

    private fun stopRecording(interruptedByCall: Boolean = false) {
        if (_state.value.status == Status.SAVING) return
        startJob?.cancel()
        tickerJob?.cancel()
        focusWarning = null
        val r = recorder
        val wasDirectM4a = directM4a
        recorder = null
        directM4a = false
        scope.launch {
            val recordedFile = withContext(Dispatchers.IO) { r?.stop() }
            releaseWakeLock()
            bt.releaseRoute()
            focus.abandon()
            val minValidBytes = if (wasDirectM4a) 128L else WavFile.HEADER_SIZE.toLong()
            if (recordedFile == null || !recordedFile.exists() || recordedFile.length() <= minValidBytes) {
                recordedFile?.let { f ->
                    f.delete()
                    f.parentFile?.let { dir -> if (dir.listFiles().isNullOrEmpty()) dir.delete() }
                }
                if (interruptedByCall) {
                    val notice = getString(R.string.interrupted_too_short_msg)
                    postInterruptedNotification(notice)
                    triggerInterruptionAlerts()
                    _state.value = RecorderState(interruptedNotice = notice)
                } else {
                    _state.value = RecorderState(error = getString(R.string.err_recording_too_short))
                }
                ServiceCompat.stopForeground(this@RecordingService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return@launch
            }
            var savedFile: File? = recordedFile
            var encodeError: String? = null
            // 仅在实时 M4A 编码器回落到 WAV 时才需要事后转码
            if (!wasDirectM4a && AppSettings.currentFormat(this@RecordingService) == SaveFormat.M4A) {
                _state.update { it.copy(status = Status.SAVING, level = 0f) }
                updateNotification()
                val quality = AppSettings.currentQuality(this@RecordingService)
                val m4aResult = withContext(Dispatchers.IO) {
                    runCatching {
                        val m4a = repo.uniqueFile(recordedFile.parentFile!!, recordedFile.nameWithoutExtension, "m4a")
                        val info = WavFile.readInfo(recordedFile)
                        val bitrate = info?.let { quality.bitrateFor(it.sampleRate, it.channels) }
                        AacCodec.wavToM4a(recordedFile, m4a, bitrate = bitrate)
                        recordedFile.delete()
                        m4a
                    }
                }
                m4aResult
                    .onSuccess { savedFile = it }
                    .onFailure { encodeError = getString(R.string.err_m4a_fallback, it.message ?: "") }
            }
            savedFile?.let { repo.notifyMediaScanner(it) }
            val notice = if (interruptedByCall && savedFile != null) {
                getString(R.string.interrupted_saved_msg, savedFile!!.name).also {
                    postInterruptedNotification(it)
                    triggerInterruptionAlerts()
                }
            } else null
            _state.value = RecorderState(
                lastSaved = savedFile,
                error = encodeError,
                interruptedNotice = notice,
            )
            ServiceCompat.stopForeground(this@RecordingService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun fail(message: String) {
        releaseWakeLock()
        bt.releaseRoute()
        focus.abandon()
        _state.value = RecorderState(error = message)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Voxfolio:RecordingWakeLock").apply {
            setReferenceCounted(false)
            runCatching { acquire(12L * 60 * 60 * 1000L) }
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { wl ->
            runCatching { if (wl.isHeld) wl.release() }
        }
        wakeLock = null
    }

    override fun onDestroy() {
        tickerJob?.cancel()
        recorder?.let { r ->
            recorder = null
            val file = r.stop()
            _state.value = RecorderState(lastSaved = file)
        }
        releaseWakeLock()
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
            // 清理旧的低优先级通道，使用 IMPORTANCE_DEFAULT（静音无震动）避免被系统折叠进“更多通知”
            nm.deleteNotificationChannel("recording")
            nm.deleteNotificationChannel("recording_live")
            nm.deleteNotificationChannel("recording_ongoing")
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_recording),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(channel)

            val interruptedSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val interruptedChannel = NotificationChannel(
                CHANNEL_ID_INTERRUPTED,
                getString(R.string.notif_channel_interrupted),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                if (interruptedSound != null) {
                    setSound(
                        interruptedSound,
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                }
                enableVibration(true)
                setShowBadge(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(interruptedChannel)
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
        _state.value = RecorderState(error = getString(R.string.err_service_start, e.message ?: ""))
        stopSelf()
        false
    }

    private fun currentText(): String {
        val s = _state.value
        return when (s.status) {
            Status.PAUSED -> "${getString(R.string.notif_paused, s.deviceName ?: "")} · ${formatDuration(s.elapsedMs)}"
            Status.RECORDING -> getString(R.string.notif_recording, s.deviceName ?: "")
            Status.SAVING -> getString(R.string.notif_saving_m4a)
            else -> getString(R.string.notif_preparing)
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        try {
            nm.notify(NOTIFICATION_ID, buildNotification(currentText()))
        } catch (_: SecurityException) {
        }
    }

    private fun triggerInterruptionAlerts() {
        InterruptionAlertHelper.trigger(
            context = applicationContext,
            playSound = AppSettings.interruptAlertSound(this),
            flash = AppSettings.interruptAlertFlash(this),
        )
    }

    private fun postInterruptedNotification(message: String) {
        val nm = getSystemService(NotificationManager::class.java)
        val openApp = PendingIntent.getActivity(
            this, 10,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_ID_INTERRUPTED)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.notif_interrupted_title))
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .setOngoing(false)
            .setDefaults(NotificationCompat.DEFAULT_SOUND or NotificationCompat.DEFAULT_VIBRATE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
        try {
            nm.notify(NOTIFICATION_ID_INTERRUPTED, notif)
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
        val s = _state.value
        val isRecording = s.status == Status.RECORDING
        val isPaused = s.status == Status.PAUSED

        val customView = RemoteViews(packageName, R.layout.notification_recording).apply {
            setTextViewText(R.id.notif_status, text)
            when {
                isRecording -> {
                    setViewVisibility(R.id.notif_timer, View.VISIBLE)
                    setChronometer(R.id.notif_timer, SystemClock.elapsedRealtime() - s.elapsedMs, null, true)
                }
                isPaused -> {
                    setViewVisibility(R.id.notif_timer, View.VISIBLE)
                    setChronometer(R.id.notif_timer, SystemClock.elapsedRealtime() - s.elapsedMs, formatDuration(s.elapsedMs), false)
                }
                else -> {
                    setViewVisibility(R.id.notif_timer, View.GONE)
                }
            }
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(customView)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        when (s.status) {
            Status.RECORDING -> builder.addAction(0, getString(R.string.notif_action_pause), action(ACTION_PAUSE, 1))
            Status.PAUSED -> builder.addAction(0, getString(R.string.notif_action_resume), action(ACTION_RESUME, 2))
            else -> {}
        }
        if (isRecording || isPaused) {
            builder.addAction(0, getString(R.string.notif_action_stop), action(ACTION_STOP, 3))
        }
        return builder.build()
    }
}
