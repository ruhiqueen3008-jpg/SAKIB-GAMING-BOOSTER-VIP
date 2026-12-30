package com.sakib.gamingbooster.vip.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.input.InputManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.sakib.gamingbooster.vip.MainActivity
import com.sakib.gamingbooster.vip.R
import com.sakib.gamingbooster.vip.data.GameRepository
import com.sakib.gamingbooster.vip.data.PreferencesRepository
import com.sakib.gamingbooster.vip.engine.GameProfile
import com.sakib.gamingbooster.vip.engine.KeymapTargetNode
import com.sakib.gamingbooster.vip.engine.MacroDefinition
import com.sakib.gamingbooster.vip.engine.MacroEngine
import com.sakib.gamingbooster.vip.engine.MacroStep
import com.sakib.gamingbooster.vip.engine.MacroStepType
import com.sakib.gamingbooster.vip.engine.NodeKind
import com.sakib.gamingbooster.vip.engine.ProfileJsonCodec
import com.sakib.gamingbooster.vip.engine.TapActionType
import com.sakib.gamingbooster.vip.engine.TriggerAreaNode
import com.sakib.gamingbooster.vip.engine.TriggerMode
import com.sakib.gamingbooster.vip.shizuku.ShizukuBridge
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

@AndroidEntryPoint
class OverlayService : Service() {

    companion object {
        const val ACTION_START = "com.sakib.gamingbooster.vip.v3.START_OVERLAY"
        const val ACTION_STOP = "com.sakib.gamingbooster.vip.v3.STOP_OVERLAY"
        const val EXTRA_PKG = "extra_pkg"
        const val EXTRA_NAME = "extra_name"

        private const val CHANNEL_ID = "sakib_overlay_v3"
        private const val NOTIF_ID = 7001

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _activePackageFlow = MutableStateFlow("")
        val activePackageFlow: StateFlow<String> = _activePackageFlow.asStateFlow()
    }

    @Inject lateinit var shizukuBridge: ShizukuBridge
    @Inject lateinit var macroEngine: MacroEngine
    @Inject lateinit var gameRepo: GameRepository
    @Inject lateinit var prefsRepo: PreferencesRepository

    private lateinit var wm: WindowManager
    private lateinit var inputManager: InputManager
    private lateinit var displayManager: DisplayManager
    private var sensorManager: SensorManager? = null
    private var gyroRegistered = false
    private var lastGyroTsNs = 0L
    private var totalGyroDeg = 0f
    private var lastSyncedGyroDeg = 0f
    private var screenReceiverRegistered = false

    private val gyroListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            if (event == null || event.sensor.type != Sensor.TYPE_GYROSCOPE) return
            val ts = event.timestamp
            if (lastGyroTsNs == 0L) {
                lastGyroTsNs = ts
                return
            }
            val dtSec = (ts - lastGyroTsNs) * 1e-9f
            lastGyroTsNs = ts
            if (dtSec <= 0f || dtSec > 0.25f) return
            val wx = event.values[0]
            val wy = event.values[1]
            val wz = event.values[2]
            val magRadPerSec = kotlin.math.sqrt((wx * wx + wy * wy + wz * wz).toDouble()).toFloat()
            if (magRadPerSec > 0.08f) { // ignore hand micro-shake
                val deltaDeg = magRadPerSec * dtSec * 57.29578f
                macroEngine.addGyroRotationDegrees(deltaDeg)
                totalGyroDeg += deltaDeg
                if (totalGyroDeg - lastSyncedGyroDeg >= 2.0f) {
                    lastSyncedGyroDeg = totalGyroDeg
                    shizukuBridge.updateGyroRotationDegrees(totalGyroDeg)
                }
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                val (w, h) = screenSize()
                shizukuBridge.updateDisplayGeometry(w, h, displayRotation())
            }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    // Always release physical touchscreen grab on screen lock for 100% native lockscreen
                    shizukuBridge.setTouchCompositorEnabled(false)
                }
                Intent.ACTION_USER_PRESENT -> {
                    syncTouchCompositor()
                }
            }
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var activePkg = "default.game"
    private var activeName = "Game"
    private var activeProfile = GameProfile(packageName = "default.game")
    private var maxSafeOpacity = 0.8f

    private var snapLeft = true
    private var edgePillView: View? = null
    private var edgePillParams: WindowManager.LayoutParams? = null
    private var radialView: RadialDrawerView? = null
    private var editorView: View? = null
    private var sheetView: View? = null
    private var liveCanvasView: LiveIndicatorCanvasView? = null
    private val liveTriggerHitboxes = mutableListOf<View>()
    private var lastWarnMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        inputManager = getSystemService(Context.INPUT_SERVICE) as InputManager
        displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        runCatching { displayManager.registerDisplayListener(displayListener, Handler(Looper.getMainLooper())) }
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            registerReceiver(screenReceiver, filter)
            screenReceiverRegistered = true
        }
        maxSafeOpacity = runCatching { inputManager.maximumObscuringOpacityForTouch }.getOrDefault(0.8f)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.overlay_channel_name), NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        activePkg = intent?.getStringExtra(EXTRA_PKG) ?: "default.game"
        activeName = intent?.getStringExtra(EXTRA_NAME) ?: "Game"
        _activePackageFlow.value = activePkg

        startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        _isRunning.value = true

        attachEdgePill()
        scope.launch {
            activeProfile = gameRepo.loadProfile(activePkg, activeName)
            rebuildLiveOverlay()
            syncTouchCompositor()
            bindVolumeKeys()
            bindForegroundMonitor()
            var wasReady = shizukuBridge.status.value.isReady
            shizukuBridge.status.collect { st ->
                if (st.isReady && !wasReady) {
                    syncTouchCompositor()
                    bindVolumeKeys()
                    bindForegroundMonitor()
                }
                wasReady = st.isReady
            }
        }
        return START_STICKY
    }

    private fun buildNotification(): Notification {
        val openPending = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopPending = PendingIntent.getService(
            this, 1, Intent(this, OverlayService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Keymap Overlay • $activeName")
            .setContentText("Shizuku bridge active")
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(0, "Stop", stopPending)
            .build()
    }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()
    private fun dpf(v: Float): Float = v * resources.displayMetrics.density
    private fun isLandscape(): Boolean = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private fun screenSize(): Pair<Int, Int> {
        val b = wm.currentWindowMetrics.bounds
        return b.width().coerceAtLeast(1) to b.height().coerceAtLeast(1)
    }

    private fun displayRotation(): Int = runCatching {
        displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: android.view.Surface.ROTATION_0
    }.getOrDefault(android.view.Surface.ROTATION_0)

    private fun syncGyroMonitor() {
        val sm = sensorManager ?: return
        val needsGyro = activeProfile.triggers.any { it.antiSpamEnabled && it.antiSpamTurnUnlock } && editorView == null
        if (needsGyro && !gyroRegistered) {
            val gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return
            lastGyroTsNs = 0L
            runCatching {
                sm.registerListener(gyroListener, gyro, SensorManager.SENSOR_DELAY_GAME)
                gyroRegistered = true
            }
        } else if (!needsGyro && gyroRegistered) {
            runCatching { sm.unregisterListener(gyroListener) }
            gyroRegistered = false
            lastGyroTsNs = 0L
        }
    }

    private fun syncDirectGuardZones(w: Int, h: Int) {
        if (editorView != null || activeProfile.passThroughLocked) {
            shizukuBridge.setDirectGuardZones(FloatArray(0))
            return
        }
        val directZones = activeProfile.triggers.filter {
            (it.triggerMode == TriggerMode.TOUCH || it.triggerMode == TriggerMode.TOUCH_AND_VOLUME) &&
                it.antiSpamEnabled &&
                it.targets.isEmpty()
        }
        if (directZones.isEmpty()) {
            shizukuBridge.setDirectGuardZones(FloatArray(0))
            return
        }
        val packed = FloatArray(directZones.size * 7)
        directZones.forEachIndexed { idx, t ->
            val base = idx * 7
            packed[base + 0] = t.normX * w
            packed[base + 1] = t.normY * h
            packed[base + 2] = dpf(t.radiusDp)
            packed[base + 3] = t.antiSpamMaxFires.toFloat()
            packed[base + 4] = t.antiSpamLockoutMs.toFloat()
            packed[base + 5] = if (t.antiSpamTurnUnlock) 1f else 0f
            packed[base + 6] = t.id.hashCode().toFloat()
        }
        shizukuBridge.setDirectGuardZones(packed)
    }

    private fun syncTouchCompositor() {
        val (w, h) = screenSize()
        shizukuBridge.updateDisplayGeometry(w, h, displayRotation())
        syncDirectGuardZones(w, h)
        val hasDirectGuard = activeProfile.triggers.any {
            (it.triggerMode == TriggerMode.TOUCH || it.triggerMode == TriggerMode.TOUCH_AND_VOLUME) &&
                it.antiSpamEnabled &&
                it.targets.isEmpty()
        }
        val shouldEnable = (activeProfile.enableZeroFreezeAim || hasDirectGuard) &&
            editorView == null &&
            activeProfile.triggers.isNotEmpty()
        shizukuBridge.setTouchCompositorEnabled(shouldEnable)
        syncGyroMonitor()
    }


    private fun clampedOpacity(raw: Float): Float = raw.coerceIn(0.15f, maxSafeOpacity)

    private fun overlayParams(flags: Int, w: Int = WindowManager.LayoutParams.WRAP_CONTENT, h: Int = WindowManager.LayoutParams.WRAP_CONTENT) =
        WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }

    private fun warnShizuku() {
        val now = System.currentTimeMillis()
        if (now - lastWarnMs > 2500L) {
            lastWarnMs = now
            Toast.makeText(this, "Activate Shizuku in Settings → Activation Assistant", Toast.LENGTH_SHORT).show()
        }
    }

    private fun bindVolumeKeys() {
        val suppressUp = activeProfile.triggers.any {
            it.triggerMode == TriggerMode.VOLUME_UP || it.triggerMode == TriggerMode.TOUCH_AND_VOLUME
        }
        val suppressDown = activeProfile.triggers.any {
            it.triggerMode == TriggerMode.VOLUME_DOWN || it.triggerMode == TriggerMode.TOUCH_AND_VOLUME
        }
        shizukuBridge.setVolumeKeyListener(
            preferExclusiveGrab = activeProfile.enableEvdevVolumeGrab,
            suppressVolUp = suppressUp,
            suppressVolDown = suppressDown,
            onEmergencyUngrab = {
                scope.launch {
                    Toast.makeText(
                        this@OverlayService,
                        "Emergency chord (Vol+ & Vol- 2.5s): volume keys released",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        ) { keyCode, isDown ->
            val (w, h) = screenSize()
            shizukuBridge.updateDisplayGeometry(w, h, displayRotation())
            val matches = activeProfile.triggers.filter {
                when (it.triggerMode) {
                    TriggerMode.VOLUME_UP -> keyCode == KeyEvent.KEYCODE_VOLUME_UP
                    TriggerMode.VOLUME_DOWN -> keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                    TriggerMode.TOUCH_AND_VOLUME -> keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                    TriggerMode.TOUCH -> false
                }
            }
            for (t in matches) {
                if (isDown) macroEngine.onTriggerDown(t, activeProfile.macros, w, h)
                else macroEngine.onTriggerUp(t.id, activeProfile.macros, w, h)
            }
        }
    }

    private fun bindForegroundMonitor() {
        shizukuBridge.setForegroundAppListener { fgPkg ->
            if (fgPkg.isBlank() || fgPkg == packageName || fgPkg == "com.android.systemui") {
                return@setForegroundAppListener
            }
            scope.launch {
                if (!activeProfile.autoHideOutsideGame) return@launch
                if (fgPkg == activePkg) {
                    edgePillView?.visibility = View.VISIBLE
                    rebuildLiveOverlay()
                    bindVolumeKeys()
                } else {
                    macroEngine.cancelAll()
                    shizukuBridge.setVolumeKeyListener(listener = null)
                    clearLiveOverlay()
                    edgePillView?.visibility = View.GONE
                }
            }
        }
    }

    // ==================== SLIM EDGE PULL TAB ====================

    private fun attachEdgePill() {
        if (edgePillView != null) return
        val pill = View(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dpf(6f)
                setColor(0xDD00E5FF.toInt())
                setStroke(dp(1f), 0x88FFFFFF.toInt())
            }
        }
        val params = overlayParams(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            w = dp(10f),
            h = dp(56f)
        )
        scope.launch {
            val hp = prefsRepo.current()
            snapLeft = hp.snapLeft
            val (w, h) = screenSize()
            params.x = if (snapLeft) 0 else w - params.width
            params.y = (if (isLandscape()) hp.landscapeY else hp.portraitY).coerceIn(dp(24f), h - params.height - dp(24f))
            runCatching { wm.updateViewLayout(pill, params) }
        }

        var downX = 0f
        var downY = 0f
        var startY = 0
        pill.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    startY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val (_, h) = screenSize()
                    params.y = (startY + (ev.rawY - downY).toInt()).coerceIn(dp(24f), h - params.height - dp(24f))
                    runCatching { wm.updateViewLayout(pill, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    val (w, _) = screenSize()
                    if (abs(dx) < dp(12f) && abs(dy) < dp(12f)) {
                        toggleRadialDrawer()
                    } else if ((snapLeft && dx > dp(24f)) || (!snapLeft && dx < -dp(24f))) {
                        toggleRadialDrawer()
                    } else {
                        snapLeft = ev.rawX < w / 2f
                        params.x = if (snapLeft) 0 else w - params.width
                        runCatching { wm.updateViewLayout(pill, params) }
                        scope.launch { prefsRepo.saveHandlePosition(snapLeft, isLandscape(), params.y) }
                    }
                    true
                }
                else -> false
            }
        }
        edgePillView = pill
        edgePillParams = params
        runCatching { wm.addView(pill, params) }
    }

    // ==================== RADIAL DRAWER ====================

    private fun toggleRadialDrawer() {
        if (radialView != null) {
            removeRadialDrawer()
            return
        }
        removeSheet()
        val drawer = RadialDrawerView(
            context = this,
            anchorLeft = snapLeft,
            shizukuReady = shizukuBridge.status.value.isReady,
            onSelectAction = { action ->
                removeRadialDrawer()
                when (action) {
                    RadialDrawerView.RadialAction.EDIT_KEYMAP -> openKeymapEditor()
                    RadialDrawerView.RadialAction.MACROS -> openMacroManagerSheet()
                    RadialDrawerView.RadialAction.SETTINGS -> openKeymapSettingsSheet()
                    RadialDrawerView.RadialAction.RESET_POINTERS -> {
                        macroEngine.cancelAll()
                        Toast.makeText(this, "All pointers cancelled", Toast.LENGTH_SHORT).show()
                    }
                    RadialDrawerView.RadialAction.HOME -> {
                        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
            },
            onDismiss = { removeRadialDrawer() }
        )
        val p = overlayParams(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            w = dp(156f),
            h = dp(296f)
        ).apply {
            gravity = (if (snapLeft) Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL
        }
        radialView = drawer
        runCatching { wm.addView(drawer, p) }
    }

    private fun removeRadialDrawer() {
        radialView?.let { runCatching { wm.removeViewImmediate(it) } }
        radialView = null
    }

    // ==================== LIVE OVERLAY (ZERO-ALLOC CANVAS + BLOCKING HITBOXES) ====================

    private fun clearLiveOverlay() {
        liveCanvasView?.let { runCatching { wm.removeViewImmediate(it) } }
        liveCanvasView = null
        liveTriggerHitboxes.forEach { runCatching { wm.removeViewImmediate(it) } }
        liveTriggerHitboxes.clear()
    }

    private fun rebuildLiveOverlay() {
        clearLiveOverlay()
        if (editorView != null) return
        val (w, h) = screenSize()
        val safeAlpha = clampedOpacity(activeProfile.overlayOpacity)

        if (activeProfile.showIndicators && activeProfile.triggers.isNotEmpty()) {
            val canvasView = LiveIndicatorCanvasView(this, activeProfile, w, h).apply {
                alpha = safeAlpha
            }
            val cp = overlayParams(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                w = WindowManager.LayoutParams.MATCH_PARENT,
                h = WindowManager.LayoutParams.MATCH_PARENT
            )
            liveCanvasView = canvasView
            runCatching { wm.addView(canvasView, cp) }
        }

        if (activeProfile.passThroughLocked) return

        syncDirectGuardZones(w, h)
        for (trig in activeProfile.triggers) {
            // Skip blocking overlay hitbox for 0-target Touch triggers (Direct Button Guard filters real touches directly!)
            if ((trig.triggerMode == TriggerMode.TOUCH || trig.triggerMode == TriggerMode.TOUCH_AND_VOLUME) &&
                trig.targets.isNotEmpty()
            ) {
                val rPx = dp(trig.radiusDp)
                val size = rPx * 2
                val hitbox = View(this).apply {
                    setOnTouchListener { _, ev ->
                        when (ev.action) {
                            MotionEvent.ACTION_DOWN -> {
                                if (!shizukuBridge.status.value.isReady) {
                                    warnShizuku()
                                } else {
                                    macroEngine.onTriggerDown(trig, activeProfile.macros, w, h)
                                }
                                true
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                macroEngine.onTriggerUp(trig.id, activeProfile.macros, w, h)
                                true
                            }
                            else -> false
                        }
                    }
                }
                val hp = overlayParams(
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    w = size,
                    h = size
                ).apply {
                    x = (trig.normX * w).toInt() - rPx
                    y = (trig.normY * h).toInt() - rPx
                }
                liveTriggerHitboxes.add(hitbox)
                runCatching { wm.addView(hitbox, hp) }
            }
        }
    }

    // ==================== FEATURE 1: EDIT KEYMAP WITH ALIGNMENT GUIDES & NUDGE ====================

    private fun openKeymapEditor() {
        if (editorView != null) return
        shizukuBridge.setTouchCompositorEnabled(false)
        clearLiveOverlay()
        macroEngine.cancelAll()

        var working = activeProfile
        var selectedTriggerId: String? = working.triggers.firstOrNull()?.id
        var selectedTapId: String? = null
        val (w, h) = screenSize()

        val root = FrameLayout(this).apply { setBackgroundColor(0x550D0F14) }
        val guideView = EditorGuidesCanvasView(this, working, w, h)
        root.addView(guideView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        val nodeLayer = FrameLayout(this)
        root.addView(nodeLayer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        val nudgeReadout = TextView(this).apply {
            text = "Select node"
            textSize = 11f
            setTextColor(Color.parseColor("#00E5FF"))
            setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
        }

        fun updateReadout() {
            val trig = working.triggers.firstOrNull { it.id == selectedTriggerId }
            val tap = working.triggers.flatMap { it.targets }.firstOrNull { it.id == selectedTapId }
            nudgeReadout.text = when {
                tap != null -> "${tap.label} (${(tap.normX * w).toInt()}, ${(tap.normY * h).toInt()})"
                trig != null -> "${trig.name} (${(trig.normX * w).toInt()}, ${(trig.normY * h).toInt()})"
                else -> "Drag or tap node"
            }
        }

        fun computeSnapAndGuides(
            dragId: String,
            rawCx: Float,
            rawCy: Float,
            view: View
        ): Pair<Float, Float> {
            val centerThresh = dp(10f).toFloat()
            val siblingThresh = 12f
            var sx = rawCx
            var sy = rawCy
            var snapV: Float? = null
            var snapH: Float? = null
            var sibX: Float? = null
            var sibY: Float? = null

            if (abs(rawCx - w / 2f) < centerThresh) {
                sx = w / 2f; snapV = w / 2f
            }
            if (abs(rawCy - h / 2f) < centerThresh) {
                sy = h / 2f; snapH = h / 2f
            }

            val allPoints = mutableListOf<Triple<String, Float, Float>>()
            working.triggers.forEach { t ->
                allPoints.add(Triple(t.id, t.normX * w, t.normY * h))
                t.targets.forEach { n -> allPoints.add(Triple(n.id, n.normX * w, n.normY * h)) }
            }
            for ((id, px, py) in allPoints) {
                if (id == dragId) continue
                if (snapV == null && abs(rawCx - px) < siblingThresh) {
                    sx = px; sibX = px
                }
                if (snapH == null && abs(rawCy - py) < siblingThresh) {
                    sy = py; sibY = py
                }
            }
            val snapped = snapV != null || snapH != null || sibX != null || sibY != null
            if (snapped && (guideView.snapCenterX != snapV || guideView.snapCenterY != snapH || guideView.snapSibX != sibX || guideView.snapSibY != sibY)) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
            guideView.setGuides(working, snapV, snapH, sibX, sibY)
            return sx to sy
        }

        fun rebuildNodes() {
            guideView.setGuides(working, null, null, null, null)
            nodeLayer.removeAllViews()
            updateReadout()

            working.triggers.forEach { trig ->
                val rPx = dp(trig.radiusDp)
                val dia = rPx * 2
                val isSel = trig.id == selectedTriggerId && selectedTapId == null
                val tv = TextView(this).apply {
                    text = "${trig.name}\n${trig.triggerMode.label}"
                    textSize = 10f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(if (isSel) 0x5500E5FF else 0x447C4DFF)
                        setStroke(dp(2f), if (isSel) 0xFF00E5FF.toInt() else 0xFF7C4DFF.toInt())
                    }
                }
                val lp = FrameLayout.LayoutParams(dia, dia).apply {
                    leftMargin = ((trig.normX * w).toInt() - rPx).coerceIn(0, (w - dia).coerceAtLeast(0))
                    topMargin = ((trig.normY * h).toInt() - rPx).coerceIn(0, (h - dia).coerceAtLeast(0))
                }
                var dx = 0f; var dy = 0f; var sl = 0; var st = 0
                tv.setOnTouchListener { v, ev ->
                    val clp = v.layoutParams as FrameLayout.LayoutParams
                    when (ev.action) {
                        MotionEvent.ACTION_DOWN -> {
                            dx = ev.rawX; dy = ev.rawY; sl = clp.leftMargin; st = clp.topMargin
                            selectedTriggerId = trig.id; selectedTapId = null
                            updateReadout()
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val rawCx = sl + (ev.rawX - dx) + rPx
                            val rawCy = st + (ev.rawY - dy) + rPx
                            val (cx, cy) = computeSnapAndGuides(trig.id, rawCx, rawCy, v)
                            clp.leftMargin = (cx - rPx).toInt().coerceIn(0, (w - dia).coerceAtLeast(0))
                            clp.topMargin = (cy - rPx).toInt().coerceIn(0, (h - dia).coerceAtLeast(0))
                            v.layoutParams = clp
                            working = working.copy(
                                triggers = working.triggers.map {
                                    if (it.id == trig.id) it.copy(
                                        normX = ((clp.leftMargin + rPx).toFloat() / w).coerceIn(0.02f, 0.98f),
                                        normY = ((clp.topMargin + rPx).toFloat() / h).coerceIn(0.02f, 0.98f)
                                    ) else it
                                }
                            )
                            guideView.setGuides(working, guideView.snapCenterX, guideView.snapCenterY, guideView.snapSibX, guideView.snapSibY)
                            updateReadout()
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            guideView.setGuides(working, null, null, null, null)
                            val moved = hypot((ev.rawX - dx).toDouble(), (ev.rawY - dy).toDouble()) > dp(8f)
                            if (!moved) {
                                val latest = working.triggers.firstOrNull { it.id == trig.id } ?: trig
                                openTriggerConfigSheet(latest, working.macros,
                                    onUpdated = { u ->
                                        working = working.copy(triggers = working.triggers.map { if (it.id == u.id) u else it })
                                        rebuildNodes()
                                    },
                                    onDelete = {
                                        working = working.copy(triggers = working.triggers.filterNot { it.id == trig.id })
                                        selectedTriggerId = working.triggers.firstOrNull()?.id
                                        rebuildNodes()
                                    }
                                )
                            } else rebuildNodes()
                            true
                        }
                        else -> false
                    }
                }
                nodeLayer.addView(tv, lp)

                // Linked Tap / Macro Trigger nodes
                trig.targets.forEachIndexed { idx, node ->
                    val sz = dp(42f)
                    val isTapSel = node.id == selectedTapId
                    val isMacro = node.kind == NodeKind.MACRO_TRIGGER
                    val nv = TextView(this).apply {
                        text = if (isMacro) "M$idx" else "$idx"
                        textSize = 12f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(Color.parseColor("#0D0F14"))
                        gravity = Gravity.CENTER
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(if (isMacro) 0xFF7C4DFF.toInt() else 0xFF00E5FF.toInt())
                            setStroke(dp(if (isTapSel) 3f else 1.5f), Color.WHITE)
                        }
                    }
                    val nlp = FrameLayout.LayoutParams(sz, sz).apply {
                        leftMargin = ((node.normX * w).toInt() - sz / 2).coerceIn(0, (w - sz).coerceAtLeast(0))
                        topMargin = ((node.normY * h).toInt() - sz / 2).coerceIn(0, (h - sz).coerceAtLeast(0))
                    }
                    var tdx = 0f; var tdy = 0f; var tsl = 0; var tst = 0
                    nv.setOnTouchListener { v, ev ->
                        val clp = v.layoutParams as FrameLayout.LayoutParams
                        when (ev.action) {
                            MotionEvent.ACTION_DOWN -> {
                                tdx = ev.rawX; tdy = ev.rawY; tsl = clp.leftMargin; tst = clp.topMargin
                                selectedTriggerId = trig.id; selectedTapId = node.id
                                updateReadout()
                                true
                            }
                            MotionEvent.ACTION_MOVE -> {
                                val rawCx = tsl + (ev.rawX - tdx) + sz / 2f
                                val rawCy = tst + (ev.rawY - tdy) + sz / 2f
                                val (cx, cy) = computeSnapAndGuides(node.id, rawCx, rawCy, v)
                                clp.leftMargin = (cx - sz / 2f).toInt().coerceIn(0, (w - sz).coerceAtLeast(0))
                                clp.topMargin = (cy - sz / 2f).toInt().coerceIn(0, (h - sz).coerceAtLeast(0))
                                v.layoutParams = clp
                                working = working.copy(
                                    triggers = working.triggers.map { tr ->
                                        if (tr.id == trig.id) tr.copy(targets = tr.targets.map {
                                            if (it.id == node.id) it.copy(
                                                normX = ((clp.leftMargin + sz / 2f) / w).coerceIn(0.02f, 0.98f),
                                                normY = ((clp.topMargin + sz / 2f) / h).coerceIn(0.02f, 0.98f)
                                            ) else it
                                        }) else tr
                                    }
                                )
                                guideView.setGuides(working, guideView.snapCenterX, guideView.snapCenterY, guideView.snapSibX, guideView.snapSibY)
                                updateReadout()
                                true
                            }
                            MotionEvent.ACTION_UP -> {
                                guideView.setGuides(working, null, null, null, null)
                                val moved = hypot((ev.rawX - tdx).toDouble(), (ev.rawY - tdy).toDouble()) > dp(8f)
                                if (!moved) {
                                    val latest = working.triggers.firstOrNull { it.id == trig.id }?.targets?.firstOrNull { it.id == node.id } ?: node
                                    openTapConfigSheet(latest, working.macros) { u ->
                                        working = working.copy(
                                            triggers = working.triggers.map { tr ->
                                                if (tr.id == trig.id) tr.copy(targets = tr.targets.map { if (it.id == u.id) u else it }) else tr
                                            }
                                        )
                                        rebuildNodes()
                                    }
                                } else rebuildNodes()
                                true
                            }
                            else -> false
                        }
                    }
                    nodeLayer.addView(nv, nlp)
                }
            }
        }

        // Top Floating Editor Bar (Edit | Add Component | Save | Close)
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
            background = GradientDrawable().apply {
                cornerRadius = dpf(14f)
                setColor(0xEE161A22.toInt())
                setStroke(dp(1.2f), 0xAA00E5FF.toInt())
            }
        }
        bar.addView(pillBtn("Edit") {
            val trig = working.triggers.firstOrNull { it.id == selectedTriggerId } ?: working.triggers.firstOrNull()
            if (trig != null) {
                openTriggerConfigSheet(trig, working.macros,
                    onUpdated = { u ->
                        working = working.copy(triggers = working.triggers.map { if (it.id == u.id) u else it })
                        rebuildNodes()
                    },
                    onDelete = {
                        working = working.copy(triggers = working.triggers.filterNot { it.id == trig.id })
                        rebuildNodes()
                    }
                )
            }
        })
        bar.addView(pillBtn("Add Component") {
            val idx = working.triggers.size + 1
            val newTrig = TriggerAreaNode(
                name = "Trigger $idx",
                normX = (0.18f + idx * 0.08f).coerceAtMost(0.75f),
                normY = 0.48f,
                targets = listOf(KeymapTargetNode(label = "0", normX = 0.68f, normY = 0.56f))
            )
            working = working.copy(triggers = working.triggers + newTrig)
            selectedTriggerId = newTrig.id
            selectedTapId = null
            rebuildNodes()
        })
        bar.addView(pillBtn("Save", accent = true) {
            activeProfile = working
            scope.launch {
                gameRepo.saveProfile(working)
                Toast.makeText(this@OverlayService, "Profile saved", Toast.LENGTH_SHORT).show()
            }
            closeKeymapEditor()
            bindVolumeKeys()
        })
        bar.addView(pillBtn("Close") { closeKeymapEditor() })
        root.addView(bar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = dp(10f)
        })

        // Compact Fine-Nudge D-pad (±1 px) at bottom center
        fun nudgeSelected(pxDx: Float, pxDy: Float) {
            val nx = pxDx / w
            val ny = pxDy / h
            if (selectedTapId != null) {
                working = working.copy(
                    triggers = working.triggers.map { tr ->
                        tr.copy(targets = tr.targets.map {
                            if (it.id == selectedTapId) it.copy(
                                normX = (it.normX + nx).coerceIn(0.02f, 0.98f),
                                normY = (it.normY + ny).coerceIn(0.02f, 0.98f)
                            ) else it
                        })
                    }
                )
            } else if (selectedTriggerId != null) {
                working = working.copy(
                    triggers = working.triggers.map {
                        if (it.id == selectedTriggerId) it.copy(
                            normX = (it.normX + nx).coerceIn(0.02f, 0.98f),
                            normY = (it.normY + ny).coerceIn(0.02f, 0.98f)
                        ) else it
                    }
                )
            }
            rebuildNodes()
        }

        val nudgeBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
            background = GradientDrawable().apply {
                cornerRadius = dpf(14f)
                setColor(0xE8161A22.toInt())
                setStroke(dp(1f), 0x887C4DFF.toInt())
            }
        }
        nudgeBar.addView(nudgeReadout)
        nudgeBar.addView(chipBtn("◀", false) { nudgeSelected(-1f, 0f) })
        nudgeBar.addView(chipBtn("▲", false) { nudgeSelected(0f, -1f) })
        nudgeBar.addView(chipBtn("▼", false) { nudgeSelected(0f, 1f) })
        nudgeBar.addView(chipBtn("▶", false) { nudgeSelected(1f, 0f) })
        root.addView(nudgeBar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(10f)
        })

        rebuildNodes()

        val ep = overlayParams(
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            w = WindowManager.LayoutParams.MATCH_PARENT,
            h = WindowManager.LayoutParams.MATCH_PARENT
        )
        editorView = root
        runCatching { wm.addView(root, ep) }
    }

    private fun closeKeymapEditor() {
        removeSheet()
        editorView?.let { runCatching { wm.removeViewImmediate(it) } }
        editorView = null
        rebuildLiveOverlay()
        syncTouchCompositor()
    }

    // ==================== TRIGGER & TAP CONFIG SHEETS ====================

    private fun openTriggerConfigSheet(
        trigger: TriggerAreaNode,
        macros: List<MacroDefinition>,
        onUpdated: (TriggerAreaNode) -> Unit,
        onDelete: () -> Unit
    ) {
        var cur = trigger
        val box = makeSheet("Trigger Configuration")
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val nameEt = EditText(this).apply {
            setText(cur.name)
            setTextColor(Color.WHITE)
            textSize = 13f
        }
        col.addView(label("Name"))
        col.addView(nameEt)

        col.addView(label("Trigger Mode (Volume Up/Down Unlocked)"))
        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun drawModes() {
            modeRow.removeAllViews()
            TriggerMode.entries.forEach { m ->
                modeRow.addView(chipBtn(m.label.replace(" ", "\n"), cur.triggerMode == m) {
                    cur = cur.copy(triggerMode = m)
                    drawModes()
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(3f) })
            }
        }
        drawModes()
        col.addView(modeRow)

        col.addView(toggleRow("Block original touch", cur.blockOriginalTouch) { cur = cur.copy(blockOriginalTouch = it) })

        // 3-Layer Smart Anti-Spam Panic Guard (Gloo Wall / Rapid Trigger)
        val antiSpamBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (cur.antiSpamEnabled) View.VISIBLE else View.GONE
            setPadding(dp(6f), dp(2f), dp(4f), dp(4f))
        }
        col.addView(toggleRow("Anti-Spam Panic Guard (Gloo Wall)", cur.antiSpamEnabled) { enabled ->
            cur = cur.copy(antiSpamEnabled = enabled)
            antiSpamBox.visibility = if (enabled) View.VISIBLE else View.GONE
        })

        antiSpamBox.addView(label("Max Fires Per Burst (ignores 5-6 panic clicks)"))
        val maxFiresRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun drawMaxFires() {
            maxFiresRow.removeAllViews()
            listOf(1, 2, 3).forEach { cnt ->
                maxFiresRow.addView(chipBtn("$cnt× Fire", cur.antiSpamMaxFires == cnt) {
                    cur = cur.copy(antiSpamMaxFires = cnt)
                    drawMaxFires()
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f) })
            }
        }
        drawMaxFires()
        antiSpamBox.addView(maxFiresRow)

        val lockLabel = label("Panic Lockout Window: ${cur.antiSpamLockoutMs} ms")
        val lockSeek = SeekBar(this).apply {
            max = 700 // 100..800 ms
            progress = (cur.antiSpamLockoutMs - 100).coerceIn(0, 700)
        }
        fun setLockMs(v: Int) {
            val c = v.coerceIn(100, 800)
            cur = cur.copy(antiSpamLockoutMs = c)
            lockSeek.progress = c - 100
            lockLabel.text = "Panic Lockout Window: $c ms (sliding reset)"
        }
        lockSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) setLockMs(100 + p)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        antiSpamBox.addView(lockLabel)
        val lockRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        lockRow.addView(chipBtn("−", false) { setLockMs(cur.antiSpamLockoutMs - 10) })
        lockRow.addView(lockSeek, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        lockRow.addView(chipBtn("+", false) { setLockMs(cur.antiSpamLockoutMs + 10) })
        antiSpamBox.addView(lockRow)

        antiSpamBox.addView(toggleRow("Smart Turn/Swipe Unlock (360° Wall)", cur.antiSpamTurnUnlock) {
            cur = cur.copy(antiSpamTurnUnlock = it)
        })
        col.addView(antiSpamBox)

        col.addView(label("Linked Components (${cur.targets.size})"))
        val tBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun drawTargets() {
            tBox.removeAllViews()
            cur.targets.forEachIndexed { idx, node ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(3f), 0, dp(3f))
                }
                val kindTxt = if (node.kind == NodeKind.MACRO_TRIGGER) "Macro" else node.actionType.label
                row.addView(TextView(this).apply {
                    text = "#$idx $kindTxt (${node.durationMs}ms)"
                    setTextColor(Color.WHITE)
                    textSize = 12f
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                row.addView(chipBtn("Edit", true) {
                    openTapConfigSheet(node, macros) { updated ->
                        cur = cur.copy(targets = cur.targets.map { if (it.id == updated.id) updated else it })
                        onUpdated(cur.copy(name = nameEt.text.toString().ifBlank { cur.name }))
                        openTriggerConfigSheet(cur, macros, onUpdated, onDelete)
                    }
                })
                row.addView(chipBtn("Del", false) {
                    cur = cur.copy(targets = cur.targets.filterNot { it.id == node.id })
                    drawTargets()
                })
                tBox.addView(row)
            }
        }
        drawTargets()
        col.addView(tBox)

        val addRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6f), 0, 0) }
        addRow.addView(pillBtn("+ Tap") {
            val n = cur.targets.size
            cur = cur.copy(targets = cur.targets + KeymapTargetNode(kind = NodeKind.TAP, label = "$n", normX = 0.66f + (n * 0.04f).coerceAtMost(0.24f), normY = 0.56f))
            drawTargets()
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f) })
        addRow.addView(pillBtn("+ Macro Trigger") {
            val n = cur.targets.size
            cur = cur.copy(targets = cur.targets + KeymapTargetNode(kind = NodeKind.MACRO_TRIGGER, label = "M$n", macroId = macros.firstOrNull()?.id, normX = 0.62f, normY = 0.44f))
            drawTargets()
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(addRow)

        val actRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10f), 0, 0) }
        actRow.addView(pillBtn("Apply", accent = true) {
            onUpdated(cur.copy(name = nameEt.text.toString().ifBlank { cur.name }))
            removeSheet()
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f) })
        actRow.addView(pillBtn("Delete") { onDelete(); removeSheet() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f) })
        actRow.addView(pillBtn("Close") { removeSheet() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(actRow)

        box.addView(ScrollView(this).apply { addView(col) })
        showSheet(box)
    }

    private fun openTapConfigSheet(
        node: KeymapTargetNode,
        macros: List<MacroDefinition>,
        onSaved: (KeymapTargetNode) -> Unit
    ) {
        var cur = node
        val box = makeSheet(if (cur.kind == NodeKind.MACRO_TRIGGER) "Macro Trigger Config" else "Tap Configuration")
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        if (cur.kind == NodeKind.MACRO_TRIGGER) {
            col.addView(label("Select Macro to Bind"))
            val mCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            fun drawMacros() {
                mCol.removeAllViews()
                if (macros.isEmpty()) {
                    mCol.addView(label("No macros saved yet. Open Macros from the radial menu."))
                } else {
                    macros.forEach { m ->
                        mCol.addView(chipBtn("${m.name} (${m.steps.size} steps)", cur.macroId == m.id) {
                            cur = cur.copy(macroId = m.id)
                            drawMacros()
                        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4f) })
                    }
                }
            }
            drawMacros()
            col.addView(mCol)
        } else {
            col.addView(label("Action Mode"))
            val typeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            fun drawTypes() {
                typeRow.removeAllViews()
                TapActionType.entries.forEach { t ->
                    typeRow.addView(chipBtn(t.label.replace(" ", "\n"), cur.actionType == t) {
                        cur = cur.copy(actionType = t)
                        drawTypes()
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(3f) })
                }
            }
            drawTypes()
            col.addView(typeRow)

            // Precision Tap Duration (ms) Slider with - / + buttons
            val durLabel = label("Tap Duration: ${cur.durationMs} ms")
            val durSeek = SeekBar(this).apply {
                max = 492 // 8..500 ms
                progress = (cur.durationMs - 8).coerceIn(0, 492)
            }
            fun setDur(v: Int) {
                val c = v.coerceIn(8, 500)
                cur = cur.copy(durationMs = c)
                durSeek.progress = c - 8
                durLabel.text = if (c < 20) "Tap Duration: $c ms (⚠ >50Hz warning)" else "Tap Duration: $c ms"
            }
            durSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) setDur(8 + p)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
            col.addView(durLabel)
            val durRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            durRow.addView(chipBtn("−", false) { setDur(cur.durationMs - 1) })
            durRow.addView(durSeek, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            durRow.addView(chipBtn("+", false) { setDur(cur.durationMs + 1) })
            col.addView(durRow)

            // Interval & Repeat
            val intLabel = label("Interval: ${cur.intervalMs} ms")
            col.addView(intLabel)
            col.addView(SeekBar(this).apply {
                max = 990
                progress = (cur.intervalMs - 10).coerceIn(0, 990)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        if (fromUser) {
                            cur = cur.copy(intervalMs = 10 + p)
                            intLabel.text = "Interval: ${cur.intervalMs} ms"
                        }
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            })

            val repLabel = label("Multi-Tap Repeat: ${cur.repeatCount}")
            col.addView(repLabel)
            col.addView(SeekBar(this).apply {
                max = 29
                progress = (cur.repeatCount - 1).coerceIn(0, 29)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        if (fromUser) {
                            cur = cur.copy(repeatCount = 1 + p)
                            repLabel.text = "Multi-Tap Repeat: ${cur.repeatCount}"
                        }
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            })
        }

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10f), 0, 0) }
        btnRow.addView(pillBtn("Save", accent = true) { onSaved(cur); removeSheet() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f) })
        btnRow.addView(pillBtn("Close") { removeSheet() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(btnRow)

        box.addView(ScrollView(this).apply { addView(col) })
        showSheet(box)
    }

    // ==================== FEATURE 2: KEYMAP SETTINGS ====================

    private fun openKeymapSettingsSheet() {
        var cur = activeProfile
        val box = makeSheet("Keymap Settings")
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        fun applyLive() {
            activeProfile = cur
            rebuildLiveOverlay()
            scope.launch { gameRepo.saveProfile(cur) }
        }

        col.addView(toggleRow("Show Indicators", cur.showIndicators) { cur = cur.copy(showIndicators = it); applyLive() })
        col.addView(toggleRow("Dashed Indicator Style", cur.dashedIndicators) { cur = cur.copy(dashedIndicators = it); applyLive() })
        col.addView(toggleRow("Lock Pass-Through (disable touch triggers)", cur.passThroughLocked) { cur = cur.copy(passThroughLocked = it); applyLive() })
        col.addView(toggleRow("Silent Volume Grab (Native EVIOCGRAB + uinput)", cur.enableEvdevVolumeGrab) {
            cur = cur.copy(enableEvdevVolumeGrab = it)
            applyLive()
            bindVolumeKeys()
        })
        col.addView(toggleRow("Zero-Freeze Sniper Aim (Unified Touch Compositor)", cur.enableZeroFreezeAim) {
            cur = cur.copy(enableZeroFreezeAim = it)
            applyLive()
            syncTouchCompositor()
        })

        col.addView(toggleRow("Auto-Hide Overlay Outside Game", cur.autoHideOutsideGame) {
            cur = cur.copy(autoHideOutsideGame = it)
            applyLive()
        })

        val maxPct = (maxSafeOpacity * 100).toInt()
        val opLabel = label("Overlay Opacity: ${(clampedOpacity(cur.overlayOpacity) * 100).toInt()}% (max $maxPct%)")
        col.addView(opLabel)
        col.addView(SeekBar(this).apply {
            max = (maxPct - 15).coerceAtLeast(10)
            progress = ((clampedOpacity(cur.overlayOpacity) * 100).toInt() - 15).coerceIn(0, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val v = (15 + p) / 100f
                        cur = cur.copy(overlayOpacity = clampedOpacity(v))
                        opLabel.text = "Overlay Opacity: ${15 + p}% (max $maxPct%)"
                        applyLive()
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })

        val ioRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8f), 0, 0) }
        ioRow.addView(pillBtn("Export JSON") {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Keymap Profile", ProfileJsonCodec.encode(cur)))
            Toast.makeText(this, "Profile JSON copied", Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f) })
        ioRow.addView(pillBtn("Import JSON") {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val txt = cm.primaryClip?.getItemAt(0)?.text?.toString()
            val decoded = txt?.let { ProfileJsonCodec.decode(it, activePkg) }
            if (decoded != null) {
                cur = decoded
                applyLive()
                bindVolumeKeys()
                syncTouchCompositor()
                Toast.makeText(this, "Imported profile", Toast.LENGTH_SHORT).show()
            } else Toast.makeText(this, "Clipboard has no valid profile JSON", Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(ioRow)

        val actRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8f), 0, 0) }
        actRow.addView(pillBtn("Reset Game") {
            scope.launch {
                gameRepo.resetProfile(activePkg)
                activeProfile = gameRepo.loadProfile(activePkg, activeName)
                rebuildLiveOverlay()
                removeSheet()
                Toast.makeText(this@OverlayService, "Profile reset", Toast.LENGTH_SHORT).show()
            }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f) })
        actRow.addView(pillBtn("Done", accent = true) { applyLive(); removeSheet() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(actRow)

        box.addView(ScrollView(this).apply { addView(col) })
        showSheet(box)
    }

    // ==================== FEATURE 3: MACRO SYSTEM ====================

    private fun openMacroManagerSheet() {
        val (w, h) = screenSize()
        val box = makeSheet("Macros (${activeProfile.macros.size})")
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        activeProfile.macros.forEach { macro ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4f), 0, dp(4f))
            }
            row.addView(TextView(this).apply {
                text = "${macro.name} • ${macro.steps.size} steps ×${macro.repeatCount}"
                setTextColor(Color.WHITE)
                textSize = 12f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(chipBtn("Run", true) {
                if (!macroEngine.runMacroOnce(macro, w, h)) warnShizuku()
            })
            row.addView(chipBtn("Edit", false) {
                openMacroEditorSheet(macro)
            })
            col.addView(row)
        }

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10f), 0, 0) }
        btnRow.addView(pillBtn("+ New Macro", accent = true) {
            val m = MacroDefinition(name = "Macro ${activeProfile.macros.size + 1}")
            openMacroEditorSheet(m, isNew = true)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f) })
        btnRow.addView(pillBtn("Close") { removeSheet() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(btnRow)

        box.addView(ScrollView(this).apply { addView(col) })
        showSheet(box)
    }

    private fun openMacroEditorSheet(macro: MacroDefinition, isNew: Boolean = false) {
        var cur = macro
        val box = makeSheet("Edit Macro")
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val nameEt = EditText(this).apply {
            setText(cur.name)
            setTextColor(Color.WHITE)
            textSize = 13f
        }
        col.addView(label("Macro Name"))
        col.addView(nameEt)

        val stepsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun drawSteps() {
            stepsBox.removeAllViews()
            cur.steps.forEachIndexed { idx, s ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(3f), 0, dp(3f))
                }
                val desc = if (s.type == MacroStepType.DELAY) "${s.delayMs}ms" else "(${(s.normX * 100).toInt()}%, ${(s.normY * 100).toInt()}%) ${s.durationMs}ms"
                row.addView(TextView(this).apply {
                    text = "${idx + 1}. ${s.type.label} $desc"
                    setTextColor(Color.WHITE)
                    textSize = 11.5f
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                row.addView(chipBtn("Del", false) {
                    cur = cur.copy(steps = cur.steps.filterNot { it.id == s.id })
                    drawSteps()
                })
                stepsBox.addView(row)
            }
        }
        drawSteps()
        col.addView(stepsBox)

        val addSteps = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6f), 0, 0) }
        MacroStepType.entries.forEach { st ->
            addSteps.addView(chipBtn("+${st.label.replace("Touch ", "")}", false) {
                cur = cur.copy(steps = cur.steps + MacroStep(type = st, normX = 0.7f, normY = 0.55f, durationMs = 35, delayMs = 50))
                drawSteps()
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(2f) })
        }
        col.addView(addSteps)

        val actRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10f), 0, 0) }
        actRow.addView(pillBtn("Save", accent = true) {
            val saved = cur.copy(name = nameEt.text.toString().ifBlank { cur.name })
            val updatedList = if (isNew) activeProfile.macros + saved else activeProfile.macros.map { if (it.id == saved.id) saved else it }
            activeProfile = activeProfile.copy(macros = updatedList)
            scope.launch { gameRepo.saveProfile(activeProfile) }
            openMacroManagerSheet()
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f) })
        if (!isNew) {
            actRow.addView(pillBtn("Delete") {
                activeProfile = activeProfile.copy(macros = activeProfile.macros.filterNot { it.id == cur.id })
                scope.launch { gameRepo.saveProfile(activeProfile) }
                openMacroManagerSheet()
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f) })
        }
        actRow.addView(pillBtn("Back") { openMacroManagerSheet() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(actRow)

        box.addView(ScrollView(this).apply { addView(col) })
        showSheet(box)
    }

    // ==================== SHEET & WIDGET HELPERS ====================

    private fun makeSheet(title: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
        background = GradientDrawable().apply {
            cornerRadius = dpf(18f)
            setColor(0xF5161A22.toInt())
            setStroke(dp(1.2f), 0xAA00E5FF.toInt())
        }
        addView(TextView(context).apply {
            text = title
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#00E5FF"))
            setPadding(0, 0, 0, dp(6f))
        })
    }

    private fun label(txt: String) = TextView(this).apply {
        text = txt; textSize = 11.5f; setTextColor(Color.parseColor("#94A3B8")); setPadding(0, dp(7f), 0, dp(3f))
    }

    private fun toggleRow(txt: String, checked: Boolean, onChange: (Boolean) -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(5f), 0, dp(5f))
        addView(TextView(context).apply {
            text = txt; setTextColor(Color.WHITE); textSize = 12.5f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        addView(Switch(context).apply { isChecked = checked; setOnCheckedChangeListener { _, c -> onChange(c) } })
    }

    private fun pillBtn(txt: String, accent: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        text = txt; isAllCaps = false; textSize = 11.5f
        setTextColor(if (accent) Color.parseColor("#0D0F14") else Color.WHITE)
        background = GradientDrawable().apply {
            cornerRadius = dpf(10f)
            setColor(if (accent) 0xFF00E5FF.toInt() else 0xFF1F2530.toInt())
        }
        setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
        minHeight = dp(34f); minWidth = dp(48f)
        setOnClickListener { onClick() }
    }

    private fun chipBtn(txt: String, selected: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = txt; textSize = 10.5f; gravity = Gravity.CENTER
        setTextColor(if (selected) Color.parseColor("#0D0F14") else Color.WHITE)
        setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
        background = GradientDrawable().apply {
            cornerRadius = dpf(8f)
            setColor(if (selected) 0xFF00E5FF.toInt() else 0xFF1F2530.toInt())
        }
        setOnClickListener { onClick() }
    }

    private fun showSheet(v: View) {
        removeSheet()
        val p = overlayParams(
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            w = dp(360f)
        ).apply { gravity = Gravity.CENTER }
        v.setOnTouchListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_OUTSIDE) { removeSheet(); true } else false
        }
        sheetView = v
        runCatching { wm.addView(v, p) }
    }

    private fun removeSheet() {
        sheetView?.let { runCatching { wm.removeViewImmediate(it) } }
        sheetView = null
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val (dw, dh) = screenSize()
        shizukuBridge.updateDisplayGeometry(dw, dh, displayRotation())
        rebuildLiveOverlay()
    }

    override fun onDestroy() {
        _isRunning.value = false
        runCatching { displayManager.unregisterDisplayListener(displayListener) }
        if (gyroRegistered) {
            runCatching { sensorManager?.unregisterListener(gyroListener) }
            gyroRegistered = false
        }
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
            screenReceiverRegistered = false
        }
        shizukuBridge.setVolumeKeyListener(listener = null)
        shizukuBridge.setTouchCompositorEnabled(false)
        shizukuBridge.setForegroundAppListener(null)
        macroEngine.cancelAll()
        removeSheet()
        removeRadialDrawer()
        closeKeymapEditor()
        clearLiveOverlay()
        edgePillView?.let { runCatching { wm.removeViewImmediate(it) } }
        edgePillView = null
        scope.cancel()
        super.onDestroy()
    }
}

private class LiveIndicatorCanvasView(
    context: Context,
    private val profile: GameProfile,
    private val sw: Int,
    private val sh: Int
) : View(context) {
    private val d = resources.displayMetrics.density
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00E5FF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * d
        if (profile.dashedIndicators) pathEffect = DashPathEffect(floatArrayOf(6f * d, 4f * d), 0f)
    }
    private val macroRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF7C4DFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * d
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAA00E5FF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * d
        pathEffect = DashPathEffect(floatArrayOf(6f * d, 4f * d), 0f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 10.5f * d
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        val w = if (width > 0) width else sw
        val h = if (height > 0) height else sh
        for (t in profile.triggers) {
            val sx = t.normX * w
            val sy = t.normY * h
            canvas.drawCircle(sx, sy, t.radiusDp * d, ringPaint)
            canvas.drawText(t.name, sx, sy + 4f * d, textPaint)
            t.targets.forEachIndexed { idx, n ->
                val ex = n.normX * w
                val ey = n.normY * h
                path.reset()
                path.moveTo(sx, sy)
                val mx = (sx + ex) / 2f
                val my = (sy + ey) / 2f - 22f * d
                path.quadTo(mx, my, ex, ey)
                canvas.drawPath(path, linePaint)
                canvas.drawCircle(ex, ey, 16f * d, if (n.kind == NodeKind.MACRO_TRIGGER) macroRingPaint else ringPaint)
                canvas.drawText(if (n.kind == NodeKind.MACRO_TRIGGER) "M$idx" else "$idx", ex, ey + 4f * d, textPaint)
            }
        }
    }
}

private class EditorGuidesCanvasView(
    context: Context,
    private var profile: GameProfile,
    private val sw: Int,
    private val sh: Int
) : View(context) {
    private val d = resources.displayMetrics.density
    var snapCenterX: Float? = null
    var snapCenterY: Float? = null
    var snapSibX: Float? = null
    var snapSibY: Float? = null

    private val centerGuidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00E5FF.toInt()
        strokeWidth = 1.4f * d
        style = Paint.Style.STROKE
    }
    private val sibGuidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFF2EE6.toInt()
        strokeWidth = 1.4f * d
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(5f * d, 5f * d), 0f)
    }
    private val linkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAA00E5FF.toInt()
        strokeWidth = 1.8f * d
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(7f * d, 5f * d), 0f)
    }
    private val path = Path()

    fun setGuides(p: GameProfile, cx: Float?, cy: Float?, sx: Float?, sy: Float?) {
        profile = p
        snapCenterX = cx; snapCenterY = cy; snapSibX = sx; snapSibY = sy
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = (if (width > 0) width else sw).toFloat()
        val h = (if (height > 0) height else sh).toFloat()

        // Connectors
        for (t in profile.triggers) {
            val sx = t.normX * w; val sy = t.normY * h
            for (n in t.targets) {
                val ex = n.normX * w; val ey = n.normY * h
                path.reset(); path.moveTo(sx, sy); path.quadTo((sx + ex) / 2f, (sy + ey) / 2f - 22f * d, ex, ey)
                canvas.drawPath(path, linkPaint)
            }
        }

        // Magnetic centerlines (Cyan)
        snapCenterX?.let { canvas.drawLine(it, 0f, it, h, centerGuidePaint) }
        snapCenterY?.let { canvas.drawLine(0f, it, w, it, centerGuidePaint) }

        // Magnetic sibling X/Y lines (Dashed Magenta)
        snapSibX?.let { canvas.drawLine(it, 0f, it, h, sibGuidePaint) }
        snapSibY?.let { canvas.drawLine(0f, it, w, it, sibGuidePaint) }
    }
}
