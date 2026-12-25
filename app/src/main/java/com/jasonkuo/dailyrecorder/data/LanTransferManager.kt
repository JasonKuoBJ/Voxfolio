package com.jasonkuo.dailyrecorder.data

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

data class LanPeer(
    val name: String,
    val host: String,
    val port: Int,
    val lastSeenMs: Long = System.currentTimeMillis(),
    val instanceId: String = "",
) {
    val id: String get() = "$host:$port"
}

data class ReceiveProgress(
    val fileName: String,
    val bytesReceived: Long,
    val totalBytes: Long,
) {
    val fraction: Float get() = if (totalBytes > 0L) (bytesReceived.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
}

data class ReceivedFileInfo(
    val fileName: String,
    val day: String,
    val sizeBytes: Long,
    val savedPath: String,
)

data class SendProgress(
    val fileIndex: Int,
    val fileCount: Int,
    val fileName: String,
    val bytesSent: Long,
    val totalBytes: Long,
) {
    val fraction: Float get() = if (totalBytes > 0L) (bytesSent.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
}

data class ReceiverState(
    val running: Boolean = false,
    val localIp: String? = null,
    val port: Int = 0,
    val deviceName: String = LanTransferManager.defaultDeviceName(),
    val currentReceive: ReceiveProgress? = null,
    val receivedFiles: List<ReceivedFileInfo> = emptyList(),
    val error: String? = null,
)

/**
 * 局域网点对点互传管理器（纯本地 Wi-Fi，无第三方依赖）：
 * - 设备发现：同时使用 Android NsdManager (mDNS) + UDP 广播信标，兼容绝大多数家用路由器；同时支持手动 IP:端口直连。
 * - 文件传输：轻量级 HTTP 流式传输（64 KB 缓冲），直接落盘到目标设备的 Recordings/每日录音/yyyy-MM-dd/。
 */
class LanTransferManager(
    context: Context,
    private val repo: RecordingRepository,
    private val onFileReceived: () -> Unit,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val instanceId = UUID.randomUUID().toString().take(8)

    private val _receiverState = MutableStateFlow(ReceiverState())
    val receiverState: StateFlow<ReceiverState> = _receiverState.asStateFlow()

    private val _peers = MutableStateFlow<List<LanPeer>>(emptyList())
    val peers: StateFlow<List<LanPeer>> = _peers.asStateFlow()

    private val _discovering = MutableStateFlow(false)
    val discovering: StateFlow<Boolean> = _discovering.asStateFlow()

    private val peerMap = ConcurrentHashMap<String, LanPeer>()

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var beaconJob: Job? = null
    private var nsdRegistrationListener: NsdManager.RegistrationListener? = null

    private var udpListenJob: Job? = null
    private var peerPruneJob: Job? = null
    private var nsdDiscoveryListener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    // ---------------- 接收端 ----------------

    fun startReceiving() {
        if (_receiverState.value.running) return
        val deviceName = defaultDeviceName()
        val ip = findLocalIpv4()
        val server = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(DEFAULT_HTTP_PORT))
            }
        } catch (_: Exception) {
            try {
                ServerSocket(0)
            } catch (e: Exception) {
                _receiverState.value = ReceiverState(running = false, error = e.message ?: "Cannot start server")
                return
            }
        }
        val port = server.localPort
        serverSocket = server
        _receiverState.value = ReceiverState(
            running = true,
            localIp = ip,
            port = port,
            deviceName = deviceName,
            receivedFiles = _receiverState.value.receivedFiles,
        )

        acceptJob = scope.launch {
            while (isActive) {
                val client = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                launch { handleClient(client, deviceName) }
            }
        }

        registerNsdService(deviceName, port)
        beaconJob = scope.launch {
            val payload = buildBeaconJson(deviceName, port, instanceId).toByteArray(Charsets.UTF_8)
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket().apply { broadcast = true }
                while (isActive) {
                    val targets = findBroadcastAddresses()
                    for (addr in targets) {
                        runCatching {
                            val packet = DatagramPacket(payload, payload.size, addr, UDP_BEACON_PORT)
                            sock.send(packet)
                        }
                    }
                    delay(1_200)
                }
            } catch (_: Exception) {
            } finally {
                runCatching { sock?.close() }
            }
        }
    }

    fun stopReceiving() {
        beaconJob?.cancel()
        beaconJob = null
        acceptJob?.cancel()
        acceptJob = null
        unregisterNsdService()
        runCatching { serverSocket?.close() }
        serverSocket = null
        _receiverState.update { it.copy(running = false, currentReceive = null) }
    }

    fun clearReceivedHistory() {
        _receiverState.update { it.copy(receivedFiles = emptyList()) }
    }

    private fun handleClient(socket: Socket, deviceName: String) {
        socket.use { sock ->
            sock.soTimeout = 30_000
            val input = BufferedInputStream(sock.getInputStream(), 64 * 1024)
            val output = BufferedOutputStream(sock.getOutputStream())
            val req = parseHttpRequest(input) ?: return

            when {
                req.method == "GET" && req.path == "/ping" -> {
                    val body = JSONObject()
                        .put("app", APP_TAG)
                        .put("name", deviceName)
                        .toString()
                        .toByteArray(Charsets.UTF_8)
                    writeHttpResponse(output, 200, "OK", "application/json; charset=utf-8", body)
                }

                req.method == "POST" && req.path == "/upload" -> {
                    handleUpload(req, input, output)
                }

                else -> {
                    writeHttpResponse(output, 404, "Not Found", "text/plain", "Not Found".toByteArray())
                }
            }
        }
    }

    private fun handleUpload(req: ParsedHttpRequest, input: InputStream, output: BufferedOutputStream) {
        val contentLength = req.headers["content-length"]?.toLongOrNull() ?: -1L
        if (contentLength <= 0L) {
            writeHttpResponse(output, 400, "Bad Request", "text/plain", "Missing Content-Length".toByteArray())
            return
        }
        val rawName = req.headers["x-filename"]?.let {
            runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it)
        }.orEmpty()
        val ext = rawName.substringAfterLast('.', "").lowercase()
        if (ext != "m4a" && ext != "wav") {
            writeHttpResponse(output, 400, "Bad Request", "text/plain", "Unsupported audio format".toByteArray())
            return
        }
        val baseName = rawName.substringBeforeLast('.').ifBlank { "recording" }
        val targetDay = req.headers["x-day"]?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: LocalDate.now()
        val modifiedMs = req.headers["x-modified"]?.toLongOrNull() ?: System.currentTimeMillis()

        val dir = repo.dayDir(targetDay)
        val dst = repo.uniqueFile(dir, baseName, ext)
        val tmp = File(dir, "${dst.name}.recv.part")

        _receiverState.update {
            it.copy(currentReceive = ReceiveProgress(dst.name, 0L, contentLength))
        }

        try {
            var remaining = contentLength
            var received = 0L
            val buf = ByteArray(64 * 1024)
            var lastUiUpdate = 0L
            FileOutputStream(tmp).use { fos ->
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = input.read(buf, 0, toRead)
                    if (n <= 0) throw IOException("Connection closed early")
                    fos.write(buf, 0, n)
                    remaining -= n
                    received += n
                    val now = System.currentTimeMillis()
                    if (now - lastUiUpdate >= 100L || remaining == 0L) {
                        lastUiUpdate = now
                        _receiverState.update {
                            it.copy(currentReceive = ReceiveProgress(dst.name, received, contentLength))
                        }
                    }
                }
                fos.flush()
            }
            if (!tmp.renameTo(dst)) {
                tmp.copyTo(dst, overwrite = true)
                tmp.delete()
            }
            if (modifiedMs > 0L) {
                dst.setLastModified(modifiedMs)
            }
            repo.notifyMediaScanner(dst)

            val info = ReceivedFileInfo(
                fileName = dst.name,
                day = targetDay.toString(),
                sizeBytes = dst.length(),
                savedPath = dst.absolutePath,
            )
            _receiverState.update {
                it.copy(
                    currentReceive = null,
                    receivedFiles = listOf(info) + it.receivedFiles,
                )
            }
            onFileReceived()

            val body = JSONObject()
                .put("saved", dst.name)
                .put("day", targetDay.toString())
                .toString()
                .toByteArray(Charsets.UTF_8)
            writeHttpResponse(output, 200, "OK", "application/json; charset=utf-8", body)
        } catch (e: Exception) {
            tmp.delete()
            _receiverState.update { it.copy(currentReceive = null) }
            runCatching {
                writeHttpResponse(output, 500, "Internal Server Error", "text/plain", (e.message ?: "Error").toByteArray())
            }
        }
    }

    private fun writeHttpResponse(
        out: BufferedOutputStream,
        code: Int,
        reason: String,
        contentType: String,
        body: ByteArray,
    ) {
        val header = buildString {
            append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(body)
        out.flush()
    }

    // ---------------- 设备发现（发送端） ----------------

    fun startDiscovery() {
        if (_discovering.value) return
        _discovering.value = true
        peerMap.clear()
        _peers.value = emptyList()
        acquireMulticastLock()
        startNsdDiscovery()

        udpListenJob = scope.launch {
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 1_500
                    bind(InetSocketAddress(UDP_BEACON_PORT))
                }
                val buf = ByteArray(1024)
                while (isActive) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        sock.receive(packet)
                        val raw = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                        val host = packet.address?.hostAddress ?: continue
                        val peer = parseBeaconJson(raw, host) ?: continue
                        recordPeer(peer)
                    } catch (_: SocketTimeoutException) {
                    }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { sock?.close() }
            }
        }

        peerPruneJob = scope.launch {
            while (isActive) {
                delay(3_000)
                val cutoff = System.currentTimeMillis() - PEER_TTL_MS
                var changed = false
                for ((k, v) in peerMap) {
                    if (v.lastSeenMs < cutoff) {
                        peerMap.remove(k)
                        changed = true
                    }
                }
                if (changed) emitPeers()
            }
        }
    }

    fun stopDiscovery() {
        _discovering.value = false
        udpListenJob?.cancel()
        udpListenJob = null
        peerPruneJob?.cancel()
        peerPruneJob = null
        stopNsdDiscovery()
        releaseMulticastLock()
    }

    private fun recordPeer(peer: LanPeer) {
        if (peer.instanceId.isNotEmpty() && peer.instanceId == instanceId) return
        val localIps = findAllLocalIpv4s()
        if (peer.host in localIps) return
        peerMap[peer.id] = peer.copy(lastSeenMs = System.currentTimeMillis())
        emitPeers()
    }

    private fun emitPeers() {
        _peers.value = peerMap.values.sortedBy { it.name.lowercase() }
    }

    // ---------------- 发送端 HTTP 客户端 ----------------

    suspend fun verifyPeer(host: String, port: Int): LanPeer? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL("http://$host:$port/ping").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 3_000
                readTimeout = 3_000
            }
            if (conn.responseCode != 200) return@withContext null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            if (json.optString("app") != APP_TAG) return@withContext null
            val name = json.optString("name").ifBlank { host }
            LanPeer(name = name, host = host, port = port)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun sendFiles(
        host: String,
        port: Int,
        recordings: List<Recording>,
        onProgress: (SendProgress) -> Unit,
    ): Int = withContext(Dispatchers.IO) {
        var sentCount = 0
        val total = recordings.size
        recordings.forEachIndexed { idx, rec ->
            coroutineContext.ensureActive()
            sendSingleFile(host, port, rec, idx + 1, total, onProgress)
            sentCount++
        }
        sentCount
    }

    private suspend fun sendSingleFile(
        host: String,
        port: Int,
        rec: Recording,
        index: Int,
        totalCount: Int,
        onProgress: (SendProgress) -> Unit,
    ) {
        val file = rec.file
        val totalBytes = file.length()
        if (!file.exists() || totalBytes <= 0L) {
            throw IOException("File not found: ${file.name}")
        }
        var conn: HttpURLConnection? = null
        try {
            conn = (URL("http://$host:$port/upload").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 8_000
                readTimeout = 30_000
                setFixedLengthStreamingMode(totalBytes)
                setRequestProperty("Content-Type", "application/octet-stream")
                setRequestProperty("X-Filename", URLEncoder.encode(file.name, "UTF-8"))
                setRequestProperty("X-Day", rec.day.toString())
                setRequestProperty("X-Modified", rec.modifiedAt.toString())
            }
            onProgress(SendProgress(index, totalCount, file.name, 0L, totalBytes))
            val buf = ByteArray(64 * 1024)
            var sent = 0L
            var lastReport = 0L
            FileInputStream(file).use { fis ->
                conn.outputStream.use { out ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = fis.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        sent += n
                        val now = System.currentTimeMillis()
                        if (now - lastReport >= 80L || sent == totalBytes) {
                            lastReport = now
                            onProgress(SendProgress(index, totalCount, file.name, sent, totalBytes))
                        }
                    }
                    out.flush()
                }
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = runCatching { conn.errorStream?.bufferedReader()?.readText() }.getOrNull()
                throw IOException("HTTP $code ${err.orEmpty()}".trim())
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            conn?.disconnect()
        }
    }

    // ---------------- NSD (mDNS) ----------------

    private fun registerNsdService(deviceName: String, port: Int) {
        runCatching {
            val nsd = appContext.getSystemService(NsdManager::class.java) ?: return
            val info = NsdServiceInfo().apply {
                serviceName = "Voxfolio-$instanceId-$deviceName"
                serviceType = NSD_SERVICE_TYPE
                setPort(port)
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            }
            nsdRegistrationListener = listener
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    private fun unregisterNsdService() {
        val listener = nsdRegistrationListener ?: return
        nsdRegistrationListener = null
        runCatching {
            appContext.getSystemService(NsdManager::class.java)?.unregisterService(listener)
        }
    }

    @Suppress("DEPRECATION")
    private fun startNsdDiscovery() {
        runCatching {
            val nsd = appContext.getSystemService(NsdManager::class.java) ?: return
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(serviceType: String) {}
                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (!serviceInfo.serviceType.contains("voxfolio", ignoreCase = true)) return
                    runCatching {
                        nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                            override fun onServiceResolved(info: NsdServiceInfo) {
                                val host = info.host?.hostAddress ?: return
                                val port = info.port
                                if (port <= 0) return
                                val stripped = info.serviceName.removePrefix("Voxfolio-")
                                val peerInstanceId = if (stripped.length > 9 && stripped[8] == '-') {
                                    stripped.substring(0, 8)
                                } else ""
                                val displayName = if (peerInstanceId.isNotEmpty()) {
                                    stripped.substring(9).ifBlank { host }
                                } else {
                                    stripped.ifBlank { host }
                                }
                                recordPeer(LanPeer(name = displayName, host = host, port = port, instanceId = peerInstanceId))
                            }
                        })
                    }
                }
                override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }
            nsdDiscoveryListener = listener
            nsd.discoverServices(NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    private fun stopNsdDiscovery() {
        val listener = nsdDiscoveryListener ?: return
        nsdDiscoveryListener = null
        runCatching {
            appContext.getSystemService(NsdManager::class.java)?.stopServiceDiscovery(listener)
        }
    }

    private fun acquireMulticastLock() {
        runCatching {
            if (multicastLock?.isHeld == true) return
            val wm = appContext.getSystemService(WifiManager::class.java) ?: return
            multicastLock = wm.createMulticastLock("VoxfolioLanDiscovery").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        }
        multicastLock = null
    }

    fun release() {
        stopReceiving()
        stopDiscovery()
    }

    // ---------------- 网络与协议工具 ----------------

    private fun findAllLocalIpv4s(): Set<String> {
        val ips = HashSet<String>()
        ips += "127.0.0.1"
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (iface in ifaces) {
                if (!iface.isUp) continue
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address) {
                        addr.hostAddress?.let { ips += it }
                    }
                }
            }
        }
        return ips
    }

    private fun findLocalIpv4(): String? = runCatching {
        val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        val candidates = mutableListOf<Pair<Int, String>>()
        for (iface in ifaces) {
            if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
            val name = iface.name.lowercase()
            val priority = when {
                name.startsWith("wlan") || name.startsWith("ap") -> 0
                name.startsWith("eth") -> 1
                else -> 2
            }
            for (addr in iface.inetAddresses.toList()) {
                if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                    candidates += priority to addr.hostAddress.orEmpty()
                }
            }
        }
        candidates.minByOrNull { it.first }?.second
    }.getOrNull()

    private fun findBroadcastAddresses(): List<InetAddress> {
        val set = LinkedHashSet<InetAddress>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (ia in iface.interfaceAddresses) {
                    ia.broadcast?.let { if (it is Inet4Address) set += it }
                }
            }
        }
        runCatching { set += InetAddress.getByName("255.255.255.255") }
        return set.toList()
    }

    internal data class ParsedHttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
    )

    companion object {
        const val APP_TAG = "voxfolio"
        const val DEFAULT_HTTP_PORT = 45872
        const val UDP_BEACON_PORT = 45871
        const val NSD_SERVICE_TYPE = "_voxfolio._tcp."
        private const val PEER_TTL_MS = 8_000L

        fun defaultDeviceName(): String {
            val model = Build.MODEL?.trim().orEmpty()
            val brand = Build.BRAND?.trim().orEmpty()
            return when {
                model.isBlank() -> "Android"
                brand.isNotBlank() && !model.startsWith(brand, ignoreCase = true) -> "$brand $model"
                else -> model
            }
        }

        internal fun buildBeaconJson(deviceName: String, port: Int, instanceId: String = ""): String {
            val escaped = deviceName.replace("\\", "\\\\").replace("\"", "\\\"")
            return if (instanceId.isNotBlank()) {
                """{"app":"$APP_TAG","id":"$instanceId","name":"$escaped","port":$port}"""
            } else {
                """{"app":"$APP_TAG","name":"$escaped","port":$port}"""
            }
        }

        internal fun parseBeaconJson(raw: String, senderHost: String): LanPeer? {
            if (senderHost.isBlank()) return null
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
            val app = extractJsonString(trimmed, "app") ?: return null
            if (app != APP_TAG) return null
            val port = extractJsonInt(trimmed, "port") ?: return null
            if (port !in 1..65535) return null
            val name = extractJsonString(trimmed, "name")?.ifBlank { senderHost } ?: senderHost
            val id = extractJsonString(trimmed, "id").orEmpty()
            return LanPeer(name = name, host = senderHost, port = port, instanceId = id)
        }

        internal fun parseHostPort(input: String, defaultPort: Int = DEFAULT_HTTP_PORT): Pair<String, Int>? {
            val clean = input.trim()
                .removePrefix("http://")
                .removePrefix("https://")
                .substringBefore("/")
                .trim()
            if (clean.isBlank()) return null
            val colonIdx = clean.lastIndexOf(':')
            return if (colonIdx > 0) {
                val host = clean.substring(0, colonIdx).trim()
                val port = clean.substring(colonIdx + 1).trim().toIntOrNull() ?: return null
                if (host.isBlank() || port !in 1..65535) null else host to port
            } else {
                clean to defaultPort
            }
        }

        internal fun parseHttpRequest(input: InputStream): ParsedHttpRequest? {
            val requestLine = readAsciiLine(input) ?: return null
            val parts = requestLine.trim().split(" ")
            if (parts.size < 2) return null
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore("?")
            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) {
                    val key = line.substring(0, idx).trim().lowercase()
                    val value = line.substring(idx + 1).trim()
                    headers[key] = value
                }
            }
            return ParsedHttpRequest(method, path, headers)
        }

        private fun readAsciiLine(input: InputStream): String? {
            val out = ByteArrayOutputStream(128)
            var prev = -1
            var any = false
            while (true) {
                val b = input.read()
                if (b == -1) return if (any) out.toString("US-ASCII") else null
                any = true
                if (b == '\n'.code) {
                    val bytes = out.toByteArray()
                    val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                    return String(bytes, 0, len, Charsets.US_ASCII)
                }
                if (out.size() > 8192) return null
                out.write(b)
                prev = b
            }
        }

        private fun extractJsonString(json: String, key: String): String? {
            val pattern = Regex("\"$key\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
            val match = pattern.find(json) ?: return null
            return match.groupValues[1]
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
        }

        private fun extractJsonInt(json: String, key: String): Int? {
            val pattern = Regex("\"$key\"\\s*:\\s*(\\d+)")
            return pattern.find(json)?.groupValues?.get(1)?.toIntOrNull()
        }
    }
}
