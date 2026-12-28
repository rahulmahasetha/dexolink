package com.macdroid.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import com.macdroid.DexoBuildConfig
import com.macdroid.Edition
import com.macdroid.MacDroidApplication
import com.macdroid.core.ClipboardSyncMode
import com.macdroid.core.UpdateStatus
import com.macdroid.networking.TlsIdentity
import com.macdroid.service.DexoLinkAccessibilityService
import com.macdroid.service.DexoLinkNotificationListenerService
import com.macdroid.storage.AppThemeMode
import com.macdroid.storage.DexoLinkSettings
import com.macdroid.storage.TrustStore
import com.macdroid.storage.TrustedDevice
import com.macdroid.streaming.ScreenStreamManager
import kotlinx.coroutines.launch

/**
 * Settings: a home screen with one row per category, and a page behind each row.
 * [page] is held by the caller so that system Back can return to the Settings home.
 */
@Composable
fun SettingsTabContent(
    page: SettingsPage?,
    onOpenPage: (SettingsPage) -> Unit,
    onBack: () -> Unit,
    pairedDevice: TrustedDevice?,
    localDeviceName: String,
    syncMode: ClipboardSyncMode,
    onSetDiscovery: (Boolean) -> Unit,
    onModeSelected: (ClipboardSyncMode) -> Unit,
    onConnectPaired: () -> Unit,
    onUnpairDevice: (TrustedDevice) -> Unit,
    onOpenRenameLocal: () -> Unit,
    onOpenRenamePaired: (TrustedDevice) -> Unit,
    renameCount: Int,
    onScanQr: () -> Unit,
    onOpenManualIP: () -> Unit,
    onShowSecurity: () -> Unit,
    onSendPing: () -> Unit,
    onOpenClipboardHistory: () -> Unit,
    isEnhancedClipboardEnabled: Boolean,
    onToggleEnhancedClipboard: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val settings = remember { DexoLinkSettings.getInstance(context) }
    val connection = MacDroidApplication.connectionManager
    val scope = rememberCoroutineScope()

    val theme by settings.appThemeMode.collectAsState()
    val notifications by settings.notificationsEnabled.collectAsState()
    val deviceNotifications by settings.deviceNotificationsEnabled.collectAsState()
    val quickShare by settings.quickFileSharing.collectAsState()
    val autoAccept by settings.autoAcceptPaired.collectAsState()
    val largeFiles by settings.largeFilesSync.collectAsState()
    val multiDevice by settings.multiPairedDevices.collectAsState()
    val cameraSharing by settings.cameraSharing.collectAsState()
    val screenSharing by settings.screenSharing.collectAsState()
    val remoteControl by settings.desktopMode.collectAsState()
    val autoDiscovery by settings.autoDeviceDiscovery.collectAsState()
    val peers by connection.peers.collectAsState()
    val continuity = remember { com.macdroid.continuity.ContinuityManager.getInstance(context) }
    val continuityOn by continuity.isContinuityEnabled.collectAsState()
    val updates = remember { com.macdroid.core.UpdateManager.getInstance(context) }
    val updateStatus by updates.status.collectAsState()

    // Bumped after an unpair, which can change the stored list without a connection event.
    var trustTick by remember { mutableStateOf(0) }

    // Permission states change in system settings, so re-read them whenever we come back.
    var resumeTick by remember { mutableStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) resumeTick++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val hasA11yEdition = remember { Edition.hasAccessibilitySync(context) }
    val canForward = remember { Edition.hasNotificationForwarding(context) }
    val a11yOn = remember(resumeTick) { DexoLinkAccessibilityService.isServiceRunning }
    val notifAccess = remember(resumeTick) { DexoLinkNotificationListenerService.isNotificationAccessGranted(context) }
    val batteryFree = remember(resumeTick) {
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(context.packageName)
    }
    val trusted = remember(pairedDevice, multiDevice, peers, trustTick, renameCount) { TrustStore.getInstance(context).getTrustedDevices() }
    val online = trusted.filter { device -> peers.any { it.authenticated && it.deviceId == device.deviceId } }
    val fingerprint = remember { TlsIdentity.localFingerprint(context).take(24).chunked(4).joinToString(" ").uppercase() }

    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        settings.setCameraSharing(granted)
        if (!granted) Toast.makeText(context, "Camera access is needed to use the phone as a webcam", Toast.LENGTH_LONG).show()
    }
    val projectionManager = remember { context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager }
    val screenConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            ScreenStreamManager.getInstance(context).setProjectionPermission(result.resultCode, result.data)
            settings.setScreenSharing(true)
        } else {
            settings.setScreenSharing(false)
        }
    }

    val homeScroll = rememberScrollState()

    if (page == null) {
        SettingsBody(homeScroll, topPadding = 20.dp, bottomPadding = 24.dp, spacing = 16.dp) {
            Text(
                "Settings",
                fontSize = 28.sp,
                lineHeight = 34.sp,
                fontWeight = FontWeight.Bold,
                color = DexoThemeColors.textPrimary,
                modifier = Modifier.padding(horizontal = 4.dp).semantics { heading() }
            )
            ThisPhoneCard(
                name = localDeviceName,
                status = SettingsSummary.connection(trusted.size, online.map { it.deviceName }),
                connected = online.isNotEmpty(),
                onRename = onOpenRenameLocal
            )
            if (!batteryFree) BatteryWarning { onOpenPage(SettingsPage.GENERAL) }
            SettingsCard {
                CategoryRow(DexoIcons.DeviceMac, SettingsPage.DEVICES, SettingsSummary.devices(trusted.size, online.size), onOpen = onOpenPage)
                CategoryRow(DexoIcons.Clipboard, SettingsPage.CLIPBOARD, SettingsSummary.clipboard(syncMode, hasA11yEdition && a11yOn), onOpen = onOpenPage)
                CategoryRow(DexoIcons.Folder, SettingsPage.FILES, SettingsSummary.files(quickShare, autoAccept), onOpen = onOpenPage)
                CategoryRow(DexoIcons.Message, SettingsPage.NOTIFICATIONS, SettingsSummary.notifications(deviceNotifications, canForward, notifAccess), onOpen = onOpenPage)
                CategoryRow(DexoIcons.DevicePc, SettingsPage.SCREEN, SettingsSummary.screen(screenSharing, remoteControl && hasA11yEdition && a11yOn, cameraSharing), onOpen = onOpenPage)
            }
            SettingsCard {
                CategoryRow(DexoIcons.Sliders, SettingsPage.GENERAL, "Theme, background sync, continuity", quiet = true, onOpen = onOpenPage)
                CategoryRow(DexoIcons.Shield, SettingsPage.ABOUT, "Encryption, version ${DexoBuildConfig.VERSION_NAME}, updates", quiet = true, onOpen = onOpenPage)
            }
        }
        return
    }

    Column(Modifier.fillMaxSize().background(DexoThemeColors.background)) {
        SettingsPageHeader(page.title, onBack)
        // Each page starts at the top, whatever the last one was scrolled to.
        val pageScroll = key(page) { rememberScrollState() }
        SettingsBody(pageScroll, topPadding = 8.dp, bottomPadding = 24.dp, spacing = 20.dp) {
            when (page) {
                SettingsPage.DEVICES -> {
                    SettingsSection("Paired Macs") {
                        if (trusted.isEmpty()) {
                            PageRow("No paired Macs", "Open DexoLink on your Mac, then scan its QR code")
                        }
                        trusted.forEach { device ->
                            PairedMac(
                                device = device,
                                connected = device in online,
                                latencyMs = peers.firstOrNull { it.deviceId == device.deviceId }?.latencyMs,
                                onConnect = {
                                    if (!connection.connectDevice(device.deviceId)) {
                                        if (device.deviceId == pairedDevice?.deviceId) onConnectPaired()
                                        else connection.connectKnownDevices(userInitiated = true)
                                    }
                                },
                                onDisconnect = { connection.disconnectDevice(device.deviceId) },
                                onRename = { onOpenRenamePaired(device) },
                                onUnpair = {
                                    onUnpairDevice(device)
                                    trustTick++
                                }
                            )
                        }
                    }
                    SettingsSection("Add a Mac") {
                        PageRow("Scan QR code", "Shown in DexoLink on your Mac", onClick = onScanQr)
                        PageRow("Connect by IP address", onClick = onOpenManualIP)
                    }
                    SettingsSection("Connection") {
                        SwitchRow("Discover nearby devices", "Look for Macs on this Wi-Fi network", autoDiscovery, onChange = onSetDiscovery)
                        SwitchRow("Multiple paired devices", "Stay connected to more than one Mac", multiDevice) { settings.setMultiPairedDevices(it) }
                        PageRow("Test connection", "Check how fast your Mac responds", onClick = {
                            if (connection.isConnected()) onSendPing()
                            else Toast.makeText(context, "Connect to your Mac first", Toast.LENGTH_SHORT).show()
                        })
                    }
                }

                SettingsPage.CLIPBOARD -> {
                    SettingsSection("Sync direction") {
                        Column(Modifier.selectableGroup()) {
                            listOf(
                                ClipboardSyncMode.TWO_WAY to "Copy on either device",
                                ClipboardSyncMode.ANDROID_TO_MAC to "Mac copies stay on the Mac",
                                ClipboardSyncMode.MAC_TO_ANDROID to "Phone copies stay on the phone",
                                ClipboardSyncMode.DISABLED to "Pause clipboard sync"
                            ).forEach { (mode, detail) ->
                                RadioRow(SettingsSummary.clipboardTitle(mode), detail, syncMode == mode) { onModeSelected(mode) }
                            }
                        }
                    }
                    SettingsSection("Options") {
                        if (hasA11yEdition) {
                            PageRow(
                                "Sync from other apps", "Uses Accessibility access",
                                onClick = { openSystem(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                            ) { if (a11yOn) Badge("On", BadgeTone.GOOD) else Badge("Set up", BadgeTone.WARN) }
                        } else {
                            PageRow("Sync from other apps", "Needs the Full edition. Here, copies sync while DexoLink is open or from the notification's Sync button.")
                        }
                        SwitchRow("Enhanced clipboard", "Keeps formatting and removes hidden characters", isEnhancedClipboardEnabled, onChange = onToggleEnhancedClipboard)
                        PageRow("Clipboard history", "See or clear your last 50 copies", onClick = onOpenClipboardHistory)
                    }
                }

                SettingsPage.FILES -> SettingsSection(note = "Received files are saved in Downloads/DexoLink.") {
                    SwitchRow("Receive files", "Let paired Macs send files to this phone", quickShare) { settings.setQuickFileSharing(it) }
                    SwitchRow("Accept automatically", "Skip the confirmation for paired Macs", autoAccept) { settings.setAutoAcceptPaired(it) }
                    SwitchRow("Large files", "Allow transfers up to 10 GB", largeFiles) { settings.setLargeFilesSync(it) }
                }

                SettingsPage.NOTIFICATIONS -> {
                    SettingsSection("On this phone") {
                        SwitchRow("DexoLink alerts", "Transfers, pairing and connection", notifications) { settings.setNotificationsEnabled(it) }
                    }
                    SettingsSection("Between devices") {
                        SwitchRow(
                            "Share notifications",
                            if (canForward) "Phone alerts on your Mac, and Mac alerts here" else "Mac alerts here. Sending phone alerts needs the Full edition.",
                            deviceNotifications
                        ) { enabled ->
                            settings.setDeviceNotificationsEnabled(enabled)
                            if (enabled && canForward && !notifAccess) DexoLinkNotificationListenerService.openNotificationAccessSettings(context)
                        }
                        if (canForward && deviceNotifications) {
                            PageRow(
                                "Notification access", "Android permission",
                                onClick = { DexoLinkNotificationListenerService.openNotificationAccessSettings(context) }
                            ) { if (notifAccess) Badge("Allowed", BadgeTone.GOOD) else Badge("Needed", BadgeTone.WARN) }
                        }
                    }
                }

                SettingsPage.SCREEN -> {
                    RemoteDesktopCard {
                        if (connection.isConnected()) context.startActivity(Intent(context, RemoteDesktopActivity::class.java))
                        else Toast.makeText(context, "Connect to your Mac first", Toast.LENGTH_SHORT).show()
                    }
                    SettingsSection("What your Mac can do", "Everything here is off until you turn it on.") {
                        SwitchRow("View this phone's screen", "Android asks you before sharing starts", screenSharing) { enabled ->
                            if (enabled) screenConsent.launch(projectionManager.createScreenCaptureIntent()) else settings.setScreenSharing(false)
                        }
                        SwitchRow(
                            "Control this phone",
                            when {
                                !hasA11yEdition -> "Needs the Full edition"
                                !a11yOn -> "Turn on DexoLink under Accessibility first"
                                else -> "Clicks, scrolling and typing while you share"
                            },
                            remoteControl,
                            enabled = hasA11yEdition
                        ) { enabled ->
                            settings.setDesktopMode(enabled)
                            if (enabled && !a11yOn) openSystem(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }
                        SwitchRow("Use this phone's camera", "Works as a webcam on your Mac", cameraSharing) { enabled ->
                            if (!enabled) settings.setCameraSharing(false)
                            else if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) settings.setCameraSharing(true)
                            else cameraPermission.launch(Manifest.permission.CAMERA)
                        }
                    }
                }

                SettingsPage.GENERAL -> {
                    SettingsSection("Appearance") {
                        Column(
                            Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text("Theme", fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, color = DexoThemeColors.textPrimary)
                            SegmentPicker(
                                listOf(AppThemeMode.SYSTEM to "Auto", AppThemeMode.LIGHT to "Light", AppThemeMode.DARK to "Dark"),
                                theme
                            ) { settings.setAppThemeMode(it) }
                        }
                    }
                    SettingsSection("Background") {
                        PageRow(
                            "Run in background",
                            if (batteryFree) "Sync keeps running when the screen is off" else "Android may pause sync to save battery",
                            onClick = { openSystem(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                        ) { if (batteryFree) Badge("On", BadgeTone.GOOD) else Badge("Set up", BadgeTone.WARN) }
                    }
                    SettingsSection("Handoff") {
                        SwitchRow("Continuity", "Pick up web pages and documents where you left off", continuityOn) { continuity.setContinuityEnabled(it) }
                    }
                }

                SettingsPage.ABOUT -> {
                    SettingsSection("Security", "If a paired Mac shows a different certificate later, DexoLink refuses the connection.") {
                        PageRow("Encryption", "TLS with a pinned certificate", onClick = onShowSecurity)
                        PageRow("This phone's certificate", fingerprint.ifEmpty { "Not created yet" })
                    }
                    SettingsSection("App") {
                        UpdateRow(updateStatus,
                            onCheck = { scope.launch { updates.checkForUpdates() } },
                            onDownload = { info -> scope.launch { updates.downloadAndVerifyApk(info)?.let { updates.installApk(it) } } },
                            onInstall = { updates.installApk(it) })
                        PageRow("DexoLink ${DexoBuildConfig.VERSION_NAME}", "Built ${DexoBuildConfig.BUILD_TIMESTAMP}")
                        PageRow("Website", "www.rahulmahaseth.com.np", onClick = {
                            openSystem(context, Intent(Intent.ACTION_VIEW, Uri.parse("https://www.rahulmahaseth.com.np")))
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsBody(scroll: ScrollState, topPadding: Dp, bottomPadding: Dp, spacing: Dp, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DexoThemeColors.background)
            .verticalScroll(scroll)
            .padding(start = 16.dp, end = 16.dp, top = topPadding, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content
    )
}

@Composable
private fun ThisPhoneCard(name: String, status: String, connected: Boolean, onRename: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(SettingsColors.hero)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(SettingsColors.heroInner), contentAlignment = Alignment.Center) {
            DexoIcon(DexoIcons.DevicePhone, null, modifier = Modifier.size(24.dp), tint = Color.White)
        }
        Column(Modifier.weight(1f)) {
            Text(name.ifBlank { "This phone" }, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (connected) SettingsColors.online else SettingsColors.offline))
                Text(status, fontSize = 13.sp, lineHeight = 18.sp, color = SettingsColors.heroSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        SettingsButton("Rename", Modifier.widthIn(min = 78.dp), background = SettingsColors.heroInner, color = Color.White, onClick = onRename)
    }
}

@Composable
private fun BatteryWarning(onFix: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(SettingsColors.warnBackground)
            .clickable(role = Role.Button, onClick = onFix)
            .heightIn(min = 48.dp)
            .padding(start = 16.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        DexoIcon(DexoIcons.Warning, null, modifier = Modifier.size(20.dp), tint = SettingsColors.warnStrong)
        Text("Android may pause sync to save battery", fontSize = 14.sp, lineHeight = 19.sp, color = SettingsColors.warnText, modifier = Modifier.weight(1f))
        Text("Fix", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = SettingsColors.warnStrong)
    }
}

@Composable
private fun RemoteDesktopCard(onOpen: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(SettingsColors.callout).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column {
            Text("Remote Desktop", fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, color = DexoThemeColors.textPrimary)
            Text("See and control your Mac in full screen", fontSize = 13.sp, lineHeight = 18.sp, color = SettingsColors.secondary)
        }
        SettingsButton("Open Remote Desktop", Modifier.fillMaxWidth(), background = SettingsColors.fill, color = Color.White, onClick = onOpen)
    }
}

@Composable
private fun PairedMac(
    device: TrustedDevice,
    connected: Boolean,
    latencyMs: Long?,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onRename: () -> Unit,
    onUnpair: () -> Unit
) {
    var confirmUnpair by remember(device.deviceId) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            DexoIcon(DexoIcons.DeviceMac, null, modifier = Modifier.size(26.dp), tint = if (connected) SettingsColors.accent else SettingsColors.quietIcon)
            Column(Modifier.weight(1f)) {
                Text(device.deviceName, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, color = DexoThemeColors.textPrimary)
                Text(
                    if (!connected) "Not connected" else "Encrypted" + (latencyMs?.let { ", $it ms" } ?: ""),
                    fontSize = 13.sp, lineHeight = 18.sp, color = SettingsColors.secondary
                )
            }
            if (connected) Badge("Online", BadgeTone.GOOD) else Badge("Offline", BadgeTone.NEUTRAL)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (connected) SettingsButton("Disconnect", Modifier.weight(1f), onClick = onDisconnect)
            else SettingsButton("Connect", Modifier.weight(1f), onClick = onConnect)
            SettingsButton("Rename", Modifier.weight(1f), onClick = onRename)
            SettingsButton("Unpair", Modifier.weight(1f), color = SettingsColors.danger, onClick = { confirmUnpair = true })
        }
    }
    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            containerColor = DexoThemeColors.surface,
            shape = RoundedCornerShape(20.dp),
            title = { Text("Unpair ${device.deviceName}?", color = DexoThemeColors.textPrimary) },
            text = { Text("You'll need to pair again with a code before they can connect.", color = SettingsColors.secondary) },
            confirmButton = {
                TextButton(onClick = {
                    confirmUnpair = false
                    onUnpair()
                }) { Text("Unpair", color = SettingsColors.danger) }
            },
            dismissButton = { TextButton(onClick = { confirmUnpair = false }) { Text("Cancel", color = SettingsColors.accent) } }
        )
    }
}

@Composable
private fun UpdateRow(
    status: UpdateStatus,
    onCheck: () -> Unit,
    onDownload: (com.macdroid.core.UpdateInfo) -> Unit,
    onInstall: (java.io.File) -> Unit
) {
    @Composable
    fun Action(text: String) = Text(text, fontSize = 14.sp, color = SettingsColors.secondary, maxLines = 1)

    @Composable
    fun Progress() = CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = SettingsColors.accent)

    when (status) {
        is UpdateStatus.Available -> PageRow("Update available", "Version ${status.info.latestVersion}", onClick = { onDownload(status.info) }) { Badge("Download", BadgeTone.GOOD) }
        is UpdateStatus.Downloading -> PageRow("Downloading update", "${(status.progressFraction * 100).toInt()}%") {
            CircularProgressIndicator(progress = status.progressFraction, modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = SettingsColors.accent)
        }
        is UpdateStatus.Verifying -> PageRow("Verifying update") { Progress() }
        is UpdateStatus.ReadyToInstall -> PageRow("Update ready", onClick = { onInstall(status.apkFile) }) { Badge("Install", BadgeTone.GOOD) }
        is UpdateStatus.Checking -> PageRow("Checking for updates…") { Progress() }
        is UpdateStatus.UpToDate -> PageRow("Software update", "You're up to date", onClick = onCheck) { Action("Check") }
        is UpdateStatus.Error -> PageRow("Software update", status.message, onClick = onCheck) { Action("Try again") }
        else -> PageRow("Software update", "Version ${DexoBuildConfig.VERSION_NAME}", onClick = onCheck) { Action("Check") }
    }
}

internal fun openSystem(context: Context, intent: Intent) {
    try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        Toast.makeText(context, "Couldn't open that setting on this phone", Toast.LENGTH_SHORT).show()
    }
}
