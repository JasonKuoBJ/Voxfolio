package com.jasonkuo.dailyrecorder.audio

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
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

data class BtMicDevice(
    val id: Int,
    val name: String,
    val address: String,
) {
    /** 跨重连稳定标识，优先使用蓝牙 MAC 地址，否则使用设备名称。 */
    val key: String get() = address.takeIf { it.isNotBlank() } ?: name
}

data class BtMicState(
    val devices: List<BtMicDevice> = emptyList(),
    val preferredKey: String? = null,
) {
    val selectedDevice: BtMicDevice?
        get() = devices.firstOrNull { it.key == preferredKey } ?: devices.firstOrNull()
    val available: Boolean get() = devices.isNotEmpty()
    val deviceName: String? get() = selectedDevice?.name
}

/**
 * 负责检测已连接的蓝牙麦克风（支持同时连接多个蓝牙麦克风时枚举与指定切换），
 * 并把系统录音通路切换到所选的蓝牙 SCO / BLE 音频设备。
 */
class BluetoothMicManager(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val _state = MutableStateFlow(BtMicState())
    val state: StateFlow<BtMicState> = _state.asStateFlow()

    private var monitoring = false
    private var routed = false
    @Volatile private var preferredKey: String? = null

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

    fun setPreferredKey(key: String?) {
        preferredKey = key
        refresh()
    }

    fun refresh() {
        val inputs = findBluetoothInputs()
        val list = inputs.map { info ->
            val addr = deviceAddress(info)
            val name = displayNameFor(info)
            BtMicDevice(id = info.id, name = name, address = addr)
        }
        _state.value = BtMicState(devices = list, preferredKey = preferredKey)
    }

    /**
     * 优先通过 MAC 地址反查系统蓝牙已配对设备的备注名（alias）或名称，
     * 避免 AudioDeviceInfo.productName 返回底层芯片代号或平板型号。
     */
    @SuppressLint("MissingPermission")
    fun displayNameFor(info: AudioDeviceInfo): String {
        val addr = deviceAddress(info)
        if (addr.isNotBlank() && hasBluetoothConnectPermission()) {
            val matched = runCatching {
                val bm = appContext.getSystemService(BluetoothManager::class.java)
                bm?.adapter?.bondedDevices?.firstOrNull { it.address.equals(addr, ignoreCase = true) }
            }.getOrNull()
            if (matched != null) {
                val alias = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    runCatching { matched.alias }.getOrNull()
                } else null
                val resolved = alias?.takeIf { it.isNotBlank() } ?: matched.name?.takeIf { it.isNotBlank() }
                if (resolved != null) return resolved
            }
        }
        return info.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Bluetooth Mic"
    }

    private fun hasBluetoothConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    /** 所有当前已连接的蓝牙录音输入设备（按稳定 key 去重，优先 SCO）。 */
    fun findBluetoothInputs(): List<AudioDeviceInfo> {
        val raw = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .filter { isBluetoothType(it.type) }
            .sortedBy { if (it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) 0 else 1 }
        val seen = LinkedHashSet<String>()
        val result = ArrayList<AudioDeviceInfo>(raw.size)
        for (d in raw) {
            val addr = deviceAddress(d)
            val name = d.productName?.toString().orEmpty()
            val key = addr.takeIf { it.isNotBlank() } ?: name.takeIf { it.isNotBlank() } ?: d.id.toString()
            if (seen.add(key)) result.add(d)
        }
        return result
    }

    /** 查找指定蓝牙输入设备；若未指定或已断开，则按参数决定是否回退到第一个可用设备。 */
    fun findBluetoothInput(
        preferredId: Int? = null,
        preferredKey: String? = this.preferredKey,
        fallbackToFirst: Boolean = true,
    ): AudioDeviceInfo? {
        val inputs = findBluetoothInputs()
        if (inputs.isEmpty()) return null
        if (preferredId != null && preferredId >= 0) {
            inputs.firstOrNull { it.id == preferredId }?.let { return it }
        }
        if (!preferredKey.isNullOrBlank()) {
            inputs.firstOrNull { deviceKey(it) == preferredKey }?.let { return it }
        }
        return if (fallbackToFirst) inputs.firstOrNull() else null
    }

    private fun isBluetoothType(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_HEADSET)

    private fun deviceAddress(info: AudioDeviceInfo): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.address.orEmpty() else ""

    private fun deviceKey(info: AudioDeviceInfo): String =
        deviceAddress(info).takeIf { it.isNotBlank() }
            ?: info.productName?.toString()?.takeIf { it.isNotBlank() }
            ?: info.id.toString()

    /**
     * 把通话/录音通路切到指定蓝牙麦克风。成功返回 true。
     * Android 12+ 使用 setCommunicationDevice（支持精准路由到指定蓝牙设备），旧版本使用 startBluetoothSco。
     */
    suspend fun routeToBluetooth(preferredId: Int? = null, preferredKey: String? = this.preferredKey): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            routeModern(preferredId, preferredKey)
        } else {
            routeLegacy()
        }
    }

    private suspend fun routeModern(preferredId: Int?, preferredKey: String?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val btCommDevices = audioManager.availableCommunicationDevices
            .filter { isBluetoothType(it.type) }
        if (btCommDevices.isEmpty()) return false

        val preferredInput = findBluetoothInput(preferredId, preferredKey)
        val wantedAddr = preferredInput?.let { deviceAddress(it) }.orEmpty()
        val wantedName = preferredInput?.productName?.toString().orEmpty()

        val target = btCommDevices.firstOrNull { d ->
            (preferredId != null && preferredId >= 0 && d.id == preferredId) ||
                (wantedAddr.isNotBlank() && deviceAddress(d) == wantedAddr) ||
                (!preferredKey.isNullOrBlank() && deviceKey(d) == preferredKey) ||
                (wantedName.isNotBlank() && d.productName?.toString() == wantedName)
        } ?: btCommDevices.first()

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
        if (ok) delay(400) // 给 SCO 链路一点建立时间，避免开头几百毫秒录到本机麦克风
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
