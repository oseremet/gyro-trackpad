package com.btremote.app.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.os.Process
import android.util.Log
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val TAG = "HidReportSender"

@Singleton
class HidReportSender @Inject constructor() {

    @Volatile
    private var hidDevice: BluetoothHidDevice? = null

    @Volatile
    private var connectedDevice: BluetoothDevice? = null

    // Atomic button bitmask (bits 0..4 = Left, Right, Middle, Back, Forward)
    private val mouseButtonsAtomic = AtomicInteger(0)

    // Queued button state transitions so rapid down/up clicks are never coalesced away
    // and all mouse sendReport() calls stay serialized on the dedicated sender thread.
    private val pendingButtonMasks = ConcurrentLinkedQueue<Int>()

    // Monotonic timestamps (System.nanoTime()) for Air Mouse click stabilization
    private val lastButtonPressNanos = AtomicLong(0L)
    private val lastButtonReleaseNanos = AtomicLong(0L)

    // Active HID scroll resolution multiplier negotiated via Feature Report ID 2 (1 = standard, 12 = hi-res)
    private val scrollResolutionMultiplier = AtomicInteger(1)

    @Volatile
    private var lastReportSentNanos: Long = 0L

    // Track consecutive send failures for reconnect triggering
    private val consecutiveFailures = AtomicInteger(0)
    private val maxConsecutiveFailures = 5

    private val accumX = AtomicInteger(0)
    private val accumY = AtomicInteger(0)
    private val accumScroll = AtomicInteger(0)
    private val accumHScroll = AtomicInteger(0)
    private val mouseDirty = AtomicBoolean(false)

    // Dedicated high-priority fixed-rate HID sender thread (eliminates Dispatchers.IO + delay() jitter)
    private val loopRunning = AtomicBoolean(false)
    @Volatile
    private var loopThread: Thread? = null
    private val initScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // 7.5 ms = 133.3 Hz (exact multiple of Bluetooth Classic 1.25 ms slot pairs -> avoids phase beating)
    private val reportPeriodNs = 7_500_000L
    // 200 ms keep-alive prevents host/chipset from dropping Bluetooth Classic ACL into sniff mode
    private val keepAliveNs = 200_000_000L

    // Reused exclusively on the dedicated HidReportLoop thread to avoid per-packet GC churn
    private val mousePayload = ByteArray(5)

    private val kbMutex = Mutex()
    private val kbSlots = IntArray(6)
    @Volatile private var kbModifiers: Int = 0

    // Callback for connection state changes triggered by consecutive failures
    var onConsecutiveFailures: (() -> Unit)? = null

    fun getLastButtonPressNanos(): Long = lastButtonPressNanos.get()
    fun getLastButtonReleaseNanos(): Long = lastButtonReleaseNanos.get()
    fun isAnyMouseButtonDown(): Boolean = mouseButtonsAtomic.get() != 0
    fun getScrollResolutionMultiplier(): Int = scrollResolutionMultiplier.get()
    fun setScrollResolutionMultiplier(multiplier: Int) {
        scrollResolutionMultiplier.set(multiplier.coerceIn(1, HidDescriptors.SCROLL_RESOLUTION_MULTIPLIER_MAX))
    }

    fun attach(hidDevice: BluetoothHidDevice?, device: BluetoothDevice?) {
        this.hidDevice = hidDevice
        this.connectedDevice = device
        if (hidDevice != null && device != null) {
            startReportLoop()
            initScope.launch {
                delay(150)
                if (isReady()) {
                    pendingButtonMasks.offer(mouseButtonsAtomic.get())
                    LockSupport.unpark(loopThread)
                }
                delay(50)
                sendBlankKeyboardReport()
                delay(50)
                sendConsumerBlank()
            }
        } else {
            stopReportLoop()
            runBlocking {
                kbMutex.withLock {
                    kbSlots.fill(0)
                    kbModifiers = 0
                }
            }
            mouseButtonsAtomic.set(0)
            pendingButtonMasks.clear()
            scrollResolutionMultiplier.set(1)
            accumX.set(0); accumY.set(0); accumScroll.set(0); accumHScroll.set(0)
            mouseDirty.set(false)
            consecutiveFailures.set(0)
        }
    }

    fun isReady(): Boolean = hidDevice != null && connectedDevice != null

    private fun startReportLoop() {
        if (!loopRunning.compareAndSet(false, true)) return
        val thread = Thread({
            runCatching {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            }
            lastReportSentNanos = System.nanoTime()
            var nextDeadlineNs = lastReportSentNanos + reportPeriodNs

            while (loopRunning.get()) {
                // 1. Drain any pending button state transitions immediately (sub-ms click latency)
                var dispatchedButton = false
                while (true) {
                    val nextButtons = pendingButtonMasks.poll() ?: break
                    dispatchedButton = true
                    drainAndSendMouse(nextButtons)
                }

                val nowNs = System.nanoTime()
                if (!dispatchedButton) {
                    if (nowNs >= nextDeadlineNs) {
                        if (mouseDirty.compareAndSet(true, false)) {
                            drainAndSendMouse(mouseButtonsAtomic.get())
                        } else if (nowNs - lastReportSentNanos >= keepAliveNs) {
                            sendMouseReportOnLoopThread(mouseButtonsAtomic.get(), 0, 0, 0, 0)
                        }
                        // Advance fixed-rate schedule without drift; resync if stalled > 2 periods
                        nextDeadlineNs += reportPeriodNs
                        if (nowNs - nextDeadlineNs > reportPeriodNs * 2) {
                            nextDeadlineNs = nowNs + reportPeriodNs
                        }
                    }
                } else {
                    // Reset next fixed tick relative to this immediate dispatch
                    nextDeadlineNs = nowNs + reportPeriodNs
                }

                if (!loopRunning.get()) break
                if (pendingButtonMasks.isNotEmpty()) continue

                val sleepNs = nextDeadlineNs - System.nanoTime()
                if (sleepNs > 50_000L) {
                    LockSupport.parkNanos(sleepNs)
                }
            }
        }, "HidReportLoop").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY
        }
        loopThread = thread
        thread.start()
    }

    private fun stopReportLoop() {
        loopRunning.set(false)
        val t = loopThread
        loopThread = null
        if (t != null) {
            LockSupport.unpark(t)
        }
    }

    private fun drainAndSendMouse(buttons: Int) {
        val rawX = accumX.getAndSet(0)
        val rawY = accumY.getAndSet(0)
        val rawScroll = accumScroll.getAndSet(0)
        val rawHScroll = accumHScroll.getAndSet(0)

        val dx = rawX.coerceIn(-127, 127)
        val dy = rawY.coerceIn(-127, 127)
        val sc = rawScroll.coerceIn(-127, 127)
        val hs = rawHScroll.coerceIn(-127, 127)

        val excessX = rawX - dx
        val excessY = rawY - dy
        val excessSc = rawScroll - sc
        val excessHs = rawHScroll - hs

        if (excessX != 0) accumX.addAndGet(excessX)
        if (excessY != 0) accumY.addAndGet(excessY)
        if (excessSc != 0) accumScroll.addAndGet(excessSc)
        if (excessHs != 0) accumHScroll.addAndGet(excessHs)

        if (accumX.get() != 0 || accumY.get() != 0 || accumScroll.get() != 0 || accumHScroll.get() != 0) {
            mouseDirty.set(true)
        }

        sendMouseReportOnLoopThread(buttons, dx, dy, sc, hs)
    }

    fun queueMouseMove(dx: Int, dy: Int) {
        if (!isReady() || (dx == 0 && dy == 0)) return
        accumX.addAndGet(dx)
        accumY.addAndGet(dy)
        mouseDirty.set(true)
    }

    fun queueScroll(delta: Int) {
        if (!isReady() || delta == 0) return
        accumScroll.addAndGet(delta)
        mouseDirty.set(true)
    }

    fun queueHScroll(delta: Int) {
        if (!isReady() || delta == 0) return
        accumHScroll.addAndGet(delta)
        mouseDirty.set(true)
    }

    /**
     * Non-blocking synchronous mouse button state update — ideal for physical key events
     * (onKeyDown/onKeyUp) and Compose pointer gestures where press/release ordering matters.
     */
    fun setMouseButton(buttonMask: Int, down: Boolean) {
        if (!isReady()) return
        val nowNs = System.nanoTime()
        if (down) {
            lastButtonPressNanos.set(nowNs)
        } else {
            lastButtonReleaseNanos.set(nowNs)
        }
        val updated = mouseButtonsAtomic.updateAndGet { current ->
            if (down) current or buttonMask else current and buttonMask.inv()
        }
        pendingButtonMasks.offer(updated)
        LockSupport.unpark(loopThread)
    }

    @SuppressLint("MissingPermission")
    suspend fun sendMouseClick(buttonMask: Int, down: Boolean) {
        setMouseButton(buttonMask, down)
    }

    @SuppressLint("MissingPermission")
    suspend fun tapMouseClick(buttonMask: Int, holdMs: Long = 45L) {
        if (!isReady()) return
        try {
            setMouseButton(buttonMask, true)
            delay(holdMs)
        } finally {
            withContext(NonCancellable) {
                setMouseButton(buttonMask, false)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendMouseReportOnLoopThread(
        buttons: Int,
        dx: Int,
        dy: Int,
        scroll: Int,
        hScroll: Int = 0
    ): Boolean {
        val device = connectedDevice ?: return false
        val hid = hidDevice ?: return false
        mousePayload[0] = (buttons and 0x1F).toByte()
        mousePayload[1] = dx.coerceIn(-127, 127).toByte()
        mousePayload[2] = dy.coerceIn(-127, 127).toByte()
        mousePayload[3] = scroll.coerceIn(-127, 127).toByte()
        mousePayload[4] = hScroll.coerceIn(-127, 127).toByte()
        return safeSend { hid.sendReport(device, HidDescriptors.REPORT_ID_MOUSE.toInt(), mousePayload) }
    }

    suspend fun keyDown(keyCode: HidKeyCode, modifierMask: Int = 0): Int = kbMutex.withLock {
        kbModifiers = kbModifiers or modifierMask
        if (keyCode != HidKeyCode.NONE) {
            val existing = kbSlots.indexOf(keyCode.code.toInt() and 0xFF)
            if (existing < 0) {
                val free = kbSlots.indexOf(0)
                if (free >= 0) kbSlots[free] = keyCode.code.toInt() and 0xFF
                else {
                    sendKeyboardState()
                    return@withLock -1
                }
            }
        }
        sendKeyboardState()
        kbSlots.indexOf(keyCode.code.toInt() and 0xFF)
    }

    suspend fun keyUp(keyCode: HidKeyCode, modifierMask: Int = 0): Unit = kbMutex.withLock {
        kbModifiers = kbModifiers and modifierMask.inv()
        val idx = kbSlots.indexOf(keyCode.code.toInt() and 0xFF)
        if (idx >= 0) kbSlots[idx] = 0
        sendKeyboardState()
    }

    suspend fun pressAndRelease(keyCode: HidKeyCode, modifiers: Int = 0, holdMs: Long = 10L) {
        try {
            keyDown(keyCode, modifiers)
            delay(holdMs)
        } finally {
            withContext(NonCancellable) {
                keyUp(keyCode, modifiers)
            }
        }
    }

    suspend fun typeChar(c: Char, holdMs: Long = 10L, gapMs: Long = 10L) {
        val (key, modifier) = HidKeyCode.fromChar(c) ?: return
        pressAndRelease(key, modifier, holdMs)
        delay(gapMs)
    }

    suspend fun sendString(text: String) {
        for (c in text) typeChar(c)
    }

    @SuppressLint("MissingPermission")
    private fun sendKeyboardState(): Boolean {
        val device = connectedDevice ?: return false
        val hid = hidDevice ?: return false
        val payload = ByteArray(8)
        payload[0] = (kbModifiers and 0xFF).toByte()
        payload[1] = 0x00
        for (i in 0 until 6) payload[2 + i] = (kbSlots[i] and 0xFF).toByte()
        Log.d(TAG, "sendKeyboardState: mod=${payload[0].toInt() and 0xFF} slots=${payload.slice(2..7).map { it.toInt() and 0xFF }}")
        return safeSend { hid.sendReport(device, HidDescriptors.REPORT_ID_KEYBOARD.toInt(), payload) }
    }

    @SuppressLint("MissingPermission")
    private fun sendBlankKeyboardReport(): Boolean {
        val device = connectedDevice ?: return false
        val hid = hidDevice ?: return false
        return safeSend { hid.sendReport(device, HidDescriptors.REPORT_ID_KEYBOARD.toInt(), ByteArray(8)) }
    }

    @SuppressLint("MissingPermission")
    suspend fun sendConsumerKey(usage: ConsumerUsage, holdMs: Long = 50L) {
        val device = connectedDevice ?: return
        val hid = hidDevice ?: return
        val down = ByteArray(2)
        down[0] = (usage.code and 0xFF).toByte()
        down[1] = ((usage.code shr 8) and 0xFF).toByte()
        try {
            safeSend { hid.sendReport(device, HidDescriptors.REPORT_ID_CONSUMER.toInt(), down) }
            delay(holdMs)
        } finally {
            withContext(NonCancellable) {
                sendConsumerBlank()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendConsumerBlank(): Boolean {
        val device = connectedDevice ?: return false
        val hid = hidDevice ?: return false
        return safeSend { hid.sendReport(device, HidDescriptors.REPORT_ID_CONSUMER.toInt(), ByteArray(2)) }
    }

    // Count consecutive failures; after 5, trigger reconnect callback
    private inline fun safeSend(crossinline block: () -> Boolean): Boolean = try {
        val success = block()
        if (success) {
            lastReportSentNanos = System.nanoTime()
            consecutiveFailures.set(0)
        } else {
            val failures = consecutiveFailures.incrementAndGet()
            Log.w(TAG, "sendReport returned false (failure #$failures)")
            if (failures >= maxConsecutiveFailures) {
                Log.e(TAG, "Max consecutive failures reached — triggering reconnect")
                consecutiveFailures.set(0)
                onConsecutiveFailures?.invoke()
            }
        }
        success
    } catch (t: Throwable) {
        Log.w(TAG, "sendReport: ${t.message}")
        val failures = consecutiveFailures.incrementAndGet()
        if (failures >= maxConsecutiveFailures) {
            Log.e(TAG, "Max consecutive failures reached — triggering reconnect")
            consecutiveFailures.set(0)
            onConsecutiveFailures?.invoke()
        }
        false
    }

    fun resetState() {
        mouseButtonsAtomic.set(0)
        pendingButtonMasks.clear()
        accumX.set(0); accumY.set(0); accumScroll.set(0); accumHScroll.set(0)
        mouseDirty.set(false)
        runBlocking {
            kbMutex.withLock {
                kbSlots.fill(0)
                kbModifiers = 0
            }
        }
    }
}
