package com.jasonkuo.dailyrecorder.audio

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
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
    @Volatile private var headsetProxy: BluetoothHeadset? = null

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile == BluetoothProfile.HEADSET && proxy is BluetoothHeadset) {
                headsetProxy = proxy
                refresh()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.HEADSET) {
                headsetProxy = null
            }
        }
    }

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refresh()
    }

    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refresh()
        }
    }

    @SuppressLint("MissingPermission")
    fun startMonitoring() {
        if (!monitoring) {
            audioManager.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
            val filter = IntentFilter().apply {
                addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            }
            ContextCompat.registerReceiver(appContext, btStateReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
            monitoring = true
        }
        if (headsetProxy == null && hasBluetoothConnectPermission()) {
            runCatching {
                val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
                adapter?.getProfileProxy(appContext, profileListener, BluetoothProfile.HEADSET)
            }
        }
        refresh()
    }

    fun stopMonitoring() {
        if (monitoring) {
            audioManager.unregisterAudioDeviceCallback(deviceCallback)
            runCatching { appContext.unregisterReceiver(btStateReceiver) }
            monitoring = false
        }
        headsetProxy?.let { proxy ->
            runCatching {
                val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
                adapter?.closeProfileProxy(BluetoothProfile.HEADSET, proxy)
            }
        }
        headsetProxy = null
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
     * 解析蓝牙麦克风的真实显示名称：
     * 1. 若输入端口带有 MAC 地址，直接反查系统已配对设备的 alias/name；
     * 2. 部分平板/ROM（如联想小新 Pad Pro / 小米平板）的 SCO 输入端口 address 为空且 productName 会回落成本机 Build.MODEL，
     *    此时通过 BluetoothHeadset 已连接设备或 AudioManager 输出设备（SCO/A2DP）反查真实的蓝牙耳机名称，绝不显示平板自身型号。
     */
    @SuppressLint("MissingPermission")
    fun displayNameFor(info: AudioDeviceInfo): String {
        val addr = deviceAddress(info)
        if (addr.isNotBlank()) {
            resolveBondedNameByAddress(addr)?.let { return it }
        }

        val rawProduct = info.productName?.toString()?.trim().orEmpty()
        if (rawProduct.isNotBlank() && !isSelfModelName(rawProduct)) {
            return rawProduct
        }

        // 从已连接的 HFP 蓝牙耳机列表获取真实设备名（如 Mi Air 2s）
        if (hasBluetoothConnectPermission()) {
            val connectedHeadsets = runCatching { headsetProxy?.connectedDevices }.getOrNull().orEmpty()
            for (dev in connectedHeadsets) {
                resolveDeviceLabel(dev)?.let { return it }
            }
        }

        // 兜底：仅从支持麦克风通话的蓝牙输出设备（SCO / BLE Headset）读取名称，绝不回落到仅播放媒体的 A2DP
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { isBluetoothType(it.type) }
            .sortedBy { if (it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) 0 else 1 }
        for (out in outputs) {
            val outAddr = deviceAddress(out)
            if (outAddr.isNotBlank()) {
                resolveBondedNameByAddress(outAddr)?.let { return it }
            }
            val outName = out.productName?.toString()?.trim().orEmpty()
            if (outName.isNotBlank() && !isSelfModelName(outName)) {
                return outName
            }
        }

        return "Bluetooth Mic"
    }

    @SuppressLint("MissingPermission")
    private fun resolveBondedNameByAddress(addr: String): String? {
        if (!hasBluetoothConnectPermission()) return null
        val matched = runCatching {
            val bm = appContext.getSystemService(BluetoothManager::class.java)
            bm?.adapter?.bondedDevices?.firstOrNull { it.address.equals(addr, ignoreCase = true) }
        }.getOrNull() ?: return null
        return resolveDeviceLabel(matched)
    }

    @SuppressLint("MissingPermission")
    private fun resolveDeviceLabel(device: BluetoothDevice): String? {
        val alias = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { device.alias }.getOrNull()
        } else null
        return alias?.trim()?.takeIf { it.isNotBlank() }
            ?: runCatching { device.name }.getOrNull()?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun isSelfModelName(name: String): Boolean {
        val n = name.trim()
        if (n.isEmpty()) return true
        val model = Build.MODEL?.trim().orEmpty()
        val device = Build.DEVICE?.trim().orEmpty()
        return (model.isNotEmpty() && n.equals(model, ignoreCase = true)) ||
            (device.isNotEmpty() && n.equals(device, ignoreCase = true)) ||
            n.equals("Bluetooth", ignoreCase = true)
    }

    private fun hasBluetoothConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * 检查当前是否真正连接了支持麦克风的蓝牙通道（HFP / SCO 或 BLE Headset）：
     * - 过滤掉仅支持媒体播放（A2DP）的音箱/耳机，以及部分 Android 11 平板 HAL 静态占位但未实际连接的 SCO 虚拟端口。
     */
    @SuppressLint("MissingPermission")
    private fun hasActiveBluetoothMicChannel(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val hasCommBt = audioManager.availableCommunicationDevices.any { isBluetoothType(it.type) }
            if (!hasCommBt) return false
            return true
        }
        // Android 8–11：必须系统支持 SCO 录音且 HFP (BluetoothProfile.HEADSET) 已处于连接状态
        if (!audioManager.isBluetoothScoAvailableOffCall) return false
        if (!hasBluetoothConnectPermission()) return false
        val proxyConnected = runCatching { headsetProxy?.connectedDevices?.isNotEmpty() == true }.getOrDefault(false)
        if (proxyConnected) return true
        val adapter = runCatching { appContext.getSystemService(BluetoothManager::class.java)?.adapter }.getOrNull()
        val hfpState = runCatching {
            adapter?.getProfileConnectionState(BluetoothProfile.HEADSET)
        }.getOrNull()
        return hfpState == BluetoothProfile.STATE_CONNECTED
    }

    /** 所有当前已连接的蓝牙录音输入设备（按稳定 key 去重，优先 SCO）。 */
    fun findBluetoothInputs(): List<AudioDeviceInfo> {
        if (!hasActiveBluetoothMicChannel()) return emptyList()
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
     * Android 11 及以下部分高通/联想平板的 SCO 输入端口为无 MAC 的虚拟占位端口，
     * 强行调用 setPreferredDevice 反而会干扰 startBluetoothSco 路由。
     */
    fun shouldSetPreferredDevice(info: AudioDeviceInfo): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S || deviceAddress(info).isNotBlank()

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
            audioManager.isSpeakerphoneOn = false
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            audioManager.startBluetoothSco()
            audioManager.isBluetoothScoOn = true
            routed = true
            val ok = withTimeoutOrNull(6_000) { connected.await() } ?: false
            if (ok) {
                audioManager.isSpeakerphoneOn = false
                audioManager.isBluetoothScoOn = true
                delay(350)
            }
            ok
        } finally {
            appContext.unregisterReceiver(receiver)
        }
    }

    /**
     * 阻塞式重建蓝牙通信链路（仅供录音线程在发现路由未生效时调用）：
     * 先断开再重新建立，部分平板 HAL 需要这样才能把输入切到 SCO。
     */
    @Suppress("DEPRECATION")
    fun rerouteBlocking(preferredId: Int?, preferredKey: String?) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                audioManager.isBluetoothScoOn = false
                audioManager.stopBluetoothSco()
            }
        }
        Thread.sleep(400)
        kotlinx.coroutines.runBlocking { routeToBluetooth(preferredId, preferredKey) }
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
