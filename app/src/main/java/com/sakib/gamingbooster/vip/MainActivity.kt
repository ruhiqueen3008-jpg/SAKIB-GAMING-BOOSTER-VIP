package com.sakib.gamingbooster.vip

import android.content.pm.ActivityInfo
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sakib.gamingbooster.vip.ui.screens.GamesLauncherScreen
import com.sakib.gamingbooster.vip.ui.screens.SettingsDashboardScreen
import com.sakib.gamingbooster.vip.ui.theme.AppColors
import com.sakib.gamingbooster.vip.ui.theme.KeymapTheme
import com.sakib.gamingbooster.vip.ui.viewmodel.LauncherViewModel
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            // Apply sensorLandscape dynamically on compact phones; keep adaptive fullUser on tablets/foldables
            val cfg = LocalConfiguration.current
            LaunchedEffect(cfg.screenWidthDp, cfg.screenHeightDp) {
                val isCompact = minOf(cfg.screenWidthDp, cfg.screenHeightDp) < 600
                if (isCompact) {
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                }
            }
            KeymapTheme {
                AppRoot()
            }
        }
    }
}

@Composable
private fun AppRoot(vm: LauncherViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val games by vm.games.collectAsState()
    val profiles by vm.profiles.collectAsState()
    val shizuku by vm.shizuku.collectAsState()
    val permissions by vm.permissions.collectAsState()
    val device by vm.device.collectAsState()
    val apps by vm.apps.collectAsState()
    val scanning by vm.scanning.collectAsState()
    val overlayRunning by vm.overlayRunning.collectAsState()
    val toast by vm.toast.collectAsState()

    var tab by remember { mutableIntStateOf(0) }

    LaunchedEffect(toast) {
        toast?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show(); vm.clearToast() }
    }

    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) vm.refresh() }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(AppColors.Bg)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Sleek compact landscape side rail (ONLY Games & Settings — zero Account/VIP/Lottery bloat)
        Column(
            modifier = Modifier
                .width(78.dp)
                .fillMaxHeight()
                .background(AppColors.Surface)
                .padding(vertical = 16.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("VIP", color = AppColors.Cyan, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(6.dp))
            RailItem("Games", Icons.Rounded.SportsEsports, tab == 0) { tab = 0 }
            RailItem("Settings", Icons.Rounded.Settings, tab == 1) { tab = 1 }
        }

        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
            when (tab) {
                0 -> GamesLauncherScreen(
                    games = games,
                    profiles = profiles,
                    permissions = permissions,
                    shizuku = shizuku,
                    overlayRunning = overlayRunning,
                    apps = apps,
                    scanning = scanning,
                    onLoadApps = { vm.loadApps() },
                    onAddGame = { p, n -> vm.addGame(p, n) },
                    onRemoveGame = { vm.removeGame(it) },
                    onStartGame = { vm.startGame(it) },
                    onToggleOverlay = { vm.toggleStandaloneOverlay() },
                    onOpenSettings = { tab = 1 }
                )
                else -> SettingsDashboardScreen(
                    shizuku = shizuku,
                    permissions = permissions,
                    device = device,
                    onRefresh = { vm.refresh() },
                    onOpenShizuku = { vm.openShizukuApp() },
                    onGrantShizuku = { vm.grantShizukuPermission() },
                    onActivateShizuku = { vm.activateShizuku() },
                    onGrantOverlay = { vm.openOverlayPermission() },
                    onGrantBattery = { vm.openBatteryPermission() },
                    onResetAll = { vm.resetAllSettings() }
                )
            }
        }
    }
}

@Composable
private fun RailItem(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .size(width = 62.dp, height = 56.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) AppColors.Cyan.copy(alpha = 0.16f) else AppColors.Bg.copy(alpha = 0f))
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(icon, contentDescription = label, tint = if (selected) AppColors.Cyan else AppColors.TextSecondary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(2.dp))
        Text(label, fontSize = 10.sp, color = if (selected) AppColors.Cyan else AppColors.TextSecondary, fontWeight = FontWeight.SemiBold)
    }
}
