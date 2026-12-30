package com.sakib.gamingbooster.vip.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.sakib.gamingbooster.vip.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

enum class VolumeInterceptTier(val label: String) {
    NONE("Unavailable"),
    NATIVE_EVIOCGRAB("Native EVIOCGRAB + uinput (Silent)"),
    PASSIVE_GETEVENT("Passive getevent Fallback")
}

data class ShizukuCapabilities(
    val isShizukuInstalled: Boolean = false,
    val isBinderAlive: Boolean = false,
    val isPermissionGranted: Boolean = false,
    val isServiceBound: Boolean = false,
    val uid: Int = -1,
    val canInjectEvents: Boolean = false,
    val canAccessUinput: Boolean = false,
    val canReadEvdevVolume: Boolean = false,
    val canGrabEvdevVolume: Boolean = false,
    val canGrabEvdevTouch: Boolean = false,
    val dataSocketConnected: Boolean = false,
    val touchCompositorActive: Boolean = false,
    val volumeInterceptTier: VolumeInterceptTier = VolumeInterceptTier.NONE,
    val lastMessage: String = "Idle"
) {
    val isReady: Boolean get() = isBinderAlive && isPermissionGranted && isServiceBound
}

@Singleton
class ShizukuBridge @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        const val REQUEST_CODE_SHIZUKU = 9401
        const val SHIZUKU_MANAGER_PKG = "moe.shizuku.privileged.api"
        const val SHIZUKU_PACKAGE = SHIZUKU_MANAGER_PKG
    }

    private val initialized = AtomicBoolean(false)
    private val _status = MutableStateFlow(ShizukuCapabilities())
    val status: StateFlow<ShizukuCapabilities> = _status.asStateFlow()

    @Volatile private var bridge: IShizukuInputBridge? = null
    @Volatile private var volumeListener: ((keyCode: Int, isDown: Boolean) -> Unit)? = null
    @Volatile private var emergencyUngrabListener: (() -> Unit)? = null
    @Volatile private var foregroundListener: ((packageName: String) -> Unit)? = null

    @Volatile private var preferExclusiveVolumeGrab: Boolean = true
    @Volatile private var suppressVolUp: Boolean = true
    @Volatile private var suppressVolDown: Boolean = true
    @Volatile private var desiredTouchCompositor: Boolean = false
    @Volatile private var lastDispW: Int = 0
    @Volatile private var lastDispH: Int = 0
    @Volatile private var lastDispRot: Int = 1
    @Volatile private var lastDirectGuardZones: FloatArray = FloatArray(0)

    // Client-side SocketPair write descriptor
    private val socketLock = Any()
    @Volatile private var localWritePfd: ParcelFileDescriptor? = null
    @Volatile private var localWriteStream: OutputStream? = null

    // Process token registered with UserService via linkToDeath for crash recovery
    private val clientDeathToken = Binder()

    private val volumeCallbackStub = object : IVolumeKeyCallback.Stub() {
        override fun onVolumeKeyEvent(keyCode: Int, isDown: Boolean) {
            volumeListener?.invoke(keyCode, isDown)
        }

        override fun onEmergencyUngrab() {
            _status.value = _status.value.copy(
                volumeInterceptTier = VolumeInterceptTier.NONE,
                lastMessage = "Emergency ungrab chord released volume keys"
            )
            emergencyUngrabListener?.invoke()
        }
    }

    private val foregroundCallbackStub = object : IForegroundAppCallback.Stub() {
        override fun onForegroundPackageChanged(packageName: String?) {
            if (!packageName.isNullOrBlank()) {
                foregroundListener?.invoke(packageName)
            }
        }
    }

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShizukuInputUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("input_bridge")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service == null || !service.pingBinder()) {
                _status.value = _status.value.copy(
                    isServiceBound = false,
                    lastMessage = "Shizuku binder disconnected during connect"
                )
                return
            }
            val remote = IShizukuInputBridge.Stub.asInterface(service)
            bridge = remote

            runCatching { remote.registerClientToken(clientDeathToken) }
            val socketOk = establishDataSocketPair(remote)

            val uidVal = runCatching { remote.uid }.getOrDefault(-1)
            val inject = runCatching { remote.canInjectEvents() }.getOrDefault(false)
            val uinput = runCatching { remote.canAccessUinput() }.getOrDefault(false)
            val evdevVol = runCatching { remote.canReadEvdevVolume() }.getOrDefault(false)
            val grabVol = runCatching { remote.canGrabEvdevVolume() }.getOrDefault(false)
            val grabTouch = runCatching { remote.canGrabEvdevTouch() }.getOrDefault(false)

            _status.value = _status.value.copy(
                isServiceBound = true,
                uid = uidVal,
                canInjectEvents = inject,
                canAccessUinput = uinput,
                canReadEvdevVolume = evdevVol,
                canGrabEvdevVolume = grabVol,
                canGrabEvdevTouch = grabTouch,
                dataSocketConnected = socketOk,
                lastMessage = "UserService active (UID $uidVal, SocketPair=${if (socketOk) "ON" else "Binder"})"
            )

            if (volumeListener != null) {
                attachVolumeMonitorInternal(remote)
            }
            if (foregroundListener != null) {
                runCatching { remote.startForegroundMonitor(foregroundCallbackStub) }
            }
            if (lastDispW > 0 && lastDispH > 0) {
                runCatching { remote.setDisplayGeometry(lastDispW, lastDispH, lastDispRot) }
            }
            if (lastDirectGuardZones.isNotEmpty()) {
                runCatching { remote.setDirectGuardZones(lastDirectGuardZones) }
            }
            if (desiredTouchCompositor) {
                val active = runCatching { remote.startTouchCompositor() }.getOrDefault(false)
                _status.value = _status.value.copy(touchCompositorActive = active)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bridge = null
            closeLocalSocket()
            _status.value = _status.value.copy(
                isServiceBound = false,
                uid = -1,
                dataSocketConnected = false,
                volumeInterceptTier = VolumeInterceptTier.NONE,
                lastMessage = "UserService disconnected"
            )
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshStatus()
        if (hasShizukuPermission()) {
            bindService()
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        bridge = null
        closeLocalSocket()
        _status.value = _status.value.copy(
            isBinderAlive = false,
            isServiceBound = false,
            uid = -1,
            dataSocketConnected = false,
            volumeInterceptTier = VolumeInterceptTier.NONE,
            lastMessage = "Shizuku service stopped"
        )
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQUEST_CODE_SHIZUKU) {
                val granted = grantResult == PackageManager.PERMISSION_GRANTED
                refreshStatus()
                if (granted) {
                    bindService()
                }
            }
        }

    fun initialize() {
        if (!initialized.compareAndSet(false, true)) {
            refreshStatus()
            return
        }
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)
        refreshStatus()
    }

    private fun establishDataSocketPair(remote: IShizukuInputBridge): Boolean {
        closeLocalSocket()
        return runCatching {
            val pair = ParcelFileDescriptor.createSocketPair()
            val localEnd = pair[0]
            val remoteEnd = pair[1]
            val ok = remote.attachDataSocket(remoteEnd)
            runCatching { remoteEnd.close() }
            if (ok) {
                synchronized(socketLock) {
                    localWritePfd = localEnd
                    localWriteStream = ParcelFileDescriptor.AutoCloseOutputStream(localEnd)
                }
                true
            } else {
                runCatching { localEnd.close() }
                false
            }
        }.getOrDefault(false)
    }

    private fun closeLocalSocket() {
        synchronized(socketLock) {
            runCatching { localWriteStream?.close() }
            runCatching { localWritePfd?.close() }
            localWriteStream = null
            localWritePfd = null
        }
    }

    private fun sendSocketFrame(bytes: ByteArray): Boolean {
        synchronized(socketLock) {
            val os = localWriteStream ?: return false
            return runCatching {
                os.write(bytes)
                os.flush()
                true
            }.getOrElse {
                closeLocalSocket()
                _status.value = _status.value.copy(dataSocketConnected = false)
                false
            }
        }
    }

    fun isShizukuInstalled(): Boolean = runCatching {
        context.packageManager.getPackageInfo(SHIZUKU_MANAGER_PKG, 0)
        true
    }.getOrDefault(false)

    fun hasShizukuPermission(): Boolean = runCatching {
        Shizuku.pingBinder() &&
            !Shizuku.isPreV11() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun refreshStatus() {
        val installed = isShizukuInstalled()
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val granted = if (alive) hasShizukuPermission() else false
        _status.value = _status.value.copy(
            isShizukuInstalled = installed,
            isBinderAlive = alive,
            isPermissionGranted = granted,
            lastMessage = when {
                !installed -> "Shizuku app not installed"
                !alive -> "Start Shizuku via Wireless Debugging"
                !granted -> "Grant Shizuku permission"
                _status.value.isServiceBound -> _status.value.lastMessage
                else -> "Tap to Activate Shizuku Input Engine"
            }
        )
    }

    fun requestPermission() {
        runCatching {
            if (Shizuku.pingBinder() && !Shizuku.isPreV11()) {
                if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                    refreshStatus()
                    bindService()
                } else {
                    Shizuku.requestPermission(REQUEST_CODE_SHIZUKU)
                }
            }
        }
    }

    fun bindService() {
        if (!hasShizukuPermission()) {
            refreshStatus()
            return
        }
        runCatching {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        }.onFailure { e ->
            _status.value = _status.value.copy(lastMessage = "Bind failed: ${e.message}")
        }
    }

    fun unbindService() {
        runCatching { bridge?.stopVolumeKeyMonitor() }
        runCatching { bridge?.stopTouchCompositor() }
        runCatching { bridge?.stopForegroundMonitor() }
        runCatching { bridge?.cancelAllPointers() }
        closeLocalSocket()
        runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, true) }
        bridge = null
        _status.value = _status.value.copy(
            isServiceBound = false,
            uid = -1,
            dataSocketConnected = false,
            volumeInterceptTier = VolumeInterceptTier.NONE
        )
    }

    fun injectTouchEvent(
        pointerId: Int,
        action: Int,
        x: Float,
        y: Float,
        downTimeMs: Long,
        eventTimeMs: Long
    ): Boolean {
        val frame = SocketProtocol.encode(SocketProtocol.OP_TOUCH_EVENT, pointerId, action, x, y, downTimeMs)
        if (sendSocketFrame(frame)) return true
        return runCatching {
            bridge?.injectTouchEvent(pointerId, action, x, y, downTimeMs, eventTimeMs) ?: false
        }.getOrDefault(false)
    }

    fun injectTap(x: Float, y: Float, durationMs: Int): Boolean {
        val frame = SocketProtocol.encode(SocketProtocol.OP_TAP, 10, durationMs, x, y, 0L)
        if (sendSocketFrame(frame)) return true
        return runCatching {
            bridge?.injectTap(x, y, durationMs) ?: false
        }.getOrDefault(false)
    }

    fun cancelAllPointers() {
        val frame = SocketProtocol.encode(SocketProtocol.OP_CANCEL_ALL, 0, 0, 0f, 0f, 0L)
        if (!sendSocketFrame(frame)) {
            runCatching { bridge?.cancelAllPointers() }
        }
    }

    fun setVolumeKeyListener(
        preferExclusiveGrab: Boolean = true,
        suppressVolUp: Boolean = true,
        suppressVolDown: Boolean = true,
        onEmergencyUngrab: (() -> Unit)? = null,
        listener: ((keyCode: Int, isDown: Boolean) -> Unit)?
    ) {
        this.preferExclusiveVolumeGrab = preferExclusiveGrab
        this.suppressVolUp = suppressVolUp
        this.suppressVolDown = suppressVolDown
        this.emergencyUngrabListener = onEmergencyUngrab
        this.volumeListener = listener
        val remote = bridge ?: return
        if (listener != null) {
            attachVolumeMonitorInternal(remote)
        } else {
            runCatching { remote.stopVolumeKeyMonitor() }
            _status.value = _status.value.copy(volumeInterceptTier = VolumeInterceptTier.NONE)
        }
    }

    fun updateVolumeSuppression(suppressVolUp: Boolean, suppressVolDown: Boolean) {
        this.suppressVolUp = suppressVolUp
        this.suppressVolDown = suppressVolDown
        runCatching { bridge?.updateVolumeSuppression(suppressVolUp, suppressVolDown) }
    }

    private fun attachVolumeMonitorInternal(remote: IShizukuInputBridge) {
        val mode = runCatching {
            remote.startVolumeKeyMonitor(
                volumeCallbackStub,
                preferExclusiveVolumeGrab,
                suppressVolUp,
                suppressVolDown
            )
        }.getOrDefault(ShizukuInputUserService.VOLUME_MODE_NONE)

        val tier = when (mode) {
            ShizukuInputUserService.VOLUME_MODE_NATIVE_EVIOCGRAB -> VolumeInterceptTier.NATIVE_EVIOCGRAB
            ShizukuInputUserService.VOLUME_MODE_PASSIVE_GETEVENT -> VolumeInterceptTier.PASSIVE_GETEVENT
            else -> VolumeInterceptTier.NONE
        }
        _status.value = _status.value.copy(volumeInterceptTier = tier)
    }

    fun getPhysicalTouchTravelPx(): Float =
        runCatching { bridge?.physicalTouchTravelPx ?: 0f }.getOrDefault(0f)

    fun setDirectGuardZones(packedZones: FloatArray) {
        lastDirectGuardZones = packedZones
        runCatching { bridge?.setDirectGuardZones(packedZones) }
    }

    fun updateGyroRotationDegrees(cumulativeDeg: Float) {
        runCatching { bridge?.setGyroRotationDegrees(cumulativeDeg) }
    }

    fun updateDisplayGeometry(width: Int, height: Int, rotation: Int) {
        if (width <= 0 || height <= 0) return
        if (width == lastDispW && height == lastDispH && rotation == lastDispRot) return
        lastDispW = width
        lastDispH = height
        lastDispRot = rotation
        runCatching { bridge?.setDisplayGeometry(width, height, rotation) }
    }

    fun setTouchCompositorEnabled(enabled: Boolean): Boolean {
        desiredTouchCompositor = enabled
        val remote = bridge ?: return false
        val active = if (enabled) {
            runCatching { remote.startTouchCompositor() }.getOrDefault(false)
        } else {
            runCatching { remote.stopTouchCompositor() }
            false
        }
        _status.value = _status.value.copy(touchCompositorActive = active)
        return active
    }

    fun setForegroundAppListener(listener: ((packageName: String) -> Unit)?) {
        foregroundListener = listener
        val remote = bridge ?: return
        if (listener != null) {
            runCatching { remote.startForegroundMonitor(foregroundCallbackStub) }
        } else {
            runCatching { remote.stopForegroundMonitor() }
        }
    }
}
