package com.jasonkuo.dailyrecorder.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

data class BtMicState(
    val available: Boolean = false,
    val deviceName: String? = null,
) {
    val isDji: Boolean get() = deviceName?.contains("DJI", ignoreCase = true) == true
}

/**
 * 负责检测蓝牙麦克风（例如 DJI Mic 2 通过蓝牙直连手机时以 HFP 耳麦形式出现），
 * 并把系统录音通路切换到蓝牙 SCO。
 */
class BluetoothMicManager(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val _state = MutableStateFlow(BtMicState())
    val state: StateFlow<BtMicState> = _state.asStateFlow()

    private var monitoring = false
    private var routed = false

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refresh()
    }

    fun startMonitoring() {
        if (!monitoring) {
            audioManager.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
            monitoring = true
        }
        refresh()
    }

    fun stopMonitoring() {
        if (monitoring) {
            audioManager.unregisterAudioDeviceCallback(deviceCallback)
            monitoring = false
        }
    }

    fun refresh() {
        val device = findBluetoothInput()
        _state.value = BtMicState(
            available = device != null,
            deviceName = device?.productName?.toString()?.takeIf { it.isNotBlank() },
        )
    }

    /** 当前连接的蓝牙输入设备（录音端）。 */
    fun findBluetoothInput(): AudioDeviceInfo? =
        audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { isBluetoothType(it.type) }

    private fun isBluetoothType(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_HEADSET)

    /**
     * 把通话/录音通路切到蓝牙麦克风。成功返回 true。
     * Android 12+ 使用 setCommunicationDevice，旧版本使用 startBluetoothSco。
     */
    suspend fun routeToBluetooth(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            routeModern()
        } else {
            routeLegacy()
        }
    }

    private suspend fun routeModern(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val target = audioManager.availableCommunicationDevices
            .firstOrNull { isBluetoothType(it.type) } ?: return false
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        if (!audioManager.setCommunicationDevice(target)) {
            audioManager.mode = AudioManager.MODE_NORMAL
            return false
        }
        routed = true
        val ok = withTimeoutOrNull(5_000) {
            while (audioManager.communicationDevice?.id != target.id) delay(100)
            true
        } ?: false
        if (ok) delay(400) // 给 SCO 链路一点建立时间，避免开头几百毫秒录到手机麦克风
        return ok
    }

    @Suppress("DEPRECATION")
    private suspend fun routeLegacy(): Boolean {
        val connected = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val s = intent?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)
                if (s == AudioManager.SCO_AUDIO_STATE_CONNECTED) connected.complete(true)
            }
        }
        ContextCompat.registerReceiver(
            appContext,
            receiver,
            IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED),
            ContextCompat.RECEIVER_EXPORTED,
        )
        return try {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            audioManager.startBluetoothSco()
            audioManager.isBluetoothScoOn = true
            routed = true
            withTimeoutOrNull(6_000) { connected.await() } ?: false
        } finally {
            appContext.unregisterReceiver(receiver)
        }
    }

    @Suppress("DEPRECATION")
    fun releaseRoute() {
        if (!routed) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                audioManager.isBluetoothScoOn = false
                audioManager.stopBluetoothSco()
            }
            audioManager.mode = AudioManager.MODE_NORMAL
        } catch (_: Exception) {
        }
        routed = false
    }
}
