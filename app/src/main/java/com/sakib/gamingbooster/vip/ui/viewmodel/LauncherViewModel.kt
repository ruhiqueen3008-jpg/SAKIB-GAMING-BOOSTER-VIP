package com.sakib.gamingbooster.vip.ui.viewmodel

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sakib.gamingbooster.vip.data.GameEntity
import com.sakib.gamingbooster.vip.data.GameProfileEntity
import com.sakib.gamingbooster.vip.data.GameRepository
import com.sakib.gamingbooster.vip.data.LaunchableApp
import com.sakib.gamingbooster.vip.data.PreferencesRepository
import com.sakib.gamingbooster.vip.overlay.OverlayService
import com.sakib.gamingbooster.vip.shizuku.ShizukuBridge
import com.sakib.gamingbooster.vip.shizuku.ShizukuCapabilities
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PermissionStatus(
    val overlayGranted: Boolean = false,
    val batteryIgnored: Boolean = false
) {
    val allGranted: Boolean get() = overlayGranted && batteryIgnored
}

data class DeviceSnapshot(
    val model: String = "",
    val androidVersion: String = "",
    val resolution: String = "",
    val totalRamMb: Long = 0L,
    val availRamMb: Long = 0L
)

@HiltViewModel
class LauncherViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val gameRepo: GameRepository,
    private val prefsRepo: PreferencesRepository,
    val shizukuBridge: ShizukuBridge
) : ViewModel() {

    val games: StateFlow<List<GameEntity>> = gameRepo.observeGames()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val profiles: StateFlow<List<GameProfileEntity>> = gameRepo.observeAllProfiles()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val shizuku: StateFlow<ShizukuCapabilities> = shizukuBridge.status
    val overlayRunning: StateFlow<Boolean> = OverlayService.isRunning

    private val _permissions = MutableStateFlow(readPermissions())
    val permissions: StateFlow<PermissionStatus> = _permissions.asStateFlow()

    private val _device = MutableStateFlow(readDevice())
    val device: StateFlow<DeviceSnapshot> = _device.asStateFlow()

    private val _apps = MutableStateFlow<List<LaunchableApp>>(emptyList())
    val apps: StateFlow<List<LaunchableApp>> = _apps.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    init {
        viewModelScope.launch { gameRepo.syncDetectedGames() }
    }

    fun clearToast() { _toast.value = null }

    fun refresh() {
        _permissions.value = readPermissions()
        _device.value = readDevice()
        shizukuBridge.refreshStatus()
    }

    fun loadApps() {
        viewModelScope.launch {
            _scanning.value = true
            _apps.value = gameRepo.scanLaunchableApps()
            _scanning.value = false
        }
    }

    fun addGame(pkg: String, name: String) {
        viewModelScope.launch {
            gameRepo.addGame(pkg, name)
            _toast.value = "$name added"
        }
    }

    fun removeGame(pkg: String) {
        viewModelScope.launch {
            gameRepo.removeGame(pkg)
            _toast.value = "Removed"
        }
    }

    fun openOverlayPermission() {
        val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(i) }
    }

    fun openBatteryPermission() {
        val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(i) }
    }

    fun openShizukuApp() {
        val launch = context.packageManager.getLaunchIntentForPackage(ShizukuBridge.SHIZUKU_PACKAGE)
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
        } else {
            val market = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${ShizukuBridge.SHIZUKU_PACKAGE}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(market) }
            _toast.value = "Install Shizuku app first"
        }
    }

    fun grantShizukuPermission() {
        shizukuBridge.refreshStatus()
        if (!shizukuBridge.status.value.isBinderAlive) {
            _toast.value = "Start Shizuku service first"
            return
        }
        shizukuBridge.requestPermission()
    }

    fun activateShizuku() {
        shizukuBridge.refreshStatus()
        val s = shizukuBridge.status.value
        when {
            !s.isBinderAlive -> _toast.value = "Shizuku service is not running"
            !s.isPermissionGranted -> {
                shizukuBridge.requestPermission()
                _toast.value = "Grant Shizuku permission first"
            }
            else -> {
                shizukuBridge.bindService()
                _toast.value = "Binding Shizuku UserService..."
            }
        }
    }

    fun startGame(game: GameEntity) {
        viewModelScope.launch {
            if (Settings.canDrawOverlays(context)) {
                val svc = Intent(context, OverlayService::class.java).apply {
                    action = OverlayService.ACTION_START
                    putExtra(OverlayService.EXTRA_PKG, game.packageName)
                    putExtra(OverlayService.EXTRA_NAME, game.displayName)
                }
                ContextCompat.startForegroundService(context, svc)
            } else {
                _toast.value = "Grant Overlay permission to show floating menu"
            }
            gameRepo.recordLaunch(game.packageName)
            val launch = context.packageManager.getLaunchIntentForPackage(game.packageName)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(launch) }
                    .onFailure { _toast.value = "Could not launch ${game.displayName}" }
            } else {
                _toast.value = "${game.displayName} is not installed"
            }
        }
    }

    fun toggleStandaloneOverlay() {
        if (overlayRunning.value) {
            context.startService(Intent(context, OverlayService::class.java).apply { action = OverlayService.ACTION_STOP })
            _toast.value = "Overlay stopped"
        } else {
            if (!Settings.canDrawOverlays(context)) {
                openOverlayPermission()
                _toast.value = "Grant Overlay permission first"
                return
            }
            val first = games.value.firstOrNull()
            val svc = Intent(context, OverlayService::class.java).apply {
                action = OverlayService.ACTION_START
                putExtra(OverlayService.EXTRA_PKG, first?.packageName ?: "default.game")
                putExtra(OverlayService.EXTRA_NAME, first?.displayName ?: "Keymap")
            }
            ContextCompat.startForegroundService(context, svc)
            _toast.value = "Edge pill overlay started"
        }
    }

    fun resetAllSettings() {
        viewModelScope.launch {
            context.startService(Intent(context, OverlayService::class.java).apply { action = OverlayService.ACTION_STOP })
            prefsRepo.resetAll()
            gameRepo.clearAllProfiles()
            _toast.value = "All settings and profiles reset"
        }
    }

    private fun readPermissions(): PermissionStatus {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return PermissionStatus(
            overlayGranted = Settings.canDrawOverlays(context),
            batteryIgnored = pm.isIgnoringBatteryOptimizations(context.packageName)
        )
    }

    private fun readDevice(): DeviceSnapshot {
        val dm = context.resources.displayMetrics
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return DeviceSnapshot(
            model = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            androidVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            resolution = "${dm.widthPixels} × ${dm.heightPixels}",
            totalRamMb = mi.totalMem / (1024L * 1024L),
            availRamMb = mi.availMem / (1024L * 1024L)
        )
    }
}
