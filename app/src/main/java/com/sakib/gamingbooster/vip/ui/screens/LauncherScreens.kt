package com.sakib.gamingbooster.vip.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sakib.gamingbooster.vip.BuildConfig
import com.sakib.gamingbooster.vip.data.GameEntity
import com.sakib.gamingbooster.vip.data.GameProfileEntity
import com.sakib.gamingbooster.vip.data.LaunchableApp
import android.content.Intent
import android.os.Build
import com.sakib.gamingbooster.vip.diagnostics.CoordinateProbeActivity
import com.sakib.gamingbooster.vip.shizuku.ShizukuCapabilities
import com.sakib.gamingbooster.vip.ui.theme.AppColors
import com.sakib.gamingbooster.vip.ui.viewmodel.DeviceSnapshot
import com.sakib.gamingbooster.vip.ui.viewmodel.PermissionStatus

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GamesLauncherScreen(
    games: List<GameEntity>,
    profiles: List<GameProfileEntity>,
    permissions: PermissionStatus,
    shizuku: ShizukuCapabilities,
    overlayRunning: Boolean,
    apps: List<LaunchableApp>,
    scanning: Boolean,
    onLoadApps: () -> Unit,
    onAddGame: (String, String) -> Unit,
    onRemoveGame: (String) -> Unit,
    onStartGame: (GameEntity) -> Unit,
    onToggleOverlay: () -> Unit,
    onOpenSettings: () -> Unit
) {
    var showAddSheet by remember { mutableStateOf(false) }
    val savedSet = remember(profiles) { profiles.map { it.packageName }.toSet() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(AppColors.Bg)
            .padding(horizontal = 18.dp, vertical = 12.dp)
    ) {
        // Top Header Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Games", style = MaterialTheme.typography.headlineSmall)
                StatusPill(
                    text = if (shizuku.isReady) "Shizuku UID ${shizuku.uid}" else "Not Activated",
                    color = if (shizuku.isReady) AppColors.Green else AppColors.Amber,
                    onClick = onOpenSettings
                )
                if (!permissions.allGranted) {
                    StatusPill(text = "Permissions Needed", color = AppColors.Red, onClick = onOpenSettings)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = onToggleOverlay,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (overlayRunning) AppColors.Red.copy(alpha = 0.2f) else AppColors.Elevated,
                        contentColor = if (overlayRunning) AppColors.Red else AppColors.Cyan
                    ),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(if (overlayRunning) "Stop Overlay" else "Test Overlay", style = MaterialTheme.typography.labelLarge)
                }
                Button(
                    onClick = { showAddSheet = true; onLoadApps() },
                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.Cyan, contentColor = AppColors.CyanDark),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add Game", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        if (games.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(18.dp))
                    .background(AppColors.Surface)
                    .border(1.dp, AppColors.Border, RoundedCornerShape(18.dp)),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.SportsEsports, contentDescription = null, tint = AppColors.Cyan, modifier = Modifier.size(44.dp))
                    Spacer(Modifier.height(8.dp))
                    Text("No games in library", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text("Tap + Add Game to add installed games.", style = MaterialTheme.typography.bodyMedium)
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 230.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(games, key = { it.packageName }) { game ->
                    val hasProfile = savedSet.contains(game.packageName)
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(AppColors.Surface)
                            .border(1.dp, AppColors.Border, RoundedCornerShape(18.dp))
                            .padding(14.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PkgIcon(game.packageName, 46.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(game.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    text = if (hasProfile) "Profile saved" else "Default keymap",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (hasProfile) AppColors.Cyan else AppColors.TextSecondary
                                )
                            }
                            IconButton(onClick = { onRemoveGame(game.packageName) }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove", tint = AppColors.TextSecondary, modifier = Modifier.size(18.dp))
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = { onStartGame(game) },
                            colors = ButtonDefaults.buttonColors(containerColor = AppColors.Cyan, contentColor = AppColors.CyanDark),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Start Game", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
    }

    if (showAddSheet) {
        val added = remember(games) { games.map { it.packageName }.toSet() }
        var q by remember { mutableStateOf("") }
        val filtered = remember(apps, q) {
            if (q.isBlank()) apps else apps.filter {
                it.displayName.contains(q, true) || it.packageName.contains(q, true)
            }
        }
        ModalBottomSheet(
            onDismissRequest = { showAddSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = AppColors.Surface
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Add Game", style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = { showAddSheet = false }) { Icon(Icons.Rounded.Close, null, tint = AppColors.TextSecondary) }
                }
                OutlinedTextField(
                    value = q,
                    onValueChange = { q = it },
                    placeholder = { Text("Search apps...") },
                    leadingIcon = { Icon(Icons.Rounded.Search, null, tint = AppColors.Cyan) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                if (scanning) {
                    Text("Scanning installed apps...", style = MaterialTheme.typography.bodyMedium)
                } else {
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(filtered, key = { it.packageName }) { app ->
                            val isAdded = added.contains(app.packageName)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(AppColors.Elevated)
                                    .clickable { if (isAdded) onRemoveGame(app.packageName) else onAddGame(app.packageName, app.displayName) }
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                PkgIcon(app.packageName, 36.dp)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(app.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(app.packageName, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text(
                                    text = if (isAdded) "Added" else "+ Add",
                                    color = if (isAdded) AppColors.Green else AppColors.Cyan,
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsDashboardScreen(
    shizuku: ShizukuCapabilities,
    permissions: PermissionStatus,
    device: DeviceSnapshot,
    onRefresh: () -> Unit,
    onOpenShizuku: () -> Unit,
    onGrantShizuku: () -> Unit,
    onActivateShizuku: () -> Unit,
    onGrantOverlay: () -> Unit,
    onGrantBattery: () -> Unit,
    onResetAll: () -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(AppColors.Bg),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Settings", style = MaterialTheme.typography.headlineSmall)
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", tint = AppColors.Cyan)
                }
            }
        }

        // 3-Step Shizuku Activation Assistant + Capability Probes
        item {
            SectionCard(title = "Activation Assistant (Shizuku — No AccessibilityService)") {
                StepRow("1", "Start Shizuku Service", if (shizuku.isBinderAlive) "Running" else "Open Shizuku & start via Wireless Debugging", shizuku.isBinderAlive, if (shizuku.isBinderAlive) "DONE" else "GO", onOpenShizuku)
                Spacer(Modifier.height(8.dp))
                StepRow("2", "Grant Shizuku Permission", if (shizuku.isPermissionGranted) "Authorized" else "Allow shell-level input injection", shizuku.isPermissionGranted, if (shizuku.isPermissionGranted) "DONE" else "GRANT", onGrantShizuku)
                Spacer(Modifier.height(8.dp))
                StepRow("3", "Tap to Activate", if (shizuku.isServiceBound) "Active • UID ${shizuku.uid}" else "Bind InputManagerGlobal UserService", shizuku.isServiceBound, if (shizuku.isServiceBound) "ACTIVE" else "ACTIVATE", onActivateShizuku)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProbeChip("injectInputEvent", shizuku.canInjectEvents)
                    ProbeChip("SocketPair", shizuku.dataSocketConnected)
                    ProbeChip("EVIOCGRAB Vol", shizuku.canGrabEvdevVolume)
                    ProbeChip("/dev/uinput", shizuku.canAccessUinput)
                    ProbeChip("Touch Grab", shizuku.canGrabEvdevTouch)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Volume Mode: ${shizuku.volumeInterceptTier.label}  •  Emergency Ungrab: Hold Vol+ & Vol- for 2.5s",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.TextSecondary
                )
            }
        }

        // Minimal Permissions Management (ONLY 2 user special permissions)
        item {
            SectionCard(title = "Permissions Management (2 Required)") {
                PermRow("Overlay Window Permission", "SYSTEM_ALERT_WINDOW", permissions.overlayGranted, onGrantOverlay)
                Spacer(Modifier.height(8.dp))
                PermRow("Battery Optimization Exemption", "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", permissions.batteryIgnored, onGrantBattery)
            }
        }

        // Device Info + Reset All Settings
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionCard(title = "Device Info", modifier = Modifier.weight(1f)) {
                    InfoLine("Model", device.model)
                    InfoLine("System", device.androidVersion)
                    InfoLine("Resolution", device.resolution)
                    InfoLine("Memory", "${device.availRamMb} / ${device.totalRamMb} MB")
                    InfoLine("App Version", "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                }
                val probeCtx = LocalContext.current
                val oemGuide = remember {
                    val m = Build.MANUFACTURER.lowercase()
                    when {
                        m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") ->
                            "Xiaomi / HyperOS: Enable 'USB debugging (Security settings)' in Developer Options, reboot, set Battery to No Restrictions, and enable Background Autostart."
                        m.contains("oppo") || m.contains("oneplus") || m.contains("realme") ->
                            "ColorOS / OxygenOS: Enable 'Disable permission monitoring' (or 'Disable system optimization' on v16+) and 'Disable child process restrictions'."
                        m.contains("samsung") ->
                            "Samsung OneUI: Add this app & Shizuku to 'Never sleeping apps' and disable 'Block During Game' in Samsung Game Booster."
                        m.contains("vivo") || m.contains("iqoo") ->
                            "Vivo / OriginOS: Enable Autostart, High Background Power Consumption, and lock this app in Recents."
                        else ->
                            "Android 14–16: Keep Wireless Debugging active for Shizuku and keep this app exempt from Battery Optimization."
                    }
                }
                SectionCard(title = "OEM Guide, Probe & Reset", modifier = Modifier.weight(0.95f)) {
                    Text(oemGuide, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = { probeCtx.startActivity(Intent(probeCtx, CoordinateProbeActivity::class.java)) },
                        colors = ButtonDefaults.buttonColors(containerColor = AppColors.Cyan.copy(alpha = 0.18f), contentColor = AppColors.Cyan),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Launch Multi-Touch Probe", style = MaterialTheme.typography.labelLarge)
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = onResetAll,
                        colors = ButtonDefaults.buttonColors(containerColor = AppColors.Red.copy(alpha = 0.18f), contentColor = AppColors.Red),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Reset All Settings", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionCard(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(AppColors.Surface)
            .border(1.dp, AppColors.Border, RoundedCornerShape(18.dp))
            .padding(14.dp)
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = AppColors.Cyan)
        Spacer(Modifier.height(10.dp))
        content()
    }
}

@Composable
private fun StepRow(num: String, title: String, sub: String, done: Boolean, action: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AppColors.Elevated)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(if (done) AppColors.Green else AppColors.Indigo),
            contentAlignment = Alignment.Center
        ) {
            Text(if (done) "✓" else num, color = if (done) AppColors.CyanDark else Color.White, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(sub, style = MaterialTheme.typography.labelMedium)
        }
        Button(
            onClick = onClick,
            colors = ButtonDefaults.buttonColors(
                containerColor = if (done) AppColors.Green.copy(alpha = 0.2f) else AppColors.Cyan,
                contentColor = if (done) AppColors.Green else AppColors.CyanDark
            ),
            shape = RoundedCornerShape(10.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Text(action, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun PermRow(title: String, perm: String, granted: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AppColors.Elevated)
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.Security, null, tint = if (granted) AppColors.Green else AppColors.Amber)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(perm, style = MaterialTheme.typography.labelMedium)
        }
        Text(if (granted) "Granted" else "Grant", color = if (granted) AppColors.Green else AppColors.Cyan, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun ProbeChip(label: String, ok: Boolean) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (ok) AppColors.Green.copy(alpha = 0.14f) else AppColors.Elevated)
            .border(1.dp, if (ok) AppColors.Green.copy(alpha = 0.5f) else AppColors.Border, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.Bolt, null, tint = if (ok) AppColors.Green else AppColors.TextSecondary, modifier = Modifier.size(13.dp))
        Spacer(Modifier.width(3.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = if (ok) AppColors.Green else AppColors.TextSecondary)
    }
}

@Composable
private fun StatusPill(text: String, color: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(color.copy(alpha = 0.16f))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(text, color = color, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun InfoLine(k: String, v: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(k, style = MaterialTheme.typography.labelMedium)
        Text(v, style = MaterialTheme.typography.labelLarge, color = AppColors.TextPrimary)
    }
}

@Composable
private fun PkgIcon(pkg: String, size: Dp) {
    val ctx = LocalContext.current
    val bmp: ImageBitmap? = remember(pkg) {
        runCatching {
            val dr = ctx.packageManager.getApplicationIcon(pkg)
            val b = if (dr is BitmapDrawable && dr.bitmap != null) dr.bitmap
            else Bitmap.createBitmap(dr.intrinsicWidth.coerceAtLeast(96), dr.intrinsicHeight.coerceAtLeast(96), Bitmap.Config.ARGB_8888).also {
                val c = Canvas(it); dr.setBounds(0, 0, c.width, c.height); dr.draw(c)
            }
            b.asImageBitmap()
        }.getOrNull()
    }
    if (bmp != null) {
        Image(bmp, null, Modifier.size(size).clip(RoundedCornerShape(12.dp)))
    } else {
        Box(
            Modifier.size(size).clip(RoundedCornerShape(12.dp)).background(AppColors.IndigoSoft),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.SportsEsports, null, tint = AppColors.Cyan, modifier = Modifier.size(size * 0.55f))
        }
    }
}
