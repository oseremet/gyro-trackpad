package com.btremote.app.network

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val TAG = "MacCompanionClient"

/**
 * Optional zero-config LAN/USB bridge to `LinkpadHelper.app` on macOS.
 *
 * Works via TWO paths simultaneously so neither macOS Firewall nor Wi-Fi quirks get in the way:
 * 1. **Phone Bonjour Server (`_linkpadphone._tcp`):** Phone opens an ephemeral TCP ServerSocket
 *    and advertises via NSD. `LinkpadHelper.app` on macOS discovers the phone and connects
 *    OUTBOUND (macOS Application Firewall never blocks outbound connections!).
 * 2. **USB / LAN Outbound Client (`_linkpad._tcp` & `127.0.0.1:19847`):** Fallback for USB
 *    `adb reverse tcp:19847 tcp:19847` or when macOS Firewall allows incoming connections.
 *
 * When NOT connected, Linkpad seamlessly uses standard Bluetooth Classic HID scrolling.
 */
@Singleton
class MacCompanionClient @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val nsdManager: NsdManager? =
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val sendQueue = LinkedBlockingQueue<String>(256)
    private val running = AtomicBoolean(false)
    private val sessionActive = AtomicBoolean(false)

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _connectedHostName = MutableStateFlow<String?>(null)
    val connectedHostName: StateFlow<String?> = _connectedHostName.asStateFlow()

    private val _isMacTextInputFocused = MutableStateFlow(false)
    val isMacTextInputFocused: StateFlow<Boolean> = _isMacTextInputFocused.asStateFlow()

    private val _hasNetworkPermission = MutableStateFlow(checkInternetPermission())
    val hasNetworkPermission: StateFlow<Boolean> = _hasNetworkPermission.asStateFlow()

    @Volatile
    private var discoveredHost: Pair<InetAddress, Int>? = null
    @Volatile
    private var discoveredName: String? = null

    private var discoveryRegistered = false
    private var phoneServiceRegistered = false
    private var serverJob: Job? = null
    private var clientJob: Job? = null
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var activeSocket: Socket? = null
    private val resolveExecutor = Executors.newSingleThreadExecutor()

    private val registrationListener = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(info: NsdServiceInfo) {
            Log.i(TAG, "Registered phone NSD service: ${info.serviceName} (${info.serviceType})")
        }
        override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
            Log.w(TAG, "Phone NSD registrationFailed: $errorCode")
            phoneServiceRegistered = false
        }
        override fun onServiceUnregistered(info: NsdServiceInfo) {
            phoneServiceRegistered = false
        }
        override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
            phoneServiceRegistered = false
        }
    }

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            Log.w(TAG, "NSD startDiscoveryFailed: $errorCode")
            discoveryRegistered = false
        }
        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            discoveryRegistered = false
        }
        override fun onDiscoveryStarted(serviceType: String) {
            Log.i(TAG, "NSD discovering $serviceType")
        }
        override fun onDiscoveryStopped(serviceType: String) {
            discoveryRegistered = false
        }
        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            if (!serviceInfo.serviceType.contains("linkpad", ignoreCase = true)) return
            if (serviceInfo.serviceType.contains("linkpadphone", ignoreCase = true)) return
            Log.i(TAG, "NSD found Mac helper: ${serviceInfo.serviceName}")
            resolveService(serviceInfo)
        }
        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            if (serviceInfo.serviceName == discoveredName) {
                discoveredHost = null
                discoveredName = null
            }
        }
    }

    private fun checkInternetPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.INTERNET) == PackageManager.PERMISSION_GRANTED

    fun hasInternetPermission(): Boolean {
        val granted = checkInternetPermission()
        if (_hasNetworkPermission.value != granted) {
            _hasNetworkPermission.value = granted
        }
        return granted
    }

    /** Re-checks Android INTERNET/Network permission (e.g. after returning from App Info on GrapheneOS). */
    fun refreshPermissionState() {
        val granted = hasInternetPermission()
        if (granted && running.get()) {
            startNsdDiscovery()
        }
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        if (!hasInternetPermission()) {
            Log.w(TAG, "INTERNET permission is currently revoked — Mac Companion disabled until granted")
        }
        startPhoneServerAndAdvertise()
        startNsdDiscovery()
        startOutboundLoop()
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        stopPhoneServiceRegistration()
        stopNsdDiscovery()
        serverJob?.cancel()
        clientJob?.cancel()
        serverJob = null
        clientJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        closeActiveSocket()
        _isConnected.value = false
        _connectedHostName.value = null
        _isMacTextInputFocused.value = false
    }

    // ── Non-blocking Native Trackpad Scroll Senders ────────────────────

    fun sendScrollCancel() {
        if (!_isConnected.value) return
        enqueueLine("""{"t":"s","p":"x"}""")
    }

    fun sendScrollBegin() {
        if (!_isConnected.value) return
        enqueueLine("""{"t":"s","p":"b"}""")
    }

    fun sendScrollDelta(dxPx: Float, dyPx: Float) {
        if (!_isConnected.value) return
        if (dxPx == 0f && dyPx == 0f) return
        val line = String.format(Locale.US, """{"t":"s","p":"c","dx":%.2f,"dy":%.2f}""", dxPx, dyPx)
        enqueueLine(line)
    }

    fun sendScrollEnd(vxPxPerSec: Float, vyPxPerSec: Float) {
        if (!_isConnected.value) return
        val line = String.format(Locale.US, """{"t":"s","p":"e","vx":%.1f,"vy":%.1f}""", vxPxPerSec, vyPxPerSec)
        enqueueLine(line)
    }

    /** Moves the macOS cursor to the center of the largest (TV / main) display with a visual finder halo. */
    fun sendCenterCursor() {
        if (!_isConnected.value) return
        enqueueLine("""{"t":"c"}""")
    }

    /** Moves the macOS cursor to normalized absolute display coordinates [0..1] x [0..1]. */
    fun sendAbsoluteCursor(x: Float, y: Float) {
        if (!_isConnected.value) return
        val cx = x.coerceIn(0f, 1f)
        val cy = y.coerceIn(0f, 1f)
        val line = String.format(Locale.US, """{"t":"m","x":%.4f,"y":%.4f}""", cx, cy)
        enqueueLine(line)
    }

    private fun enqueueLine(line: String) {
        if (!sendQueue.offer(line)) {
            sendQueue.poll()
            sendQueue.offer(line)
        }
    }

    // ── Path 1: Phone Server + Bonjour Advertisement (Firewall-free on Mac!) ──

    private fun startPhoneServerAndAdvertise() {
        serverJob?.cancel()
        serverJob = scope.launch {
            while (isActive && running.get()) {
                if (!hasInternetPermission()) {
                    delay(3_000L)
                    continue
                }
                try {
                    val ss = ServerSocket(0)
                    serverSocket = ss
                    val localPort = ss.localPort
                    Log.i(TAG, "Phone helper listener ready on port $localPort")
                    registerPhoneNsdService(localPort)

                    while (isActive && running.get() && !ss.isClosed) {
                        val incoming = ss.accept()
                        if (sessionActive.compareAndSet(false, true)) {
                            try {
                                runSocketSession(incoming, "Mac Helper (Wi-Fi)")
                            } finally {
                                sessionActive.set(false)
                            }
                        } else {
                            runCatching { incoming.close() }
                        }
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "Phone server loop: ${t.message}")
                    stopPhoneServiceRegistration()
                    runCatching { serverSocket?.close() }
                    serverSocket = null
                    delay(3_000L)
                }
            }
        }
    }

    private fun registerPhoneNsdService(port: Int) {
        val mgr = nsdManager ?: return
        stopPhoneServiceRegistration()
        val info = NsdServiceInfo().apply {
            serviceName = "Linkpad-${Build.MODEL.take(16)}"
            serviceType = PHONE_SERVICE_TYPE
            setPort(port)
        }
        runCatching {
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, registrationListener)
            phoneServiceRegistered = true
        }.onFailure {
            Log.w(TAG, "registerService failed: ${it.message}")
        }
    }

    private fun stopPhoneServiceRegistration() {
        val mgr = nsdManager ?: return
        if (!phoneServiceRegistered) return
        runCatching { mgr.unregisterService(registrationListener) }
        phoneServiceRegistered = false
    }

    // ── Path 2: Outbound Client (USB adb reverse + Mac NSD fallback) ───

    private fun startNsdDiscovery() {
        val mgr = nsdManager ?: return
        if (discoveryRegistered || !hasInternetPermission()) return
        runCatching {
            mgr.discoverServices(MAC_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            discoveryRegistered = true
        }.onFailure {
            Log.w(TAG, "discoverServices failed: ${it.message}")
        }
    }

    private fun stopNsdDiscovery() {
        val mgr = nsdManager ?: return
        if (!discoveryRegistered) return
        runCatching { mgr.stopServiceDiscovery(discoveryListener) }
        discoveryRegistered = false
    }

    private fun resolveService(serviceInfo: NsdServiceInfo) {
        val mgr = nsdManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                lateinit var cb: NsdManager.ServiceInfoCallback
                cb = object : NsdManager.ServiceInfoCallback {
                    override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = Unit
                    override fun onServiceUpdated(updated: NsdServiceInfo) {
                        val addr = updated.hostAddresses.firstOrNull { it is Inet4Address }
                            ?: updated.hostAddresses.firstOrNull()
                        if (addr != null && updated.port > 0) {
                            discoveredHost = addr to updated.port
                            discoveredName = updated.serviceName
                            Log.i(TAG, "Resolved Mac helper: ${updated.serviceName} @ ${addr.hostAddress}:${updated.port}")
                            runCatching { mgr.unregisterServiceInfoCallback(cb) }
                        }
                    }
                    override fun onServiceLost() = Unit
                    override fun onServiceInfoCallbackUnregistered() = Unit
                }
                mgr.registerServiceInfoCallback(serviceInfo, resolveExecutor, cb)
            }.onFailure {
                Log.w(TAG, "registerServiceInfoCallback failed: ${it.message}")
            }
        } else {
            @Suppress("DEPRECATION")
            runCatching {
                mgr.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val addr = info.host ?: return
                        if (info.port > 0) {
                            discoveredHost = addr to info.port
                            discoveredName = info.serviceName
                        }
                    }
                })
            }
        }
    }

    private fun startOutboundLoop() {
        clientJob?.cancel()
        clientJob = scope.launch {
            while (isActive && running.get()) {
                if (sessionActive.get() || !hasInternetPermission()) {
                    delay(RECONNECT_RETRY_MS)
                    continue
                }
                val candidates = buildList {
                    discoveredHost?.let { add(it to (discoveredName ?: "Mac Helper")) }
                    runCatching { InetAddress.getByName("127.0.0.1") to DEFAULT_PORT }
                        .getOrNull()?.let { add(it to "Mac Helper (USB)") }
                }
                var connected = false
                for ((target, label) in candidates) {
                    if (sessionActive.get()) break
                    val socket = Socket()
                    try {
                        socket.tcpNoDelay = true
                        socket.connect(InetSocketAddress(target.first, target.second), CONNECT_TIMEOUT_MS)
                        if (sessionActive.compareAndSet(false, true)) {
                            connected = true
                            try {
                                runSocketSession(socket, label)
                            } finally {
                                sessionActive.set(false)
                            }
                            break
                        } else {
                            runCatching { socket.close() }
                        }
                    } catch (t: Throwable) {
                        runCatching { socket.close() }
                        Log.d(TAG, "Probe ${target.first.hostAddress}:${target.second} failed: ${t.message}")
                    }
                }
                delay(if (connected) 1_000L else RECONNECT_RETRY_MS)
            }
        }
    }

    // ── Shared Connected Session Loop ──────────────────────────────────

    private fun runSocketSession(socket: Socket, label: String) {
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = READ_TIMEOUT_MS
            activeSocket = socket
            sendQueue.clear()
            _isConnected.value = true
            _connectedHostName.value = label
            Log.i(TAG, "Connected to LinkpadHelper ($label @ ${socket.inetAddress?.hostAddress}:${socket.port})")

            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))

            val writerAlive = AtomicBoolean(true)
            val writerThread = Thread({
                try {
                    var lastPingMs = System.currentTimeMillis()
                    while (writerAlive.get() && running.get() && !socket.isClosed) {
                        val nowMs = System.currentTimeMillis()
                        val remainingForPing = (HEARTBEAT_INTERVAL_MS - (nowMs - lastPingMs)).coerceAtLeast(100L)
                        val msg = sendQueue.poll(remainingForPing, TimeUnit.MILLISECONDS)
                        if (msg != null) {
                            writer.write(msg)
                            writer.write('\n'.code)
                            while (true) {
                                val extra = sendQueue.poll() ?: break
                                writer.write(extra)
                                writer.write('\n'.code)
                            }
                        }
                        val afterMs = System.currentTimeMillis()
                        if (msg == null || (afterMs - lastPingMs) >= HEARTBEAT_INTERVAL_MS) {
                            // Always send periodic ping even during continuous scrolling so
                            // the peer replies with pong and reader.readLine() never times out.
                            writer.write("""{"t":"p"}""")
                            writer.write('\n'.code)
                            lastPingMs = afterMs
                        }
                        writer.flush()
                    }
                } catch (_: Throwable) {
                    runCatching { socket.close() }
                }
            }, "MacCompanionWriter").apply {
                isDaemon = true
                priority = Thread.MAX_PRIORITY
                start()
            }

            try {
                while (running.get() && !socket.isClosed) {
                    val line = reader.readLine() ?: break
                    handleIncomingLine(line)
                }
            } finally {
                writerAlive.set(false)
                writerThread.interrupt()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Session ended ($label): ${t.message}")
        } finally {
            closeActiveSocket()
            _isConnected.value = false
            _connectedHostName.value = null
            _isMacTextInputFocused.value = false
        }
    }

    private fun handleIncomingLine(line: String) {
        if (line.contains("\"t\":\"f\"")) {
            _isMacTextInputFocused.value = line.contains("\"e\":true")
        }
    }

    private fun closeActiveSocket() {
        runCatching { activeSocket?.close() }
        activeSocket = null
    }

    companion object {
        const val MAC_SERVICE_TYPE = "_linkpad._tcp"
        const val PHONE_SERVICE_TYPE = "_linkpadphone._tcp"
        const val DEFAULT_PORT = 19847
        private const val CONNECT_TIMEOUT_MS = 1_000
        private const val HEARTBEAT_INTERVAL_MS = 3_500L
        private const val READ_TIMEOUT_MS = 15_000
        private const val RECONNECT_RETRY_MS = 2_500L
    }
}
