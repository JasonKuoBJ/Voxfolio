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
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

data class BtMicDevice(
    val id: Int,
    val name: String,
    val address: String,
    val isBle: Boolean = false,
) {
    /** 跨重连稳定标识，优先使用蓝牙 MAC 地址，否则使用设备名称。 */
    val key: String get() = address.takeIf { it.isNotBlank() } ?: name
}

data class BtMicState(
    val devices: List<BtMicDevice> = emptyList(),
    val preferredKey: String? = null,
    val probing: Boolean = false,
) {
    val selectedDevice: BtMicDevice?
        get() = devices.firstOrNull { it.key == preferredKey } ?: devices.firstOrNull()
    val available: Boolean get() = devices.isNotEmpty()
    val deviceName: String? get() = selectedDevice?.name
}

internal data class OpenedBluetoothRecord(
    val opened: OpenedAudioRecord,
    val deviceName: String,
    val deviceKey: String,
)

/**
 * 进程级单例蓝牙麦克风管理器：
 * 1. 严格区分蓝牙耳机麦克风（HFP / BLE Headset）与纯播放蓝牙设备（A2DP 音箱、关闭通话音频的耳机、蓝牙键鼠）；
 * 2. 在选择蓝牙音源时自动完成一次轻量实测，确认蓝牙麦克风可被真正调用后才显示蓝牙设备名称；
 *    若某蓝牙设备无法调用麦克风，则隐藏其设备名称，绝不误导用户；
 * 3. 兼容各家平板/手机 ROM 的四层蓝牙收音激活策略：
 *    - CLASSIC_SCO_COMM：MODE_IN_COMMUNICATION + startBluetoothSco + setBluetoothScoOn(true)
 *    - CLASSIC_SCO_NORMAL：MODE_NORMAL + startBluetoothSco + setBluetoothScoOn(true)（微信语音消息同款通路）
 *    - MODERN_COMM_DEVICE：Android 12+ setCommunicationDevice + 静音通信输出流保活（触发 STRATEGY_PHONE 激活 HAL SCO）
 *    - HFP_VOICE_RECOGNITION：BluetoothHeadset.startVoiceRecognition (AT+BVRA=1，适配无电话模块 Wi-Fi 平板)
 *    每一层都必须同时验证无线音频链路已建立且 AudioRecord.routedDevice 稳定指向蓝牙设备，绝不静默回退本机麦克风。
 */
class BluetoothMicManager private constructor(context: Context) {

    companion object {
        @Volatile
        private var instance: BluetoothMicManager? = null

        fun getInstance(context: Context): BluetoothMicManager {
            return instance ?: synchronized(this) {
                instance ?: BluetoothMicManager(context.applicationContext).also { instance = it }
            }
        }

        private val PROBE_SAMPLE_RATES = intArrayOf(16000, 8000, 48000)
    }

    private enum class RouteTier {
        CLASSIC_SCO_COMM,
        CLASSIC_SCO_NORMAL,
        MODERN_COMM_DEVICE,
        HFP_VOICE_RECOGNITION,
    }

    private data class RawCandidate(
        val id: Int,
        val name: String,
        val address: String,
        val btDevice: BluetoothDevice?,
        val isBle: Boolean,
    ) {
        val key: String get() = address.takeIf { it.isNotBlank() } ?: name
        fun toPublic(): BtMicDevice = BtMicDevice(id = id, name = name, address = address, isBle = isBle)
    }

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val routeMutex = Mutex()

    private val _state = MutableStateFlow(BtMicState())
    val state: StateFlow<BtMicState> = _state.asStateFlow()

    private val verifiedMicKeys = ConcurrentHashMap.newKeySet<String>()
    private val unavailableMicKeys = ConcurrentHashMap.newKeySet<String>()
    private val cachedWinningTier = ConcurrentHashMap<String, RouteTier>()

    @Volatile private var monitoring = false
    @Volatile private var routed = false
    @Volatile private var activeScoStarted = false
    @Volatile private var activeVoiceRecDevice: BluetoothDevice? = null
    @Volatile private var preferredKey: String? = null
    @Volatile private var headsetProxy: BluetoothHeadset? = null
    @Volatile private var autoVerifyEnabled = false
    @Volatile private var probingActive = false
    private var probeJob: Job? = null
    private val silentCommTrack = SilentCommTrack()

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
                refresh()
            }
        }
    }

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            val hasBtChange = addedDevices?.any { isAnyBluetoothAudioType(it.type) } == true
            if (hasBtChange) refresh()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            val hasBtChange = removedDevices?.any { isAnyBluetoothAudioType(it.type) } == true
            if (hasBtChange) refresh()
        }
    }

    private val btStateReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                    val dev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    val addr = runCatching { dev?.address }.getOrNull().orEmpty()
                    if (state == BluetoothProfile.STATE_DISCONNECTED || state == BluetoothProfile.STATE_CONNECTED) {
                        if (addr.isNotBlank()) {
                            verifiedMicKeys.remove(addr)
                            unavailableMicKeys.remove(addr)
                            cachedWinningTier.remove(addr)
                        }
                    }
                    scope.launch {
                        if (state == BluetoothProfile.STATE_CONNECTED) {
                            // 刚连上 HFP 时给耳机协议栈留一点握手稳定时间再刷新与探测
                            delay(380)
                        }
                        refresh()
                    }
                }
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val st = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)
                    if (st == BluetoothAdapter.STATE_OFF || st == BluetoothAdapter.STATE_TURNING_OFF) {
                        verifiedMicKeys.clear()
                        unavailableMicKeys.clear()
                        cachedWinningTier.clear()
                    }
                    refresh()
                }
            }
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
        requestHeadsetProxy()
        refresh()
    }

    @SuppressLint("MissingPermission")
    private fun requestHeadsetProxy() {
        if (headsetProxy == null && hasBluetoothConnectPermission()) {
            runCatching {
                val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
                adapter?.getProfileProxy(appContext, profileListener, BluetoothProfile.HEADSET)
            }
        }
    }

    fun setPreferredKey(key: String?) {
        preferredKey = key
        refresh()
    }

    /**
     * 控制是否允许在后台自动实测未验证的蓝牙麦克风（仅在音源选为「蓝牙」且当前未录音、未播放时开启）。
     */
    fun setAutoVerifyEnabled(enabled: Boolean, retryUnavailable: Boolean = false) {
        autoVerifyEnabled = enabled
        refresh(retryUnavailable = retryUnavailable)
    }

    fun refresh(retryUnavailable: Boolean = false) {
        requestHeadsetProxy()
        if (retryUnavailable) {
            unavailableMicKeys.clear()
        }
        val candidates = collectRawCandidates()
        if (candidates.isEmpty() && (headsetProxy != null || !hasBluetoothConnectPermission())) {
            verifiedMicKeys.clear()
            unavailableMicKeys.clear()
            cachedWinningTier.clear()
        } else if (candidates.isNotEmpty()) {
            val activeKeys = candidates.map { it.key }.toSet()
            verifiedMicKeys.retainAll(activeKeys)
            unavailableMicKeys.retainAll(activeKeys)
            cachedWinningTier.keys.retainAll(activeKeys)
        }

        val hasRecordPerm = hasRecordAudioPermission()
        val unverified = if (hasRecordPerm) {
            candidates.filter { it.key !in verifiedMicKeys && it.key !in unavailableMicKeys }
        } else {
            emptyList()
        }

        // 只有在实测确认麦克风可被调用后才对外展示蓝牙设备名称（问题 3）
        val visibleDevices = if (hasRecordPerm) {
            candidates.filter { it.key in verifiedMicKeys }.map { it.toPublic() }
        } else {
            emptyList()
        }

        val shouldProbe = autoVerifyEnabled && hasRecordPerm && unverified.isNotEmpty() && !isInPhoneCall()
        _state.value = BtMicState(
            devices = visibleDevices,
            preferredKey = preferredKey,
            probing = probingActive || shouldProbe,
        )

        if (shouldProbe) {
            launchProbeForUnverified()
        }
    }

    private fun launchProbeForUnverified() {
        if (probeJob?.isActive == true) return
        probeJob = scope.launch {
            probingActive = true
            try {
                while (autoVerifyEnabled && hasRecordAudioPermission() && !isInPhoneCall()) {
                    val next = collectRawCandidates()
                        .firstOrNull { it.key !in verifiedMicKeys && it.key !in unavailableMicKeys }
                        ?: break

                    routeMutex.withLock {
                        if (!autoVerifyEnabled || routed) return@withLock
                        val opened = openBluetoothAudioRecordUnlocked(
                            candidateRates = PROBE_SAMPLE_RATES,
                            preferredId = next.id,
                            preferredKey = next.key,
                            isProbe = true,
                        )
                        if (opened != null) {
                            AudioRecordFactory.releaseQuietly(opened.opened.record)
                            resetRouteStateUnlocked()
                        }
                    }
                }
            } finally {
                probingActive = false
                publishCurrentState()
            }
        }
    }

    private fun publishCurrentState() {
        val candidates = collectRawCandidates()
        val hasRecordPerm = hasRecordAudioPermission()
        val visible = if (hasRecordPerm) {
            candidates.filter { it.key in verifiedMicKeys }.map { it.toPublic() }
        } else {
            emptyList()
        }
        val pending = autoVerifyEnabled && hasRecordPerm &&
            candidates.any { it.key !in verifiedMicKeys && it.key !in unavailableMicKeys }
        _state.value = BtMicState(
            devices = visible,
            preferredKey = preferredKey,
            probing = probingActive || pending,
        )
    }

    /** 录音过程中检查当前蓝牙麦克风是否仍然在线。 */
    fun isBluetoothMicStillConnected(deviceKey: String?): Boolean {
        val candidates = collectRawCandidates()
        if (candidates.isEmpty()) return false
        if (!deviceKey.isNullOrBlank() && candidates.none { it.key == deviceKey }) return false
        val target = candidates.firstOrNull { it.key == deviceKey } ?: candidates.first()
        if (!target.isBle && target.btDevice != null) {
            val hfpAudio = queryHfpAudioConnected(target.btDevice)
            if (hfpAudio == false) return false
        }
        return true
    }

    /**
     * 为正式录音建立蓝牙麦克风链路并返回已实测路由在蓝牙上的 [OpenedBluetoothRecord]。
     * 若所有策略均无法调用该蓝牙设备的麦克风，立即将其标记为不可用并隐藏设备名，返回 null（绝不静默录本机麦）。
     */
    internal suspend fun openBluetoothAudioRecord(
        candidateRates: IntArray,
        preferredId: Int = -1,
        preferredKey: String? = this.preferredKey,
    ): OpenedBluetoothRecord? = routeMutex.withLock {
        awaitHeadsetProxyIfNeeded()
        openBluetoothAudioRecordUnlocked(
            candidateRates = candidateRates,
            preferredId = preferredId,
            preferredKey = preferredKey,
            isProbe = false,
        )
    }

    private suspend fun awaitHeadsetProxyIfNeeded() {
        if (headsetProxy != null || !hasBluetoothConnectPermission()) return
        requestHeadsetProxy()
        withTimeoutOrNull(1_200) {
            while (headsetProxy == null) delay(50)
        }
    }

    private suspend fun openBluetoothAudioRecordUnlocked(
        candidateRates: IntArray,
        preferredId: Int,
        preferredKey: String?,
        isProbe: Boolean,
    ): OpenedBluetoothRecord? {
        val candidates = collectRawCandidates().filter { it.key !in unavailableMicKeys }
        if (candidates.isEmpty()) return null

        val target = candidates.firstOrNull { preferredId >= 0 && it.id == preferredId }
            ?: candidates.firstOrNull { !preferredKey.isNullOrBlank() && it.key == preferredKey }
            ?: candidates.first()

        val orderedTiers = buildTierOrder(target, multiDevice = candidates.size > 1)
        for (tier in orderedTiers) {
            val opened = tryOpenWithTier(tier, target, candidateRates)
            if (opened != null) {
                cachedWinningTier[target.key] = tier
                unavailableMicKeys.remove(target.key)
                verifiedMicKeys.add(target.key)
                if (!isProbe) {
                    routed = true
                    publishCurrentState()
                }
                return OpenedBluetoothRecord(
                    opened = opened,
                    deviceName = target.name,
                    deviceKey = target.key,
                )
            }
            resetRouteStateUnlocked()
            delay(180)
        }

        // 所有蓝牙链路策略均未能真正调用该蓝牙麦克风：标记不可用并从音源列表中隐藏其名称
        resetRouteStateUnlocked()
        verifiedMicKeys.remove(target.key)
        unavailableMicKeys.add(target.key)
        cachedWinningTier.remove(target.key)
        publishCurrentState()
        return null
    }

    private fun buildTierOrder(target: RawCandidate, multiDevice: Boolean): List<RouteTier> {
        val base = buildList {
            if (target.isBle) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(RouteTier.MODERN_COMM_DEVICE)
            } else {
                // 优先使用与微信语音消息完全一致的 MODE_NORMAL + startBluetoothSco + AudioSource.MIC，
                // 避开部分平板 ROM 在 MODE_IN_COMMUNICATION + VOICE_COMMUNICATION 下被会议远场算法拉回本机麦的问题
                add(RouteTier.CLASSIC_SCO_NORMAL)
                if (target.btDevice != null) {
                    add(RouteTier.HFP_VOICE_RECOGNITION)
                }
                add(RouteTier.CLASSIC_SCO_COMM)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    add(RouteTier.MODERN_COMM_DEVICE)
                }
            }
        }
        val cached = cachedWinningTier[target.key]
        return if (cached != null && cached in base) {
            listOf(cached) + base.filter { it != cached }
        } else {
            base
        }
    }

    private suspend fun tryOpenWithTier(
        tier: RouteTier,
        target: RawCandidate,
        candidateRates: IntArray,
    ): OpenedAudioRecord? {
        resetRouteStateUnlocked()
        return when (tier) {
            RouteTier.CLASSIC_SCO_COMM -> tryClassicSco(target, candidateRates, AudioManager.MODE_IN_COMMUNICATION)
            RouteTier.CLASSIC_SCO_NORMAL -> tryClassicSco(target, candidateRates, AudioManager.MODE_NORMAL)
            RouteTier.MODERN_COMM_DEVICE -> tryModernCommDevice(target, candidateRates)
            RouteTier.HFP_VOICE_RECOGNITION -> tryHfpVoiceRecognition(target, candidateRates)
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun tryClassicSco(
        target: RawCandidate,
        candidateRates: IntArray,
        audioMode: Int,
    ): OpenedAudioRecord? {
        if (!audioManager.isBluetoothScoAvailableOffCall) return null
        val linkSignal = CompletableDeferred<Boolean>()
        var sawConnecting = false
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (isInitialStickyBroadcast) return
                when (intent?.action) {
                    AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED -> {
                        when (intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)) {
                            AudioManager.SCO_AUDIO_STATE_CONNECTING -> sawConnecting = true
                            AudioManager.SCO_AUDIO_STATE_CONNECTED -> linkSignal.complete(true)
                            AudioManager.SCO_AUDIO_STATE_DISCONNECTED,
                            AudioManager.SCO_AUDIO_STATE_ERROR -> {
                                if (sawConnecting) linkSignal.complete(false)
                            }
                        }
                    }
                    BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED -> {
                        when (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)) {
                            BluetoothHeadset.STATE_AUDIO_CONNECTING -> sawConnecting = true
                            BluetoothHeadset.STATE_AUDIO_CONNECTED -> linkSignal.complete(true)
                            BluetoothHeadset.STATE_AUDIO_DISCONNECTED -> {
                                if (sawConnecting) linkSignal.complete(false)
                            }
                        }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
            addAction(BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        val linkConnected = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { audioManager.clearCommunicationDevice() }
            }
            audioManager.isSpeakerphoneOn = false
            audioManager.mode = audioMode
            audioManager.startBluetoothSco()
            audioManager.isBluetoothScoOn = true
            activeScoStarted = true

            withTimeoutOrNull(3_200) {
                while (!linkSignal.isCompleted) {
                    if (queryHfpAudioConnected(target.btDevice) == true) {
                        linkSignal.complete(true)
                        break
                    }
                    delay(80)
                }
                linkSignal.await()
            } ?: (queryHfpAudioConnected(target.btDevice) == true)
        } finally {
            runCatching { appContext.unregisterReceiver(receiver) }
        }

        if (!linkConnected) return null
        audioManager.isSpeakerphoneOn = false
        audioManager.isBluetoothScoOn = true
        delay(220)

        val liveInput = findRawInputInfo(target)
        val sources = if (audioMode == AudioManager.MODE_NORMAL) {
            buildList {
                add(MediaRecorder.AudioSource.MIC to null)
                add(MediaRecorder.AudioSource.DEFAULT to null)
                add(MediaRecorder.AudioSource.VOICE_RECOGNITION to null)
                if (liveInput != null && shouldSetPreferredDevice(liveInput)) {
                    add(MediaRecorder.AudioSource.MIC to liveInput)
                }
            }
        } else {
            buildList {
                add(MediaRecorder.AudioSource.MIC to null)
                add(MediaRecorder.AudioSource.VOICE_RECOGNITION to null)
                add(MediaRecorder.AudioSource.VOICE_COMMUNICATION to null)
                if (liveInput != null && shouldSetPreferredDevice(liveInput)) {
                    add(MediaRecorder.AudioSource.MIC to liveInput)
                    add(MediaRecorder.AudioSource.VOICE_COMMUNICATION to liveInput)
                }
            }
        }
        return tryOpenVerifiedAudioRecord(sources, candidateRates, target)
    }

    private suspend fun tryModernCommDevice(
        target: RawCandidate,
        candidateRates: IntArray,
    ): OpenedAudioRecord? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val commDevices = audioManager.availableCommunicationDevices.filter { isBluetoothType(it.type) }
        if (commDevices.isEmpty()) return null

        val commTarget = commDevices.firstOrNull { d ->
            (target.isBle && d.type == AudioDeviceInfo.TYPE_BLE_HEADSET) ||
                (target.address.isNotBlank() && deviceAddress(d).equals(target.address, ignoreCase = true)) ||
                (target.id >= 0 && d.id == target.id)
        } ?: commDevices.first()

        audioManager.isSpeakerphoneOn = false
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        // 启动全零静音通信输出流，确保 Android 12+ AudioPolicyManager 激活 STRATEGY_PHONE 从而真正拉起高通 HAL 的 SCO 通路
        silentCommTrack.start()
        if (!audioManager.setCommunicationDevice(commTarget)) {
            silentCommTrack.stop()
            return null
        }

        var kickedLegacySco = false
        val startMs = android.os.SystemClock.elapsedRealtime()
        val linkReady = withTimeoutOrNull(3_600) {
            while (true) {
                val commMatched = audioManager.communicationDevice?.id == commTarget.id
                val rfLinkUp = if (commTarget.type == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                    true
                } else {
                    queryHfpAudioConnected(target.btDevice) ?: true
                }
                if (commMatched && rfLinkUp) break
                // 部分高通平板 ROM (ZUI / MIUI) setCommunicationDevice 仅切换策略但未拉起无线 eSCO，1.1s 后补发 SCO 握手激活无线链路
                if (!kickedLegacySco &&
                    commTarget.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO &&
                    android.os.SystemClock.elapsedRealtime() - startMs >= 1_100L
                ) {
                    kickedLegacySco = true
                    @Suppress("DEPRECATION")
                    runCatching {
                        audioManager.startBluetoothSco()
                        audioManager.isBluetoothScoOn = true
                        activeScoStarted = true
                    }
                }
                delay(80)
            }
            true
        } ?: false

        if (!linkReady) return null
        delay(220)

        val liveInput = findRawInputInfo(target)
        val sources = buildList {
            add(MediaRecorder.AudioSource.MIC to null)
            add(MediaRecorder.AudioSource.VOICE_COMMUNICATION to null)
            if (liveInput != null && shouldSetPreferredDevice(liveInput)) {
                add(MediaRecorder.AudioSource.MIC to liveInput)
                add(MediaRecorder.AudioSource.VOICE_COMMUNICATION to liveInput)
            }
            add(MediaRecorder.AudioSource.VOICE_RECOGNITION to null)
        }
        return tryOpenVerifiedAudioRecord(sources, candidateRates, target)
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private suspend fun tryHfpVoiceRecognition(
        target: RawCandidate,
        candidateRates: IntArray,
    ): OpenedAudioRecord? {
        if (!hasBluetoothConnectPermission()) return null
        val proxy = headsetProxy ?: return null
        val btDev = target.btDevice ?: runCatching { proxy.connectedDevices.firstOrNull() }.getOrNull() ?: return null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { audioManager.clearCommunicationDevice() }
        }
        audioManager.isSpeakerphoneOn = false
        audioManager.mode = AudioManager.MODE_NORMAL

        val started = runCatching { proxy.startVoiceRecognition(btDev) }.getOrDefault(false)
        if (!started) return null
        activeVoiceRecDevice = btDev

        val linkReady = withTimeoutOrNull(3_000) {
            while (queryHfpAudioConnected(btDev) != true) delay(80)
            true
        } ?: (queryHfpAudioConnected(btDev) == true)

        if (!linkReady) return null
        delay(220)

        val liveInput = findRawInputInfo(target)
        val sources = buildList {
            add(MediaRecorder.AudioSource.VOICE_RECOGNITION to null)
            add(MediaRecorder.AudioSource.MIC to null)
            add(MediaRecorder.AudioSource.VOICE_COMMUNICATION to null)
            if (liveInput != null && shouldSetPreferredDevice(liveInput)) {
                add(MediaRecorder.AudioSource.VOICE_RECOGNITION to liveInput)
            }
        }
        return tryOpenVerifiedAudioRecord(sources, candidateRates, target)
    }

    private fun tryOpenVerifiedAudioRecord(
        strategies: List<Pair<Int, AudioDeviceInfo?>>,
        candidateRates: IntArray,
        target: RawCandidate,
    ): OpenedAudioRecord? {
        for ((index, strategy) in strategies.withIndex()) {
            val (source, prefDev) = strategy
            val opened = AudioRecordFactory.openSingleStrategy(
                candidateRates = candidateRates,
                preferStereo = false,
                audioSource = source,
                preferredDevice = prefDev,
            ) ?: continue

            val rounds = if (index == 0) 10 else 6
            if (waitUntilRoutedToBluetooth(opened.record, target.btDevice, target.isBle, rounds)) {
                return opened
            }
            AudioRecordFactory.releaseQuietly(opened.record)
        }
        return null
    }

    /**
     * 严格实测当前 AudioRecord 是否真实采集蓝牙麦克风：
     * 1. read() 正常返回采样数据（>= 0）；
     * 2. AudioRecord.routedDevice 明确为 TYPE_BLUETOOTH_SCO 或 TYPE_BLE_HEADSET；
     * 3. 对于经典 HFP 耳机，BluetoothHeadset.isAudioConnected(btDevice) 确认无线 eSCO 音频链路真实在线；
     * 4. 连续两次读帧均稳定满足上述条件，杜绝刚启动瞬间被 HAL 切回本机麦的假阳性。
     */
    private fun waitUntilRoutedToBluetooth(
        r: AudioRecord,
        btDevice: BluetoothDevice?,
        isBle: Boolean,
        rounds: Int,
    ): Boolean {
        val probeBuf = ShortArray(320)
        var consecutiveHits = 0
        repeat(rounds) {
            val n = runCatching { r.read(probeBuf, 0, probeBuf.size) }.getOrDefault(-1)
            val routedDev = runCatching { r.routedDevice }.getOrNull()
            val devIsBt = AudioRecordFactory.isBluetoothDevice(routedDev)
            val rfAlive = if (isBle) {
                true
            } else {
                val hfp = queryHfpAudioConnected(btDevice)
                if (hfp != null) hfp else {
                    @Suppress("DEPRECATION")
                    audioManager.isBluetoothScoOn
                }
            }
            if (n >= 0 && devIsBt && rfAlive) {
                consecutiveHits++
                if (consecutiveHits >= 2) return true
            } else {
                consecutiveHits = 0
            }
            try {
                Thread.sleep(90)
            } catch (_: InterruptedException) {
                return false
            }
        }
        return false
    }

    @SuppressLint("MissingPermission")
    private fun queryHfpAudioConnected(targetDevice: BluetoothDevice?): Boolean? {
        if (!hasBluetoothConnectPermission()) return null
        val proxy = headsetProxy ?: return null
        return runCatching {
            if (targetDevice != null) {
                proxy.isAudioConnected(targetDevice)
            } else {
                val list = proxy.connectedDevices
                if (list.isEmpty()) false else list.any { proxy.isAudioConnected(it) }
            }
        }.getOrNull()
    }

    /**
     * 枚举当前真正具备麦克风通道（HFP 已连接或 BLE Headset 已连接）的原始蓝牙输入设备，
     * 彻底过滤仅连接 A2DP 的蓝牙音箱/耳机、关闭「通话音频」的耳机、蓝牙键鼠以及平板虚拟占位端口。
     */
    @SuppressLint("MissingPermission")
    private fun collectRawCandidates(): List<RawCandidate> {
        val result = ArrayList<RawCandidate>(4)
        val seenKeys = HashSet<String>()
        val allInputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)

        // 1. BLE Audio Headset (Android 12+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val hasCommBle = audioManager.availableCommunicationDevices.any {
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
            if (hasCommBle) {
                val bleInputs = allInputs.filter { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
                for (info in bleInputs) {
                    val addr = deviceAddress(info)
                    val label = resolveNameForInfo(info, addr) ?: continue
                    val candidate = RawCandidate(
                        id = info.id,
                        name = label,
                        address = addr,
                        btDevice = findBondedByAddress(addr),
                        isBle = true,
                    )
                    if (seenKeys.add(candidate.key)) result.add(candidate)
                }
            }
        }

        // 2. Classic Bluetooth HFP / SCO
        if (!audioManager.isBluetoothScoAvailableOffCall) return result
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val hasCommSco = audioManager.availableCommunicationDevices.any {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            }
            if (!hasCommSco) return result
        }
        val scoInputs = allInputs.filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        if (scoInputs.isEmpty()) return result

        if (hasBluetoothConnectPermission()) {
            val proxy = headsetProxy
            if (proxy != null) {
                val connectedHfp = runCatching { proxy.connectedDevices }.getOrNull().orEmpty()
                // 若 HFP 通话配置下没有任何已连接设备（例如仅连了 A2DP 音箱或关闭了通话音频），绝不显示蓝牙设备
                for (btDev in connectedHfp) {
                    val addr = runCatching { btDev.address }.getOrNull().orEmpty()
                    val matchedInput = scoInputs.firstOrNull {
                        addr.isNotBlank() && deviceAddress(it).equals(addr, ignoreCase = true)
                    } ?: scoInputs.first()
                    val label = resolveDeviceLabel(btDev)
                        ?: matchedInput.productName?.toString()?.trim()?.takeIf { !isSelfModelName(it) }
                        ?: continue
                    val candidate = RawCandidate(
                        id = matchedInput.id,
                        name = label,
                        address = addr,
                        btDevice = btDev,
                        isBle = false,
                    )
                    if (seenKeys.add(candidate.key)) result.add(candidate)
                }
            } else {
                // ProfileProxy 尚未回调的极短暂窗口：仅当系统明确报告 HEADSET 已连接且端口自带真实 MAC 时才采纳
                val adapter = runCatching { appContext.getSystemService(BluetoothManager::class.java)?.adapter }.getOrNull()
                val hfpConnected = runCatching {
                    adapter?.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothProfile.STATE_CONNECTED
                }.getOrDefault(false)
                if (hfpConnected) {
                    for (info in scoInputs) {
                        val addr = deviceAddress(info)
                        if (addr.isBlank()) continue
                        val label = resolveNameForInfo(info, addr) ?: continue
                        val candidate = RawCandidate(
                            id = info.id,
                            name = label,
                            address = addr,
                            btDevice = findBondedByAddress(addr),
                            isBle = false,
                        )
                        if (seenKeys.add(candidate.key)) result.add(candidate)
                    }
                }
            }
        } else {
            for (info in scoInputs) {
                val addr = deviceAddress(info)
                val label = info.productName?.toString()?.trim()?.takeIf { !isSelfModelName(it) } ?: continue
                val candidate = RawCandidate(
                    id = info.id,
                    name = label,
                    address = addr,
                    btDevice = null,
                    isBle = false,
                )
                if (seenKeys.add(candidate.key)) result.add(candidate)
            }
        }
        return result
    }

    private fun findRawInputInfo(target: RawCandidate): AudioDeviceInfo? {
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .filter { isBluetoothType(it.type) }
        if (inputs.isEmpty()) return null
        if (target.isBle && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }?.let { return it }
        }
        if (target.address.isNotBlank()) {
            inputs.firstOrNull { deviceAddress(it).equals(target.address, ignoreCase = true) }?.let { return it }
        }
        if (target.id >= 0) {
            inputs.firstOrNull { it.id == target.id }?.let { return it }
        }
        return inputs.firstOrNull()
    }

    private fun resolveNameForInfo(info: AudioDeviceInfo, addr: String): String? {
        if (addr.isNotBlank()) {
            findBondedByAddress(addr)?.let { dev ->
                resolveDeviceLabel(dev)?.let { return it }
            }
        }
        val raw = info.productName?.toString()?.trim().orEmpty()
        if (raw.isNotBlank() && !isSelfModelName(raw)) return raw
        return null
    }

    @SuppressLint("MissingPermission")
    private fun findBondedByAddress(addr: String): BluetoothDevice? {
        if (addr.isBlank() || !hasBluetoothConnectPermission()) return null
        return runCatching {
            val bm = appContext.getSystemService(BluetoothManager::class.java)
            bm?.adapter?.bondedDevices?.firstOrNull { it.address.equals(addr, ignoreCase = true) }
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    private fun resolveDeviceLabel(device: BluetoothDevice): String? {
        val alias = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { device.alias }.getOrNull()
        } else null
        return alias?.trim()?.takeIf { it.isNotBlank() && !isSelfModelName(it) }
            ?: runCatching { device.name }.getOrNull()?.trim()?.takeIf { it.isNotBlank() && !isSelfModelName(it) }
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

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun isInPhoneCall(): Boolean {
        val m = audioManager.mode
        return m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_RINGTONE
    }

    private fun isBluetoothType(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_HEADSET)

    private fun isAnyBluetoothAudioType(type: Int): Boolean =
        isBluetoothType(type) ||
            type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_SPEAKER)

    private fun deviceAddress(info: AudioDeviceInfo): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.address.orEmpty() else ""

    private fun shouldSetPreferredDevice(info: AudioDeviceInfo): Boolean =
        info.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO || deviceAddress(info).isNotBlank()

    fun releaseRoute() {
        routed = false
        resetRouteStateUnlocked()
        // 录音释放后，若有待校验的新设备则继续触发
        if (autoVerifyEnabled) {
            refresh()
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun resetRouteStateUnlocked() {
        silentCommTrack.stop()
        activeVoiceRecDevice?.let { dev ->
            activeVoiceRecDevice = null
            if (hasBluetoothConnectPermission()) {
                runCatching { headsetProxy?.stopVoiceRecognition(dev) }
            }
        }
        if (activeScoStarted || audioManager.isBluetoothScoOn) {
            activeScoStarted = false
            runCatching { audioManager.isBluetoothScoOn = false }
            runCatching { audioManager.stopBluetoothSco() }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { audioManager.clearCommunicationDevice() }
        }
        runCatching {
            if (!isInPhoneCall()) {
                audioManager.mode = AudioManager.MODE_NORMAL
            }
        }
    }

    /**
     * 零线程、全零 PCM 静音循环的 VOICE_COMMUNICATION 输出流：
     * 解决 Android 12+ 单录音应用无 STRATEGY_PHONE 输出流时 setCommunicationDevice 不拉起蓝牙 SCO 的系统缺陷。
     */
    private class SilentCommTrack {
        private var track: AudioTrack? = null

        fun start() {
            if (track != null) return
            runCatching {
                val sampleRate = 16000
                val minBytes = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                ).coerceAtLeast(3200)
                val samples = ShortArray((minBytes / 2).coerceAtLeast(1600))
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val format = AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
                val t = AudioTrack(
                    attrs,
                    format,
                    samples.size * 2,
                    AudioTrack.MODE_STATIC,
                    AudioManager.AUDIO_SESSION_ID_GENERATE,
                )
                if (t.state == AudioTrack.STATE_INITIALIZED) {
                    t.write(samples, 0, samples.size)
                    t.setLoopPoints(0, samples.size, -1)
                    t.play()
                    track = t
                } else {
                    t.release()
                }
            }
        }

        fun stop() {
            val t = track ?: return
            track = null
            runCatching { t.pause() }
            runCatching { t.flush() }
            runCatching { t.stop() }
            runCatching { t.release() }
        }
    }
}
