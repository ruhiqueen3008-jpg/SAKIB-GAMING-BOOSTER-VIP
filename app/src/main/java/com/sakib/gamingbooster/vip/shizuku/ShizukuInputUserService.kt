package com.sakib.gamingbooster.vip.shizuku

import android.hardware.input.InputManager
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import androidx.annotation.Keep
import com.sakib.gamingbooster.vip.engine.AntiSpamPanicGuard
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.BufferedReader
import java.io.DataInputStream
import java.io.File
import java.io.InputStreamReader
import java.lang.reflect.Method
import java.util.LinkedHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Persistent Shizuku UserService running under UID 2000 (shell).
 *
 * v4.2.0 Zero-Freeze Sniper Aim Engine:
 *  - Physical fingers (pointer IDs 0..9) read from evdev in-process via JNI
 *  - Synthetic keymap/macro taps (pointer IDs 10..19) from SocketPair/Binder
 *  - Both merge inside ONE unified PointersState and emit ONE single MotionEvent
 *    stream (deviceId = 0, Display 0) via InputManagerGlobal.injectInputEvent()!
 *  - ZERO /dev/uinput touchscreen (eliminates Vivo/OEM screen lockup risk)
 *  - ZERO deviceId conflict (eliminates Android 14-16 InputDispatcher ACTION_CANCEL
 *    so real-finger sniper aiming & movement NEVER freeze on Volume Up press!)
 *  - Instant 3-failure auto-ungrab failsafe + Screen-Off + 2.5s Vol+Vol- chord + linkToDeath.
 */
@Keep
class ShizukuInputUserService : IShizukuInputBridge.Stub() {

    companion object {
        const val VOLUME_MODE_NONE = 0
        const val VOLUME_MODE_NATIVE_EVIOCGRAB = 1
        const val VOLUME_MODE_PASSIVE_GETEVENT = 2
        private const val MAX_CONSECUTIVE_INJECT_FAILURES = 3
    }

    private var inputManagerGlobal: Any? = null
    private var injectMethod: Method? = null
    private var setDisplayIdMethod: Method? = null
    private var probeMask: Int = 0

    // Live Display 0 geometry synced from OverlayService DisplayListener
    @Volatile private var displayWidthPx: Int = 1612
    @Volatile private var displayHeightPx: Int = 720
    @Volatile private var displayRotation: Int = 1 // Surface.ROTATION_90

    // Unified 20-pointer state: 0..9 physical fingers, 10..19 synthetic taps/macros
    private data class ActivePointer(val pointerId: Int, var x: Float, var y: Float)
    private val pointerLock = Any()
    private val activePointers = LinkedHashMap<Int, ActivePointer>()
    private var latchedDownTimeMs: Long = 0L
    private val consecutiveInjectFailures = AtomicInteger(0)
    @Volatile private var physicalTouchTravelPx: Float = 0f
    @Volatile private var cumulativeGyroDeg: Float = 0f

    private data class DirectGuardZone(
        val id: String,
        val cx: Float,
        val cy: Float,
        val radiusPx: Float,
        val maxFires: Int,
        val lockoutMs: Int,
        val turnUnlock: Boolean
    )

    @Volatile private var directGuardZones: List<DirectGuardZone> = emptyList()
    private val directPanicGuard = AntiSpamPanicGuard()
    private val suppressedPhysicalSlots = BooleanArray(10)

    // Volume monitoring state (Native EVIOCGRAB primary, getevent -lq fallback)
    private val monitoringVolume = AtomicBoolean(false)
    @Volatile private var activeVolumeMode = VOLUME_MODE_NONE
    @Volatile private var getEventProcess: java.lang.Process? = null
    @Volatile private var volumeMonitorThread: Thread? = null

    // SocketPair binary data plane
    private val socketRunning = AtomicBoolean(false)
    @Volatile private var socketPfd: ParcelFileDescriptor? = null
    @Volatile private var socketThread: Thread? = null

    // Foreground app monitor
    private val fgRunning = AtomicBoolean(false)
    @Volatile private var fgThread: Thread? = null
    @Volatile private var lastForegroundPkg: String = ""

    // Client death recipient for crash-safe EVIOCGRAB & pointer recovery
    @Volatile private var clientToken: IBinder? = null
    private val deathRecipient = IBinder.DeathRecipient {
        stopVolumeKeyMonitor()
        stopTouchCompositor()
        stopForegroundMonitor()
        closeDataSocket()
        cancelAllPointersInternal(includePhysical = true)
    }

    // Native physical touchscreen frame callback (runs in-process on native epoll thread)
    private val physicalTouchCallback = object : NativeEvdevBridge.NativeTouchCallback {
        override fun onPhysicalTouchFrame(
            count: Int,
            slotIds: IntArray,
            normXs: FloatArray,
            normYs: FloatArray,
            portraitPanel: Boolean
        ) {
            val now = SystemClock.uptimeMillis()
            val dw = displayWidthPx.coerceAtLeast(1).toFloat()
            val dh = displayHeightPx.coerceAtLeast(1).toFloat()
            val rot = displayRotation

            // Build current physical finger snapshot (IDs 0..9) mapped to Display 0 pixels
            val newIds = IntArray(count)
            val newXs = FloatArray(count)
            val newYs = FloatArray(count)
            var validCount = 0
            for (i in 0 until count) {
                val id = slotIds[i]
                if (id !in 0..9) continue
                val nx = normXs[i].coerceIn(0f, 1f)
                val ny = normYs[i].coerceIn(0f, 1f)
                val sx: Float
                val sy: Float
                if (portraitPanel) {
                    when (rot) {
                        1 -> { // Surface.ROTATION_90 (Landscape, earpiece on left)
                            sx = ny * dw
                            sy = (1f - nx) * dh
                        }
                        2 -> { // Surface.ROTATION_180
                            sx = (1f - nx) * dw
                            sy = (1f - ny) * dh
                        }
                        3 -> { // Surface.ROTATION_270 (Reverse Landscape, earpiece on right)
                            sx = (1f - ny) * dw
                            sy = nx * dh
                        }
                        else -> { // Surface.ROTATION_0 (Portrait)
                            sx = nx * dw
                            sy = ny * dh
                        }
                    }
                } else {
                    sx = nx * dw
                    sy = ny * dh
                }
                newIds[validCount] = id
                newXs[validCount] = sx.coerceIn(0f, dw - 1f)
                newYs[validCount] = sy.coerceIn(0f, dh - 1f)
                validCount++
            }

            val eventsToDispatch = ArrayList<MotionEvent>(4)
            synchronized(pointerLock) {
                // Clear suppression flag for any physical slot that was lifted
                for (slotIdx in 0..9) {
                    if (suppressedPhysicalSlots[slotIdx]) {
                        var stillDown = false
                        for (i in 0 until validCount) {
                            if (newIds[i] == slotIdx) {
                                stillDown = true
                                break
                            }
                        }
                        if (!stillDown) {
                            suppressedPhysicalSlots[slotIdx] = false
                        }
                    }
                }

                // 1. Detect newly DOWN physical pointers (with Direct Button Anti-Spam Guard)
                val zones = directGuardZones
                var anyMoved = false
                for (i in 0 until validCount) {
                    val id = newIds[i]
                    val sx = newXs[i]
                    val sy = newYs[i]
                    if (suppressedPhysicalSlots[id]) continue
                    val existing = activePointers[id]
                    if (existing == null) {
                        var blocked = false
                        if (zones.isNotEmpty()) {
                            for (z in zones) {
                                val dx = sx - z.cx
                                val dy = sy - z.cy
                                if (dx * dx + dy * dy <= z.radiusPx * z.radiusPx) {
                                    val allowed = directPanicGuard.allowTriggerDown(
                                        triggerId = z.id,
                                        maxFires = z.maxFires,
                                        lockoutMs = z.lockoutMs,
                                        turnUnlockEnabled = z.turnUnlock,
                                        isBusy = false,
                                        nowMs = now,
                                        currentGyroDeg = cumulativeGyroDeg,
                                        currentSwipePx = physicalTouchTravelPx
                                    )
                                    if (!allowed) {
                                        blocked = true
                                        suppressedPhysicalSlots[id] = true
                                    }
                                    break
                                }
                            }
                        }
                        if (blocked) continue

                        if (activePointers.isEmpty()) {
                            latchedDownTimeMs = now
                        }
                        activePointers[id] = ActivePointer(id, sx, sy)
                        val list = activePointers.values.toList()
                        val idx = list.indexOfFirst { it.pointerId == id }.coerceAtLeast(0)
                        val action = if (list.size == 1) {
                            MotionEvent.ACTION_DOWN
                        } else {
                            MotionEvent.ACTION_POINTER_DOWN or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
                        }
                        eventsToDispatch.add(obtainComposedMotionEvent(latchedDownTimeMs, now, action, list))
                    } else {
                        if (existing.x != sx || existing.y != sy) {
                            val dx = sx - existing.x
                            val dy = sy - existing.y
                            val dist = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                            if (dist > 2f) {
                                // Only count aim-swipe travel from fingers outside guard buttons
                                var insideGuard = false
                                for (z in zones) {
                                    val gdx = sx - z.cx
                                    val gdy = sy - z.cy
                                    if (gdx * gdx + gdy * gdy <= z.radiusPx * z.radiusPx) {
                                        insideGuard = true
                                        break
                                    }
                                }
                                if (!insideGuard) {
                                    physicalTouchTravelPx += dist
                                }
                            }
                            existing.x = sx
                            existing.y = sy
                            anyMoved = true
                        }
                    }
                }

                // 2. Emit ONE batched ACTION_MOVE for all active pointers (physical + synthetic)
                if (anyMoved && activePointers.isNotEmpty()) {
                    val list = activePointers.values.toList()
                    eventsToDispatch.add(
                        obtainComposedMotionEvent(latchedDownTimeMs, now, MotionEvent.ACTION_MOVE, list)
                    )
                }

                // 3. Detect newly UP physical pointers (IDs 0..9 present in activePointers but absent now)
                val removedIds = ArrayList<Int>(2)
                for (existingId in activePointers.keys) {
                    if (existingId in 0..9) {
                        var stillPresent = false
                        for (i in 0 until validCount) {
                            if (newIds[i] == existingId) {
                                stillPresent = true
                                break
                            }
                        }
                        if (!stillPresent) {
                            removedIds.add(existingId)
                        }
                    }
                }
                for (remId in removedIds) {
                    val list = activePointers.values.toList()
                    val idx = list.indexOfFirst { it.pointerId == remId }
                    if (idx >= 0) {
                        val action = if (list.size == 1) {
                            MotionEvent.ACTION_UP
                        } else {
                            MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
                        }
                        eventsToDispatch.add(obtainComposedMotionEvent(latchedDownTimeMs, now, action, list))
                    }
                    activePointers.remove(remId)
                    if (activePointers.isEmpty()) latchedDownTimeMs = 0L
                }
            }

            for (ev in eventsToDispatch) {
                dispatchEvent(ev)
            }
        }
    }

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                HiddenApiBypass.addHiddenApiExemptions(
                    "Landroid/hardware/input/",
                    "Landroid/view/InputEvent;",
                    "Landroid/app/",
                    "Landroid/os/ServiceManager;"
                )
            }
        }
        initInputManagerBridge()
        probeMask = NativeEvdevBridge.probeCapabilitiesSafe()
    }

    private fun initInputManagerBridge() {
        val candidates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            listOf("android.hardware.input.InputManagerGlobal", InputManager::class.java.name)
        } else {
            listOf(InputManager::class.java.name)
        }
        for (className in candidates) {
            runCatching {
                val clazz = Class.forName(className)
                val instance = clazz.getMethod("getInstance").invoke(null)
                val inject = clazz.getMethod(
                    "injectInputEvent",
                    InputEvent::class.java,
                    Int::class.javaPrimitiveType
                )
                val setDisplay = InputEvent::class.java.getMethod(
                    "setDisplayId",
                    Int::class.javaPrimitiveType
                )
                if (instance != null) {
                    inputManagerGlobal = instance
                    injectMethod = inject
                    setDisplayIdMethod = setDisplay
                    return
                }
            }
        }
    }

    override fun destroy() {
        stopVolumeKeyMonitor()
        stopTouchCompositor()
        stopForegroundMonitor()
        closeDataSocket()
        cancelAllPointersInternal(includePhysical = true)
        unlinkClientToken()
        System.exit(0)
    }

    override fun getUid(): Int = Process.myUid()

    override fun canInjectEvents(): Boolean = inputManagerGlobal != null && injectMethod != null

    override fun canAccessUinput(): Boolean {
        if ((probeMask and NativeEvdevBridge.PROBE_UINPUT_WRITABLE) != 0) return true
        return runCatching {
            val f = File("/dev/uinput")
            f.exists() && f.canWrite()
        }.getOrDefault(false)
    }

    override fun canReadEvdevVolume(): Boolean {
        if ((probeMask and NativeEvdevBridge.PROBE_VOLUME_READABLE) != 0) return true
        return runCatching {
            val dir = File("/dev/input")
            dir.listFiles()?.any { it.name.startsWith("event") && it.canRead() } ?: false
        }.getOrDefault(false)
    }

    override fun canGrabEvdevVolume(): Boolean =
        (probeMask and NativeEvdevBridge.PROBE_VOLUME_GRABBABLE) != 0

    override fun canGrabEvdevTouch(): Boolean =
        (probeMask and NativeEvdevBridge.PROBE_TOUCH_GRABBABLE) != 0

    override fun startTouchCompositor(): Boolean {
        // Pre-grab safety gate: ONLY grab touchscreen if InputManagerGlobal injection is verified ready!
        if (!canInjectEvents() || !canGrabEvdevTouch()) return false
        consecutiveInjectFailures.set(0)
        return NativeEvdevBridge.startTouchReaderSafe(physicalTouchCallback)
    }

    override fun stopTouchCompositor() {
        NativeEvdevBridge.stopTouchReaderSafe()
    }

    override fun isTouchCompositorActive(): Boolean =
        NativeEvdevBridge.isTouchReaderActiveSafe()

    override fun setDisplayGeometry(width: Int, height: Int, rotation: Int) {
        if (width > 0 && height > 0) {
            displayWidthPx = width
            displayHeightPx = height
            displayRotation = rotation
        }
    }

    override fun getPhysicalTouchTravelPx(): Float = physicalTouchTravelPx

    override fun setDirectGuardZones(packedZones: FloatArray?) {
        if (packedZones == null || packedZones.size < 7) {
            directGuardZones = emptyList()
            directPanicGuard.resetAll()
            return
        }
        val list = ArrayList<DirectGuardZone>(packedZones.size / 7)
        var i = 0
        while (i + 6 < packedZones.size) {
            list.add(
                DirectGuardZone(
                    id = "dz_${packedZones[i + 6].toInt()}",
                    cx = packedZones[i],
                    cy = packedZones[i + 1],
                    radiusPx = packedZones[i + 2].coerceAtLeast(16f),
                    maxFires = packedZones[i + 3].toInt().coerceIn(1, 5),
                    lockoutMs = packedZones[i + 4].toInt().coerceIn(100, 800),
                    turnUnlock = packedZones[i + 5] >= 0.5f
                )
            )
            i += 7
        }
        directGuardZones = list
    }

    override fun setGyroRotationDegrees(cumulativeDeg: Float) {
        if (cumulativeDeg.isFinite()) {
            cumulativeGyroDeg = cumulativeDeg
        }
    }

    private fun dispatchEvent(event: MotionEvent): Boolean {
        val method = injectMethod ?: run {
            event.recycle()
            return false
        }
        val instance = inputManagerGlobal ?: run {
            event.recycle()
            return false
        }
        val ok = runCatching {
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            setDisplayIdMethod?.invoke(event, Display.DEFAULT_DISPLAY)
            method.invoke(instance, event, 0) as? Boolean ?: false
        }.getOrDefault(false)
        event.recycle()

        if (ok) {
            consecutiveInjectFailures.set(0)
        } else if (NativeEvdevBridge.isTouchReaderActiveSafe()) {
            val fails = consecutiveInjectFailures.incrementAndGet()
            if (fails >= MAX_CONSECUTIVE_INJECT_FAILURES) {
                // Instant failsafe: release physical touchscreen EVIOCGRAB so screen can NEVER lock up!
                consecutiveInjectFailures.set(0)
                NativeEvdevBridge.stopTouchReaderSafe()
            }
        }
        return ok
    }

    private fun obtainComposedMotionEvent(
        downTimeMs: Long,
        eventTimeMs: Long,
        action: Int,
        pointers: List<ActivePointer>
    ): MotionEvent {
        val count = pointers.size
        val props = Array(count) { i ->
            MotionEvent.PointerProperties().apply {
                id = pointers[i].pointerId
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        val coords = Array(count) { i ->
            MotionEvent.PointerCoords().apply {
                x = pointers[i].x
                y = pointers[i].y
                pressure = 1.0f
                size = 0.05f
            }
        }
        return MotionEvent.obtain(
            downTimeMs,
            eventTimeMs,
            action,
            count,
            props,
            coords,
            0,
            0,
            1.0f,
            1.0f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0
        )
    }

    override fun injectTouchEvent(
        pointerId: Int,
        action: Int,
        x: Float,
        y: Float,
        downTimeMs: Long,
        eventTimeMs: Long
    ): Boolean {
        if (!x.isFinite() || !y.isFinite() || x < 0f || y < 0f) return false
        val safeId = pointerId.coerceIn(10, 19)
        val masked = action and MotionEvent.ACTION_MASK
        val now = if (eventTimeMs > 0L) eventTimeMs else SystemClock.uptimeMillis()

        val composedEvent: MotionEvent = synchronized(pointerLock) {
            when (masked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    val wasEmpty = activePointers.isEmpty()
                    if (wasEmpty) {
                        latchedDownTimeMs = if (downTimeMs > 0L) downTimeMs else now
                    }
                    activePointers[safeId] = ActivePointer(safeId, x, y)
                    val list = activePointers.values.toList()
                    val idx = list.indexOfFirst { it.pointerId == safeId }.coerceAtLeast(0)
                    val resolvedAction = if (list.size == 1) {
                        MotionEvent.ACTION_DOWN
                    } else {
                        MotionEvent.ACTION_POINTER_DOWN or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
                    }
                    obtainComposedMotionEvent(latchedDownTimeMs, now, resolvedAction, list)
                }

                MotionEvent.ACTION_MOVE -> {
                    val existing = activePointers[safeId]
                    if (existing != null) {
                        existing.x = x
                        existing.y = y
                    } else {
                        if (activePointers.isEmpty()) {
                            latchedDownTimeMs = if (downTimeMs > 0L) downTimeMs else now
                        }
                        activePointers[safeId] = ActivePointer(safeId, x, y)
                    }
                    val list = activePointers.values.toList()
                    obtainComposedMotionEvent(latchedDownTimeMs, now, MotionEvent.ACTION_MOVE, list)
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                    if (!activePointers.containsKey(safeId)) return false
                    activePointers[safeId]?.let {
                        it.x = x
                        it.y = y
                    }
                    val list = activePointers.values.toList()
                    val idx = list.indexOfFirst { it.pointerId == safeId }.coerceAtLeast(0)
                    val resolvedAction = if (list.size == 1) {
                        MotionEvent.ACTION_UP
                    } else {
                        MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
                    }
                    val ev = obtainComposedMotionEvent(latchedDownTimeMs, now, resolvedAction, list)
                    activePointers.remove(safeId)
                    if (activePointers.isEmpty()) latchedDownTimeMs = 0L
                    ev
                }

                MotionEvent.ACTION_CANCEL -> {
                    // Only lift synthetic pointers cleanly when physical fingers are present
                    if (activePointers.keys.any { it in 0..9 }) {
                        if (!activePointers.containsKey(safeId)) return false
                        val list = activePointers.values.toList()
                        val idx = list.indexOfFirst { it.pointerId == safeId }.coerceAtLeast(0)
                        val resolvedAction = MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
                        val ev = obtainComposedMotionEvent(latchedDownTimeMs, now, resolvedAction, list)
                        activePointers.remove(safeId)
                        ev
                    } else {
                        val list = activePointers.values.toList().ifEmpty {
                            listOf(ActivePointer(safeId, x, y))
                        }
                        val dt = if (latchedDownTimeMs > 0L) latchedDownTimeMs else now
                        activePointers.clear()
                        latchedDownTimeMs = 0L
                        obtainComposedMotionEvent(dt, now, MotionEvent.ACTION_CANCEL, list)
                    }
                }

                else -> return false
            }
        }

        return dispatchEvent(composedEvent)
    }

    override fun injectTap(x: Float, y: Float, durationMs: Int): Boolean {
        if (!x.isFinite() || !y.isFinite() || x < 0f || y < 0f) return false
        val safeDur = durationMs.coerceIn(8, 2000)

        if (canInjectEvents()) {
            val downTime = SystemClock.uptimeMillis()
            if (injectTouchEvent(10, MotionEvent.ACTION_DOWN, x, y, downTime, downTime)) {
                val targetNs = NativeEvdevBridge.monotonicNowNsSafe() + safeDur.toLong() * 1_000_000L
                if (!NativeEvdevBridge.sleepUntilMonotonicNsSafe(targetNs)) {
                    runCatching { Thread.sleep(safeDur.toLong()) }
                }
                val upTime = SystemClock.uptimeMillis()
                return injectTouchEvent(10, MotionEvent.ACTION_UP, x, y, downTime, upTime)
            }
        }

        return runCatching {
            val ix = x.toInt().toString()
            val iy = y.toInt().toString()
            val cmd = if (safeDur <= 30) {
                arrayOf("input", "tap", ix, iy)
            } else {
                arrayOf("input", "swipe", ix, iy, ix, iy, safeDur.toString())
            }
            val proc = ProcessBuilder(*cmd).redirectErrorStream(true).start()
            val finished = proc.waitFor(2500, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                false
            } else proc.exitValue() == 0
        }.getOrDefault(false)
    }

    override fun cancelAllPointers() {
        // Keep physical fingers alive when compositor is active!
        cancelAllPointersInternal(includePhysical = !NativeEvdevBridge.isTouchReaderActiveSafe())
    }

    private fun cancelAllPointersInternal(includePhysical: Boolean) {
        val now = SystemClock.uptimeMillis()
        val eventsToDispatch = ArrayList<MotionEvent>(4)
        synchronized(pointerLock) {
            if (activePointers.isEmpty()) return
            if (includePhysical) {
                val list = activePointers.values.toList()
                val dt = if (latchedDownTimeMs > 0L) latchedDownTimeMs else now
                activePointers.clear()
                latchedDownTimeMs = 0L
                eventsToDispatch.add(obtainComposedMotionEvent(dt, now, MotionEvent.ACTION_CANCEL, list))
            } else {
                val synthIds = activePointers.keys.filter { it >= 10 }
                for (sid in synthIds) {
                    val list = activePointers.values.toList()
                    val idx = list.indexOfFirst { it.pointerId == sid }
                    if (idx >= 0) {
                        val action = if (list.size == 1) {
                            MotionEvent.ACTION_UP
                        } else {
                            MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
                        }
                        eventsToDispatch.add(obtainComposedMotionEvent(latchedDownTimeMs, now, action, list))
                    }
                    activePointers.remove(sid)
                    if (activePointers.isEmpty()) latchedDownTimeMs = 0L
                }
            }
        }
        for (ev in eventsToDispatch) {
            dispatchEvent(ev)
        }
    }

    override fun startVolumeKeyMonitor(
        callback: IVolumeKeyCallback?,
        preferExclusiveGrab: Boolean,
        suppressVolUp: Boolean,
        suppressVolDown: Boolean
    ): Int {
        stopVolumeKeyMonitor()
        if (callback == null) return VOLUME_MODE_NONE

        if (preferExclusiveGrab && canGrabEvdevVolume()) {
            val started = NativeEvdevBridge.startVolumeGrabSafe(
                object : NativeEvdevBridge.NativeVolumeCallback {
                    override fun onNativeVolumeKey(keyCode: Int, isDown: Boolean) {
                        runCatching { callback.onVolumeKeyEvent(keyCode, isDown) }
                    }

                    override fun onNativeEmergencyUngrab() {
                        activeVolumeMode = VOLUME_MODE_NONE
                        monitoringVolume.set(false)
                        runCatching { callback.onEmergencyUngrab() }
                    }
                },
                suppressVolUp,
                suppressVolDown
            )
            if (started) {
                monitoringVolume.set(true)
                activeVolumeMode = VOLUME_MODE_NATIVE_EVIOCGRAB
                return VOLUME_MODE_NATIVE_EVIOCGRAB
            }
        }

        if (!canReadEvdevVolume()) return VOLUME_MODE_NONE
        monitoringVolume.set(true)
        activeVolumeMode = VOLUME_MODE_PASSIVE_GETEVENT
        volumeMonitorThread = Thread {
            while (monitoringVolume.get()) {
                runCatching {
                    val proc = ProcessBuilder("getevent", "-lq").redirectErrorStream(true).start()
                    getEventProcess = proc
                    val reader = BufferedReader(InputStreamReader(proc.inputStream))
                    while (monitoringVolume.get()) {
                        val line = reader.readLine() ?: break
                        val parsed = VolumeKeyEventParser.parseLine(line) ?: continue
                        runCatching { callback.onVolumeKeyEvent(parsed.keyCode, parsed.isDown) }
                    }
                    proc.destroyForcibly()
                }
                if (monitoringVolume.get()) {
                    runCatching { Thread.sleep(400) }
                }
            }
        }.apply {
            name = "SakibEvdevVolumeFallback"
            isDaemon = true
            start()
        }
        return VOLUME_MODE_PASSIVE_GETEVENT
    }

    override fun updateVolumeSuppression(suppressVolUp: Boolean, suppressVolDown: Boolean) {
        if (activeVolumeMode == VOLUME_MODE_NATIVE_EVIOCGRAB) {
            NativeEvdevBridge.updateVolumeSuppressionSafe(suppressVolUp, suppressVolDown)
        }
    }

    override fun stopVolumeKeyMonitor() {
        monitoringVolume.set(false)
        if (activeVolumeMode == VOLUME_MODE_NATIVE_EVIOCGRAB) {
            NativeEvdevBridge.stopVolumeGrabSafe()
        }
        activeVolumeMode = VOLUME_MODE_NONE
        runCatching { getEventProcess?.destroyForcibly() }
        getEventProcess = null
        runCatching { volumeMonitorThread?.interrupt() }
        volumeMonitorThread = null
    }

    override fun attachDataSocket(fd: ParcelFileDescriptor?): Boolean {
        closeDataSocket()
        if (fd == null) return false
        socketPfd = fd
        socketRunning.set(true)
        socketThread = Thread {
            runCatching {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                val dis = DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(fd))
                val buf = ByteArray(SocketProtocol.FRAME_SIZE)
                while (socketRunning.get()) {
                    dis.readFully(buf)
                    val frame = SocketProtocol.decode(buf) ?: continue
                    when (frame.op) {
                        SocketProtocol.OP_TOUCH_EVENT -> injectTouchEvent(
                            frame.pointerId,
                            frame.actionOrDuration,
                            frame.x,
                            frame.y,
                            frame.downTimeMs,
                            SystemClock.uptimeMillis()
                        )
                        SocketProtocol.OP_TAP -> injectTap(frame.x, frame.y, frame.actionOrDuration)
                        SocketProtocol.OP_CANCEL_ALL -> cancelAllPointers()
                    }
                }
            }
            socketRunning.set(false)
        }.apply {
            name = "SakibSocketDataPlane"
            isDaemon = true
            start()
        }
        return true
    }

    private fun closeDataSocket() {
        socketRunning.set(false)
        runCatching { socketPfd?.close() }
        socketPfd = null
        runCatching { socketThread?.interrupt() }
        socketThread = null
    }

    override fun registerClientToken(token: IBinder?) {
        unlinkClientToken()
        if (token == null) return
        clientToken = token
        runCatching { token.linkToDeath(deathRecipient, 0) }
    }

    private fun unlinkClientToken() {
        val t = clientToken ?: return
        clientToken = null
        runCatching { t.unlinkToDeath(deathRecipient, 0) }
    }

    override fun startForegroundMonitor(callback: IForegroundAppCallback?) {
        stopForegroundMonitor()
        if (callback == null) return
        fgRunning.set(true)
        fgThread = Thread {
            while (fgRunning.get()) {
                val pkg = queryTopPackageName()
                if (pkg.isNotEmpty() && pkg != lastForegroundPkg) {
                    lastForegroundPkg = pkg
                    runCatching { callback.onForegroundPackageChanged(pkg) }
                }
                runCatching { Thread.sleep(750) }
            }
        }.apply {
            name = "SakibForegroundMonitor"
            isDaemon = true
            start()
        }
    }

    override fun stopForegroundMonitor() {
        fgRunning.set(false)
        runCatching { fgThread?.interrupt() }
        fgThread = null
        lastForegroundPkg = ""
    }

    private fun queryTopPackageName(): String {
        val reflected = runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val binder = smClass.getMethod("getService", String::class.java)
                .invoke(null, "activity_task") as? IBinder ?: return@runCatching ""
            val stubClass = Class.forName("android.app.IActivityTaskManager\$Stub")
            val atm = stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
                ?: return@runCatching ""
            val taskInfo = atm.javaClass.getMethod("getFocusedRootTaskInfo").invoke(atm)
                ?: return@runCatching ""
            val topActivityField = taskInfo.javaClass.getField("topActivity")
            val componentName = topActivityField.get(taskInfo) as? android.content.ComponentName
            componentName?.packageName ?: ""
        }.getOrDefault("")
        if (reflected.isNotEmpty()) return reflected

        return runCatching {
            val proc = ProcessBuilder("dumpsys", "activity", "activities").start()
            val reader = BufferedReader(InputStreamReader(proc.inputStream))
            var found = ""
            while (true) {
                val line = reader.readLine() ?: break
                if (line.contains("topResumedActivity=") || line.contains("mResumedActivity")) {
                    val match = Regex("([a-zA-Z0-9_]+(?:\\.[a-zA-Z0-9_]+)+)/").find(line)
                    if (match != null) {
                        found = match.groupValues[1]
                        break
                    }
                }
            }
            proc.destroyForcibly()
            found
        }.getOrDefault("")
    }
}
