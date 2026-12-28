package com.macdroid.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.macdroid.MacDroidApplication
import com.macdroid.core.TransferItem
import com.macdroid.core.TransferStatus
import com.macdroid.networking.ConnectionState
import com.macdroid.networking.DiscoveredDevice
import com.macdroid.storage.DexoLinkSettings
import com.macdroid.storage.TrustStore
import com.macdroid.storage.TrustedDevice
import com.macdroid.streaming.PhoneShare

@Composable
fun HomeScreenContent(
    connectionState: ConnectionState,
    devices: List<DiscoveredDevice>,
    pairedDevice: TrustedDevice?,
    localDeviceName: String,
    lastPingLatency: Long?,
    activeTransfers: List<TransferItem>,
    onConnectPaired: () -> Unit,
    onDisconnect: () -> Unit,
    onUnpair: () -> Unit,
    onOpenManualIP: () -> Unit,
    onRequestPairing: () -> Unit,
    onOpenFilePicker: () -> Unit,
    onNavigateFiles: () -> Unit,
    onNavigateTransfers: () -> Unit,
    onNavigateSettings: () -> Unit,
    onOpenSettingsPage: (SettingsPage) -> Unit,
    onSendPing: () -> Unit,
    onOpenClipboardHistory: () -> Unit = {},
    isEnhancedClipboardEnabled: Boolean = false,
    onNavigateQR: () -> Unit = {},
    onConnect: (DiscoveredDevice) -> Unit = {},
    onRefreshDiscovery: () -> Unit = {},
    onOpenNotifications: () -> Unit = {},
    onRenameDevice: () -> Unit = {}
) {
    val context = LocalContext.current
    val connection = MacDroidApplication.connectionManager
    val settings = remember { DexoLinkSettings.getInstance(context) }
    val peers by connection.peers.collectAsState()
    val multiDevice by settings.multiPairedDevices.collectAsState()
    val trusted = remember(pairedDevice, peers, multiDevice) { TrustStore.getInstance(context).getTrustedDevices() }
    val online = peers.filter { it.authenticated }
    val connected = online.isNotEmpty()
    var mirroring by remember { mutableStateOf(PhoneShare.isMirroring) }
    var webcam by remember { mutableStateOf(PhoneShare.isWebcam) }
    // The Mac or a dropped connection can end a stream, so re-check when the connection changes.
    LaunchedEffect(peers) {
        mirroring = PhoneShare.isMirroring
        webcam = PhoneShare.isWebcam
    }

    val projectionManager = remember { context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager }
    val mirrorConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            settings.setScreenSharing(true)
            PhoneShare.startScreenMirror(context, result.resultCode, result.data!!)
            mirroring = true
        }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            settings.setCameraSharing(true)
            PhoneShare.startWebcam(context)
            webcam = true
        }
    }

    fun requireConnection(action: () -> Unit) {
        if (connected) action() else Toast.makeText(context, "Connect to your Mac first", Toast.LENGTH_SHORT).show()
    }

    val pairedNames = trusted.map { it.deviceName.lowercase() }.toSet()
    val nearby = devices.filter { d ->
        !pairedNames.contains(d.name.lowercase()) && trusted.none { it.deviceId == d.deviceId }
    }

    val pairedOrOnline = trusted.isNotEmpty() || connected
    val sidePadding = Modifier.padding(horizontal = 16.dp)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DexoThemeColors.background)
            .verticalScroll(rememberScrollState())
            .padding(top = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        Box(sidePadding) {
            LinkCard(
                state = connectionState,
                onlineNames = online.map { peer -> trusted.firstOrNull { it.deviceId == peer.deviceId }?.deviceName ?: peer.deviceName },
                latency = online.firstOrNull()?.latencyMs ?: lastPingLatency,
                paired = trusted.firstOrNull(),
                onConnect = onConnectPaired,
                onDisconnect = onDisconnect,
                onScanQr = onNavigateQR
            )
        }

        SetupCard(sidePadding)

        if (pairedOrOnline) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(sidePadding.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MainAction(DexoIcons.Upload, "Send files", "Photos, videos, any file", available = connected, filled = true) {
                        requireConnection(onOpenFilePicker)
                    }
                    MainAction(DexoIcons.DevicePc, "Remote Desktop", "See and control your Mac", available = connected, filled = false) {
                        requireConnection { context.startActivity(Intent(context, RemoteDesktopActivity::class.java)) }
                    }
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
                    Shortcut(DexoIcons.ClipboardSend, "Send clipboard", connected) {
                        requireConnection {
                            context.startActivity(Intent(context, ClipboardSyncActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }
                    Shortcut(DexoIcons.History, "History", true, onClick = onOpenClipboardHistory)
                    Shortcut(DexoIcons.MirrorScreen, if (mirroring) "Stop mirror" else "Mirror screen", connected, active = mirroring) {
                        if (mirroring) {
                            PhoneShare.stopScreenMirror(context); mirroring = false
                        } else requireConnection { mirrorConsent.launch(projectionManager.createScreenCaptureIntent()) }
                    }
                    Shortcut(DexoIcons.CategoryVideo, if (webcam) "Stop webcam" else "Webcam", connected, active = webcam) {
                        if (webcam) {
                            PhoneShare.stopWebcam(context); webcam = false
                        } else requireConnection {
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                                settings.setCameraSharing(true)
                                PhoneShare.startWebcam(context)
                                webcam = true
                            } else cameraPermission.launch(Manifest.permission.CAMERA)
                        }
                    }
                    Shortcut(DexoIcons.Message, "Notifications", true) { onOpenSettingsPage(SettingsPage.NOTIFICATIONS) }
                    Shortcut(DexoIcons.PhoneControl, "Phone control", true) { onOpenSettingsPage(SettingsPage.SCREEN) }
                }
            }
        }

        val running = activeTransfers.firstOrNull { it.state == TransferStatus.TRANSFERRING || it.state == TransferStatus.VERIFYING || it.state == TransferStatus.PAUSED }
        val lastClip = connection.clipboardManager.lastSyncedSnippet
        if (running != null || !lastClip.isNullOrBlank()) {
            Box(sidePadding) {
                SettingsSection("Activity") {
                    if (running != null) TransferRow(running, onNavigateTransfers)
                    if (!lastClip.isNullOrBlank()) {
                        PageRow("Last copied", lastClip.replace('\n', ' ').take(80), icon = DexoIcons.Clipboard, singleLine = true, onClick = onOpenClipboardHistory)
                    }
                }
            }
        }

        Box(sidePadding) {
            SettingsSection(
                if (pairedOrOnline) "Add another Mac" else "Macs nearby",
                note = if (pairedOrOnline) null else "Once your Mac is linked, you can send files, share your clipboard and control your Mac from here.",
                action = {
                    Text(
                        "Scan again",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = SettingsColors.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button, onClick = onRefreshDiscovery)
                            .padding(horizontal = 4.dp, vertical = 8.dp)
                    )
                }
            ) {
                nearby.forEach { device ->
                    PageRow(device.name, if (pairedOrOnline) "Nearby, ${device.host}" else device.host, icon = DexoIcons.DeviceMac, singleLine = true) {
                        PairButton(device.name) { onConnect(device) }
                    }
                }
                if (pairedOrOnline) {
                    PageRow("Scan QR code", "Shown in DexoLink on your Mac", icon = DexoIcons.QrCode, onClick = onNavigateQR)
                } else if (nearby.isEmpty()) {
                    PageRow("No Macs found yet", "Open DexoLink on your Mac, on the same Wi-Fi", icon = DexoIcons.DeviceMac)
                }
                PageRow("Connect by IP address", icon = DexoIcons.Globe, onClick = onOpenManualIP)
            }
        }
    }
}

/** The phone, the Mac and the state of the link between them. */
@Composable
private fun LinkCard(
    state: ConnectionState,
    onlineNames: List<String>,
    latency: Long?,
    paired: TrustedDevice?,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onScanQr: () -> Unit
) {
    val connected = onlineNames.isNotEmpty()
    val connecting = !connected && (state is ConnectionState.Connecting || state is ConnectionState.Pairing)
    val title = when {
        connected -> onlineNames.joinToString(", ")
        paired != null -> paired.deviceName
        else -> "Link your Mac"
    }
    val subtitle = when {
        connected -> "Connected and encrypted"
        state is ConnectionState.Pairing -> "Confirm the pairing code on both devices"
        connecting -> "Connecting…"
        state is ConnectionState.Failed -> state.reason
        paired != null -> "Not connected"
        else -> "Open DexoLink on your Mac, on the same Wi-Fi"
    }
    val dot = when {
        connected -> SettingsColors.online
        connecting -> SettingsColors.connecting
        else -> SettingsColors.offline
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(SettingsColors.hero)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            LinkEnd(DexoIcons.DevicePhone)
            LinkLine(HomeSummary.linkLabel(connected, connecting, paired != null, latency), connected, Modifier.weight(1f))
            LinkEnd(DexoIcons.DeviceMac)
        }
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
                Text(subtitle, fontSize = 14.sp, lineHeight = 20.sp, color = SettingsColors.heroSecondary, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                connected -> LinkButton("Disconnect", filled = false, onClick = onDisconnect)
                connecting -> LinkButton("Connecting…", filled = false, enabled = false) {}
                paired != null -> LinkButton("Connect", filled = true, onClick = onConnect)
                else -> LinkButton("Scan QR code", filled = true, onClick = onScanQr)
            }
            if (!connected && (connecting || paired != null)) LinkButton("Scan QR", filled = false, onClick = onScanQr)
        }
    }
}

@Composable
private fun LinkEnd(icon: ImageVector) {
    Box(Modifier.size(56.dp).clip(RoundedCornerShape(18.dp)).background(SettingsColors.heroInner), contentAlignment = Alignment.Center) {
        DexoIcon(icon, null, modifier = Modifier.size(28.dp), tint = Color.White)
    }
}

/** Solid green line while linked, dashed while not, with a label in the middle. */
@Composable
private fun LinkLine(label: String, connected: Boolean, modifier: Modifier) {
    val line = if (connected) SettingsColors.online else SettingsColors.brokenLink
    Box(
        modifier = modifier.drawBehind {
            drawLine(
                color = line,
                start = Offset(0f, size.height / 2),
                end = Offset(size.width, size.height / 2),
                strokeWidth = 2.dp.toPx(),
                pathEffect = if (connected) null else PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
            )
        },
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Bold,
            color = if (connected) Color(0xFF0B2A1B) else SettingsColors.heroSecondary,
            maxLines = 1,
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(if (connected) SettingsColors.online else SettingsColors.heroInner)
                .padding(horizontal = 10.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun RowScope.LinkButton(label: String, filled: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(14.dp))
            .background(if (filled) Color(0xFF0066FF) else SettingsColors.heroInner)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = if (enabled) Color.White else SettingsColors.heroSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** One of the two large actions. It stays tappable while offline, and then says what is missing. */
@Composable
private fun RowScope.MainAction(icon: ImageVector, title: String, subtitle: String, available: Boolean, filled: Boolean, onClick: () -> Unit) {
    val solid = filled && available
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .clip(shape)
            .background(if (solid) Color(0xFF0066FF) else DexoThemeColors.cardBackground)
            .border(1.dp, if (solid) Color(0xFF0066FF) else DexoThemeColors.border, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        DexoIcon(icon, null, modifier = Modifier.size(28.dp), tint = if (solid) Color.White else if (available) SettingsColors.accent else SettingsColors.chevron)
        Column {
            Text(title, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, color = if (solid) Color.White else if (available) DexoThemeColors.textPrimary else SettingsColors.secondary)
            Text(subtitle, fontSize = 13.sp, lineHeight = 18.sp, color = if (solid) Color(0xFFE6F0FF) else SettingsColors.secondary)
        }
    }
}

/** Icon and label in the row that scrolls sideways. */
@Composable
private fun Shortcut(icon: ImageVector, label: String, available: Boolean, active: Boolean = false, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .width(88.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            Modifier.size(56.dp).clip(RoundedCornerShape(18.dp)).background(
                if (active) Color(0xFF0066FF) else if (available) SettingsColors.tint else SettingsColors.disabledTint
            ),
            contentAlignment = Alignment.Center
        ) {
            DexoIcon(icon, null, modifier = Modifier.size(25.dp), tint = if (active) Color.White else if (available) SettingsColors.accent else SettingsColors.chevron)
        }
        Text(
            label,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium,
            color = if (available || active) DexoThemeColors.textPrimary else SettingsColors.secondary,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun PairButton(deviceName: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(SettingsColors.tint)
            .clickable(role = Role.Button, onClickLabel = "Pair $deviceName", onClick = onClick)
            .heightIn(min = 40.dp)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text("Pair", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = SettingsColors.tintText)
    }
}

@Composable
private fun TransferRow(item: TransferItem, onOpen: () -> Unit) {
    val progress = item.progress.coerceIn(0f, 1f)
    val status = when (item.state) {
        TransferStatus.PAUSED -> "Paused"
        TransferStatus.VERIFYING -> "Checking the file"
        else -> listOfNotNull(formatSpeed(item.speedBytesPerSec), HomeSummary.timeLeft(item.etaSeconds)).joinToString(", ")
    }
    Column(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onOpen).padding(start = 16.dp, end = 16.dp, top = 13.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            DexoIcon(if (item.isOutgoing) DexoIcons.ArrowUp else DexoIcons.ArrowDown, if (item.isOutgoing) "Sending" else "Receiving", modifier = Modifier.size(24.dp), tint = SettingsColors.accent)
            RowTexts(item.name, status, singleLine = true)
            Text("${(progress * 100).toInt()}%", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = DexoThemeColors.textPrimary)
        }
        Box(Modifier.fillMaxWidth().padding(start = 38.dp).height(6.dp).clip(CircleShape).background(DexoThemeColors.border)) {
            Box(Modifier.fillMaxWidth(progress).fillMaxHeight().clip(CircleShape).background(SettingsColors.fill))
        }
    }
}

/**
 * Shown only while something blocks notification mirroring or background clipboard sync:
 * the Standard edition can't do either, and the Full edition needs two system switches.
 */
@Composable
private fun SetupCard(modifier: Modifier) {
    val context = LocalContext.current
    var resumeTick by remember { mutableStateOf(0) }
    val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) resumeTick++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val full = remember { com.macdroid.Edition.isFull(context) }
    val notifOk = remember(resumeTick) { com.macdroid.service.DexoLinkNotificationListenerService.isNotificationAccessGranted(context) }
    val a11yOk = remember(resumeTick) { com.macdroid.service.DexoLinkAccessibilityService.isServiceRunning }
    if (full && notifOk && a11yOk) return
    var showRestrictedHelp by remember { mutableStateOf(false) }

    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(SettingsColors.warnBackground)
    ) {
        if (!full) {
            SetupRow("Get phone alerts and automatic clipboard with the Full edition", "How") { showRestrictedHelp = true }
        } else {
            if (!notifOk) {
                SetupRow("Allow notification access to see phone alerts on your Mac", "Turn on") {
                    com.macdroid.service.DexoLinkNotificationListenerService.openNotificationAccessSettings(context)
                }
            }
            if (!a11yOk) {
                SetupRow("Turn on DexoLink in Accessibility so copies in any app reach your Mac", "Turn on") {
                    openSystem(context, Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            }
            SetupRow("Switch greyed out? In App info, tap ⋮, then Allow restricted settings", "App info", warning = false) {
                openSystem(context, Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + context.packageName)))
            }
        }
    }

    if (showRestrictedHelp) {
        AlertDialog(
            onDismissRequest = { showRestrictedHelp = false },
            confirmButton = { TextButton(onClick = { showRestrictedHelp = false }) { Text("Got it") } },
            title = { Text("Install the Full edition") },
            text = {
                Text(
                    "1. On this phone: Settings › About phone › tap Build number 7 times, then Developer options › USB debugging on.\n" +
                    "2. Connect the phone to your Mac with a USB cable and allow the prompt.\n" +
                    "3. On the Mac, open the DexoLink disk image and double-click “Install Full Edition on Android”.\n\n" +
                    "It installs over this app (pairing is kept) and switches on notification and clipboard access for you. " +
                    "Play Protect only blocks the Full edition when it's downloaded in a browser, not when installed over USB."
                )
            }
        )
    }
}

@Composable
private fun SetupRow(text: String, action: String, warning: Boolean = true, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(start = 16.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (warning) DexoIcon(DexoIcons.Warning, null, modifier = Modifier.size(20.dp), tint = SettingsColors.warnStrong)
        else Spacer(Modifier.width(20.dp))
        Text(text, fontSize = 14.sp, lineHeight = 19.sp, color = SettingsColors.warnText, modifier = Modifier.weight(1f))
        Text(action, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = SettingsColors.warnStrong)
    }
}
