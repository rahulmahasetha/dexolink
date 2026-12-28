package com.macdroid.ui
import com.macdroid.DexoBuildConfig
import com.macdroid.MacDroidApplication
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.core.content.FileProvider
import java.io.FileOutputStream

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.pdf.PdfRenderer
import android.media.ThumbnailUtils
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.provider.MediaStore
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.macdroid.core.ClipboardHistoryItem
import com.macdroid.core.ClipboardSyncMode
import com.macdroid.core.TransferItem
import com.macdroid.core.TransferStatus
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import com.macdroid.networking.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.macdroid.storage.TrustedDevice
import com.macdroid.storage.TrustStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

// UI Design System & Theme

val LocalIsDarkTheme = staticCompositionLocalOf { false }

object DexoThemeColors {
    val isDark: Boolean @Composable get() = LocalIsDarkTheme.current
    val background: Color @Composable get() = if (LocalIsDarkTheme.current) Color(0xFF000000) else Color(0xFFF8FAFC)
    val surface: Color @Composable get() = if (LocalIsDarkTheme.current) Color(0xFF121216) else Color.White
    val cardBackground: Color @Composable get() = if (LocalIsDarkTheme.current) Color(0xFF121216) else Color.White
    val border: Color @Composable get() = if (LocalIsDarkTheme.current) Color(0xFF27272A) else Color(0xFFE2E8F0)
    val textPrimary: Color @Composable get() = if (LocalIsDarkTheme.current) Color(0xFFFFFFFF) else Color(0xFF0F172A)
    val textSecondary: Color @Composable get() = if (LocalIsDarkTheme.current) Color(0xFF94A3B8) else Color(0xFF64748B)
    val innerContainer: Color @Composable get() = if (LocalIsDarkTheme.current) Color(0xFF18181B) else Color(0xFFF1F5F9)
    val divider: Color @Composable get() = if (LocalIsDarkTheme.current) Color(0xFF27272A) else Color(0xFFF1F5F9)
}

@Composable
fun DexoLinkTheme(
    themeMode: com.macdroid.storage.AppThemeMode = com.macdroid.storage.AppThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val isSystemDark = isSystemInDarkTheme()
    val isDark = when (themeMode) {
        com.macdroid.storage.AppThemeMode.SYSTEM -> isSystemDark
        com.macdroid.storage.AppThemeMode.LIGHT -> false
        com.macdroid.storage.AppThemeMode.DARK -> true
    }

    val colorScheme = if (isDark) {
        darkColorScheme(
            primary = Color(0xFF3B82F6),
            onPrimary = Color.White,
            primaryContainer = Color(0xFF1E3A8A),
            onPrimaryContainer = Color(0xFFBFDBFE),
            secondary = Color(0xFF38BDF8),
            onSecondary = Color(0xFF000000),
            background = Color(0xFF000000),
            onBackground = Color(0xFFFFFFFF),
            surface = Color(0xFF121216),
            onSurface = Color(0xFFFFFFFF),
            surfaceVariant = Color(0xFF18181B),
            onSurfaceVariant = Color(0xFF94A3B8),
            outline = Color(0xFF27272A),
            outlineVariant = Color(0xFF121216)
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF0066FF),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFEFF6FF),
            onPrimaryContainer = Color(0xFF1D4ED8),
            secondary = Color(0xFF0284C7),
            onSecondary = Color.White,
            background = Color(0xFFF8FAFC),
            onBackground = Color(0xFF0F172A),
            surface = Color.White,
            onSurface = Color(0xFF0F172A),
            surfaceVariant = Color(0xFFF1F5F9),
            onSurfaceVariant = Color(0xFF64748B),
            outline = Color(0xFFE2E8F0),
            outlineVariant = Color(0xFFF1F5F9)
        )
    }

    CompositionLocalProvider(LocalIsDarkTheme provides isDark) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content
        )
    }
}

// Modifier extension for dashed border (used for dropzone/containers)
fun Modifier.dashedBorder(
    strokeWidth: Dp,
    color: Color,
    cornerRadius: Dp,
    dashLength: Dp = 10.dp,
    gapLength: Dp = 8.dp
) = this.drawBehind {
    val stroke = Stroke(
        width = strokeWidth.toPx(),
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(dashLength.toPx(), gapLength.toPx()), 0f)
    )
    drawRoundRect(
        color = color,
        topLeft = Offset(strokeWidth.toPx() / 2, strokeWidth.toPx() / 2),
        size = Size(size.width - strokeWidth.toPx(), size.height - strokeWidth.toPx()),
        cornerRadius = CornerRadius(cornerRadius.toPx(), cornerRadius.toPx()),
        style = stroke
    )
}

// Vector Graphics

@Composable
fun DexoLinkChainIcon(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
        val gradient = Brush.linearGradient(
            colors = listOf(Color(0xFF00C4FF), Color(0xFF0066FF)),
            start = Offset(0f, 0f),
            end = Offset(w, h)
        )
        // Left loop
        withTransform({
            rotate(-35f, pivot = Offset(w * 0.4f, h * 0.5f))
        }) {
            drawRoundRect(
                brush = gradient,
                topLeft = Offset(w * 0.1f, h * 0.32f),
                size = Size(w * 0.52f, h * 0.36f),
                cornerRadius = CornerRadius(h * 0.18f, h * 0.18f),
                style = stroke
            )
        }
        // Right loop
        withTransform({
            rotate(-35f, pivot = Offset(w * 0.6f, h * 0.5f))
        }) {
            drawRoundRect(
                brush = gradient,
                topLeft = Offset(w * 0.38f, h * 0.32f),
                size = Size(w * 0.52f, h * 0.36f),
                cornerRadius = CornerRadius(h * 0.18f, h * 0.18f),
                style = stroke
            )
        }
    }
}

@Composable
fun MacBookGraphic(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val screenW = w * 0.86f
        val screenH = h * 0.70f
        val screenLeft = (w - screenW) / 2
        val screenTop = h * 0.06f

        // Screen Bezel (Dark Graphite Aluminum)
        drawRoundRect(
            color = Color(0xFF1E242B),
            topLeft = Offset(screenLeft, screenTop),
            size = Size(screenW, screenH),
            cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
        )
        // Screen Wallpaper (Vibrant Purple to Magenta to Orange gradient)
        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFF7C3AED), Color(0xFFEC4899), Color(0xFFF97316))
            ),
            topLeft = Offset(screenLeft + 2.5.dp.toPx(), screenTop + 2.5.dp.toPx()),
            size = Size(screenW - 5.dp.toPx(), screenH - 5.dp.toPx()),
            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
        )
        // Camera notch
        drawRoundRect(
            color = Color(0xFF0F172A),
            topLeft = Offset(w / 2 - 5.dp.toPx(), screenTop),
            size = Size(10.dp.toPx(), 2.5.dp.toPx()),
            cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx())
        )
        // Laptop Base (Silver Aluminum)
        val baseH = h * 0.16f
        val baseTop = screenTop + screenH
        drawRoundRect(
            color = Color(0xFF94A3B8),
            topLeft = Offset(w * 0.03f, baseTop),
            size = Size(w * 0.94f, baseH),
            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
        )
        // Thumb opening notch
        drawRoundRect(
            color = Color(0xFF64748B),
            topLeft = Offset(w * 0.42f, baseTop),
            size = Size(w * 0.16f, baseH * 0.45f),
            cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
        )
    }
}

@Composable
fun PhoneGraphic(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        // Phone Body (Dark Graphite with rounded corners)
        drawRoundRect(
            color = Color(0xFF0F172A),
            topLeft = Offset(0f, 0f),
            size = Size(w, h),
            cornerRadius = CornerRadius(7.dp.toPx(), 7.dp.toPx())
        )
        // Wallpaper (Vibrant Cyan to Purple to Indigo gradient)
        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFF06B6D4), Color(0xFF6366F1), Color(0xFF9333EA))
            ),
            topLeft = Offset(2.dp.toPx(), 2.dp.toPx()),
            size = Size(w - 4.dp.toPx(), h - 4.dp.toPx()),
            cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx())
        )
        // Camera hole punch
        drawCircle(
            color = Color(0xFF0F172A),
            radius = 1.8.dp.toPx(),
            center = Offset(w / 2, 4.dp.toPx())
        )
    }
}

@Composable
fun FileCategoryIcon(
    extension: String,
    modifier: Modifier = Modifier
) {
    val ext = extension.lowercase(Locale.ROOT)
    val (bgColor, iconVector, iconTint) = when {
        ext in listOf("jpg", "jpeg", "png", "webp", "gif", "heic", "bmp") -> {
            Triple(Color(0xFFDCFCE7), DexoIcons.CategoryImage, Color(0xFF16A34A))
        }
        ext == "pdf" -> {
            Triple(Color(0xFFFEE2E2), DexoIcons.CategoryPdf, Color(0xFFDC2626))
        }
        ext in listOf("doc", "docx", "txt", "rtf", "pages", "xls", "xlsx", "csv", "ppt", "pptx") -> {
            Triple(Color(0xFFDBEAFE), DexoIcons.CategoryDoc, Color(0xFF2563EB))
        }
        ext in listOf("mp4", "mkv", "mov", "avi", "webm", "3gp") -> {
            Triple(Color(0xFFF3E8FF), DexoIcons.CategoryVideo, Color(0xFF9333EA))
        }
        ext in listOf("zip", "rar", "7z", "tar", "gz") -> {
            Triple(Color(0xFFFEF3C7), DexoIcons.CategoryZip, Color(0xFFD97706))
        }
        ext in listOf("mp3", "m4a", "wav", "flac", "aac") -> {
            Triple(Color(0xFFFCE7F3), DexoIcons.CategoryAudio, Color(0xFFDB2777))
        }
        else -> {
            Triple(Color(0xFFF1F5F9), DexoIcons.CategoryFile, Color(0xFF64748B))
        }
    }

    Box(
        modifier = modifier
            .size(46.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(bgColor),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = iconVector,
            contentDescription = ext,
            modifier = Modifier.size(22.dp),
            tint = iconTint
        )
    }
}

// File Thumbnail Cache & Loader

object FileThumbnailCache {
    private val maxMemory = (Runtime.getRuntime().maxMemory() / 1024).toInt()
    private val cacheSize = (maxMemory / 8).coerceAtLeast(4 * 1024)

    val memoryCache = object : LruCache<String, Bitmap>(cacheSize) {
        override fun sizeOf(key: String, bitmap: Bitmap): Int {
            return bitmap.byteCount / 1024
        }
    }
}

suspend fun loadFileThumbnail(file: File): Bitmap? = withContext(Dispatchers.IO) {
    if (!file.exists() || !file.canRead()) return@withContext null

    val cacheKey = "${file.absolutePath}_${file.lastModified()}"
    FileThumbnailCache.memoryCache.get(cacheKey)?.let { return@withContext it }

    val ext = file.extension.lowercase(Locale.ROOT)
    val bitmap: Bitmap? = try {
        when {
            ext == "pdf" -> {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)?.use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        if (renderer.pageCount > 0) {
                            renderer.openPage(0).use { page ->
                                val targetWidth = 140
                                val targetHeight = ((page.height.toFloat() / page.width.toFloat()) * targetWidth)
                                    .toInt().coerceIn(100, 200)
                                val bmp = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                                val canvas = Canvas(bmp)
                                canvas.drawColor(android.graphics.Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                bmp
                            }
                        } else null
                    }
                }
            }
            ext in listOf("jpg", "jpeg", "png", "webp", "bmp") -> {
                val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, boundsOptions)
                val targetSize = 140
                var sampleSize = 1
                if (boundsOptions.outHeight > targetSize || boundsOptions.outWidth > targetSize) {
                    val halfHeight = boundsOptions.outHeight / 2
                    val halfWidth = boundsOptions.outWidth / 2
                    while (halfHeight / sampleSize >= targetSize && halfWidth / sampleSize >= targetSize) {
                        sampleSize *= 2
                    }
                }
                val decodeOptions = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeFile(file.absolutePath, decodeOptions)
            }
            ext in listOf("mp4", "mkv", "mov", "3gp", "webm") -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ThumbnailUtils.createVideoThumbnail(file, android.util.Size(140, 140), null)
                } else {
                    @Suppress("DEPRECATION")
                    ThumbnailUtils.createVideoThumbnail(file.absolutePath, MediaStore.Images.Thumbnails.MINI_KIND)
                }
            }
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    if (bitmap != null) {
        FileThumbnailCache.memoryCache.put(cacheKey, bitmap)
    }
    bitmap
}

@Composable
fun FileThumbnailOrIcon(
    file: File,
    modifier: Modifier = Modifier
) {
    val ext = file.extension.lowercase(Locale.ROOT)
    val isSupportedPreview = ext in listOf("pdf", "jpg", "jpeg", "png", "webp", "bmp", "mp4", "mkv", "mov", "3gp", "webm")

    var thumbnailBitmap by remember(file.absolutePath, file.lastModified()) {
        val cacheKey = "${file.absolutePath}_${file.lastModified()}"
        mutableStateOf(FileThumbnailCache.memoryCache.get(cacheKey))
    }

    LaunchedEffect(file.absolutePath, file.lastModified()) {
        if (isSupportedPreview && thumbnailBitmap == null) {
            thumbnailBitmap = loadFileThumbnail(file)
        }
    }

    val currentBmp = thumbnailBitmap
    if (currentBmp != null) {
        Box(
            modifier = modifier
                .size(46.dp)
                .clip(RoundedCornerShape(12.dp))
                .border(1.dp, DexoThemeColors.border, RoundedCornerShape(12.dp))
                .background(DexoThemeColors.innerContainer),
            contentAlignment = Alignment.Center
        ) {
            Image(
                bitmap = currentBmp.asImageBitmap(),
                contentDescription = file.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            if (ext == "pdf") {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .background(
                            Color(0xFFDC2626),
                            RoundedCornerShape(topStart = 4.dp, bottomEnd = 11.dp)
                        )
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text(
                        "PDF",
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }
        }
    } else {
        FileCategoryIcon(extension = file.extension, modifier = modifier)
    }
}

// Main Screen Layout

// QR Code Bitmap Generator
fun generateQRCodeBitmap(content: String, sizePx: Int = 512): Bitmap {
    return try {
        val hints = EnumMap<EncodeHintType, Any>(EncodeHintType::class.java).apply {
            put(EncodeHintType.CHARACTER_SET, "UTF-8")
            put(EncodeHintType.MARGIN, 1)
        }
        val matrix = MultiFormatWriter().encode(
            content,
            BarcodeFormat.QR_CODE,
            sizePx,
            sizePx,
            hints
        )
        val width = matrix.width
        val height = matrix.height
        val pixels = IntArray(width * height)
        val darkColor = android.graphics.Color.parseColor("#0C1322")
        val lightColor = android.graphics.Color.WHITE
        for (y in 0 until height) {
            val offset = y * width
            for (x in 0 until width) {
                pixels[offset + x] = if (matrix.get(x, y)) darkColor else lightColor
            }
        }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        bitmap
    } catch (e: Exception) {
        Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.WHITE)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreenRoot(
    connectionState: ConnectionState,
    syncMode: ClipboardSyncMode,
    devices: List<DiscoveredDevice>,
    pairedDevice: TrustedDevice?,
    localDeviceName: String,
    localPort: Int,
    lastPingLatency: Long?,
    logs: List<String>,
    lastSyncedSnippet: String?,
    activeTransfers: List<TransferItem>,
    completedTransfers: List<TransferItem>,
    receivedFiles: List<File>,
    onModeSelected: (ClipboardSyncMode) -> Unit,
    onConnect: (DiscoveredDevice) -> Unit,
    onConnectPaired: () -> Unit,
    onConnectManual: (String, Int) -> Unit,
    onDisconnect: () -> Unit,
    onUnpair: () -> Unit,
    onConfirmPairing: () -> Unit,
    onRejectPairing: () -> Unit,
    onSendPing: () -> Unit,
    onCheckClipboard: () -> Unit,
    onRefreshDiscovery: () -> Unit,
    onStartDiscovery: () -> Unit,
    onStopDiscovery: () -> Unit,
    onSendFiles: (List<Uri>) -> Unit,
    onCancelTransfer: (String) -> Unit,
    onOpenFile: (File) -> Unit,
    onShareFile: (File) -> Unit,
    onDeleteFile: (File) -> Unit,
    onResumeTransfer: (String) -> Unit,
    onClearLogs: () -> Unit,
    onUpdateDeviceName: (String) -> Unit,
    onRenamePaired: (String, String) -> Unit,
    onUnpairDevice: (TrustedDevice) -> Unit,
    onRequestPairing: () -> Unit,
    onClearTransfers: () -> Unit,
    clipboardHistory: List<ClipboardHistoryItem> = emptyList(),
    onPauseTransfer: (String) -> Unit = {},
    onResumeOngoingTransfer: (String) -> Unit = {},
    onDeleteTransfer: (String) -> Unit = {},
    onDeleteTransfers: (Set<String>) -> Unit = {},
    onDeleteClipboardItem: (String) -> Unit = {},
    onDeleteClipboardItems: (Set<String>) -> Unit = {},
    onClearClipboardHistory: () -> Unit = {},
    isEnhancedClipboardEnabled: Boolean = false,
    onToggleEnhancedClipboard: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val backStack = remember { mutableStateListOf(NavTab.HOME) }
    val currentTab = backStack.lastOrNull() ?: NavTab.HOME
    var showManualIPDialog by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf("local") } // "local" or "paired"
    var renameDevice by remember { mutableStateOf<TrustedDevice?>(null) } // which Mac, when "paired"
    var renameCount by remember { mutableStateOf(0) }
    var settingsPage by remember { mutableStateOf<SettingsPage?>(null) }
    var settingsPageFromHome by remember { mutableStateOf(false) } // Back then returns to Home
    var showSecurityDialog by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showPairDevicesSheet by remember { mutableStateOf(false) }
    var showNotificationsDialog by remember { mutableStateOf(false) }
    var showClipboardHistorySheet by remember { mutableStateOf(false) }
    var showCenterActionsModal by remember { mutableStateOf(false) }
    var fileToDelete by remember { mutableStateOf<File?>(null) }

    fun navigateToTab(tab: NavTab) {
        if (tab == NavTab.SETTINGS) {
            settingsPage = null
            settingsPageFromHome = false
        }
        if (backStack.lastOrNull() != tab) {
            backStack.add(tab)
        }
    }

    fun navigateBack(): Boolean {
        if (showCenterActionsModal) {
            showCenterActionsModal = false
            return true
        }
        if (fileToDelete != null) {
            fileToDelete = null
            return true
        }
        if (showOverflowMenu) {
            showOverflowMenu = false
            return true
        }
        if (showNotificationsDialog) {
            showNotificationsDialog = false
            return true
        }
        if (showPairDevicesSheet) {
            showPairDevicesSheet = false
            return true
        }
        if (showManualIPDialog) {
            showManualIPDialog = false
            return true
        }
        if (showRenameDialog) {
            showRenameDialog = false
            return true
        }
        if (showSecurityDialog) {
            showSecurityDialog = false
            return true
        }
        if (showClipboardHistorySheet) {
            showClipboardHistorySheet = false
            return true
        }

        if (currentTab == NavTab.SETTINGS && settingsPage != null && !settingsPageFromHome) {
            settingsPage = null
            return true
        }
        if (backStack.size > 1) {
            if (currentTab == NavTab.SETTINGS) {
                settingsPage = null
                settingsPageFromHome = false
            }
            backStack.removeAt(backStack.lastIndex)
            return true
        }
        return false
    }

    val anyModalActive = showCenterActionsModal || fileToDelete != null || showOverflowMenu || showNotificationsDialog ||
            showPairDevicesSheet || showManualIPDialog || showRenameDialog ||
            showSecurityDialog || showClipboardHistorySheet

    BackHandler(enabled = backStack.size > 1 || anyModalActive) {
        navigateBack()
    }

    // File picker launcher
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri>? ->
        uris?.let { if (it.isNotEmpty()) onSendFiles(it) }
    }

    // Modal: Device Pairing Request (PIN verification dialog)
    if (connectionState is ConnectionState.Pairing) {
        AlertDialog(
            onDismissRequest = onRejectPairing,
            containerColor = DexoThemeColors.surface,
            shape = RoundedCornerShape(20.dp),
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = DexoIcons.Lock,
                        contentDescription = "Pairing",
                        modifier = Modifier.size(22.dp),
                        tint = Color(0xFF0066FF)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        "Device Pairing Request",
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = DexoThemeColors.textPrimary
                    )
                }
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        "Pairing with ${connectionState.peerName}",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        color = DexoThemeColors.textPrimary
                    )
                    Text(
                        "Verify that this 6-digit PIN matches the code displayed on your Mac:",
                        fontSize = 13.sp,
                        color = DexoThemeColors.textSecondary,
                        textAlign = TextAlign.Center
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (DexoThemeColors.isDark) Color(0xFF2E1065) else Color(0xFFF3E8FF))
                            .border(1.5.dp, Color(0xFFC084FC), RoundedCornerShape(14.dp))
                            .padding(horizontal = 28.dp, vertical = 12.dp)
                    ) {
                        Text(
                            connectionState.pin,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 32.sp,
                            letterSpacing = 6.sp,
                            color = if (DexoThemeColors.isDark) Color(0xFFE9D5FF) else Color(0xFF7E22CE)
                        )
                    }
                    Text(
                        "Strict 1-Device Policy: Only 1 authorized device can be paired. Other requests will be automatically rejected.",
                        fontSize = 11.sp,
                        color = if (DexoThemeColors.isDark) Color(0xFFC084FC) else Color(0xFF7E22CE),
                        textAlign = TextAlign.Center
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = onConfirmPairing,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A)),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Accept & Pair", fontWeight = FontWeight.Bold, color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = onRejectPairing) {
                    Text("Reject", color = Color(0xFFEF4444), fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }

    // Modal: Pair Devices Nearby Sheet / Dialog
    if (showPairDevicesSheet) {
        AlertDialog(
            onDismissRequest = { showPairDevicesSheet = false },
            containerColor = DexoThemeColors.surface,
            shape = RoundedCornerShape(20.dp),
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = DexoIcons.Link,
                        contentDescription = "Pair Devices",
                        modifier = Modifier.size(20.dp),
                        tint = Color(0xFF0066FF)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        "Pair Devices Nearby",
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = DexoThemeColors.textPrimary
                    )
                }
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "Select your Mac or Android device found on local Wi-Fi to establish a secure pairing link:",
                        fontSize = 12.sp,
                        color = DexoThemeColors.textSecondary
                    )

                    if (devices.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(DexoThemeColors.innerContainer)
                                .border(1.dp, DexoThemeColors.border, RoundedCornerShape(12.dp))
                                .padding(16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp),
                                    strokeWidth = 2.5.dp,
                                    color = Color(0xFF0066FF)
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    "Scanning Wi-Fi for devices...",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    color = DexoThemeColors.textPrimary
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    "Make sure DexoLink is open on your Mac and connected to the same Wi-Fi network.",
                                    fontSize = 11.sp,
                                    color = DexoThemeColors.textSecondary,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    } else {
                        val settings = remember { com.macdroid.storage.DexoLinkSettings.getInstance(context) }
                        val multiPairedEnabled by settings.multiPairedDevices.collectAsState()
                        val trustStore = remember { TrustStore.getInstance(context) }
                        val isSingleDeviceBlocked = !multiPairedEnabled && trustStore.hasPairedDevice()

                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 240.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(devices) { dev ->
                                val isBlocked = isSingleDeviceBlocked && !trustStore.isPairedWith(dev.deviceId ?: "", dev.name)
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(DexoThemeColors.innerContainer)
                                        .border(1.dp, DexoThemeColors.border, RoundedCornerShape(12.dp))
                                        .clickable {
                                            if (isBlocked) {
                                                Toast.makeText(
                                                    context,
                                                    "Single Device Mode active. Enable 'Multiple Paired Devices' in Settings to pair additional devices.",
                                                    Toast.LENGTH_LONG
                                                ).show()
                                            } else {
                                                onConnect(dev)
                                                showPairDevicesSheet = false
                                            }
                                        }
                                        .padding(10.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        MacBookGraphic(modifier = Modifier.size(width = 36.dp, height = 24.dp))
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Text(
                                                    text = dev.name,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 13.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    color = if (isBlocked) DexoThemeColors.textSecondary else DexoThemeColors.textPrimary,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                                if (isBlocked) {
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Surface(
                                                        color = Color(0xFFFEE2E2),
                                                        shape = RoundedCornerShape(4.dp)
                                                    ) {
                                                        Text(
                                                            text = "Blocked",
                                                            fontSize = 9.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            color = Color(0xFFDC2626),
                                                            maxLines = 1,
                                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                                        )
                                                    }
                                                }
                                            }
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = if (isBlocked) "Single device mode active" else "${dev.host}:${dev.port}",
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                color = DexoThemeColors.textSecondary
                                            )
                                        }
                                        Button(
                                            onClick = {
                                                if (isBlocked) {
                                                    Toast.makeText(
                                                        context,
                                                        "Single Device Mode active. Enable 'Multiple Paired Devices' in Settings to pair additional devices.",
                                                        Toast.LENGTH_LONG
                                                    ).show()
                                                } else {
                                                    onConnect(dev)
                                                    showPairDevicesSheet = false
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = if (isBlocked) {
                                                    if (LocalIsDarkTheme.current) Color(0xFF27272A) else Color(0xFFE2E8F0)
                                                } else Color(0xFF0066FF),
                                                contentColor = if (isBlocked) DexoThemeColors.textSecondary else Color.White
                                            ),
                                            shape = RoundedCornerShape(8.dp),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                        ) {
                                            Text("Pair", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onRefreshDiscovery,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(DexoIcons.Sync, null, modifier = Modifier.size(13.dp), tint = Color(0xFF0066FF))
                                Spacer(modifier = Modifier.width(5.dp))
                                Text("Scan Again", fontSize = 11.sp, color = Color(0xFF0066FF))
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                showPairDevicesSheet = false
                                showManualIPDialog = true
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(DexoIcons.Wifi, null, modifier = Modifier.size(13.dp), tint = DexoThemeColors.textPrimary)
                                Spacer(modifier = Modifier.width(5.dp))
                                Text("Direct IP", fontSize = 11.sp, color = DexoThemeColors.textPrimary)
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showPairDevicesSheet = false }) {
                    Text("Close", color = DexoThemeColors.textSecondary)
                }
            }
        )
    }

    // Modal: Manual IP Entry Dialog
    if (showManualIPDialog) {
        var ipInput by remember { mutableStateOf("") }
        var portInput by remember { mutableStateOf("52840") }

        AlertDialog(
            onDismissRequest = { showManualIPDialog = false },
            containerColor = DexoThemeColors.surface,
            shape = RoundedCornerShape(20.dp),
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = DexoIcons.Wifi,
                        contentDescription = "Manual IP",
                        modifier = Modifier.size(20.dp),
                        tint = Color(0xFF0066FF)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        "Connect Remote Device / Online IP",
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = DexoThemeColors.textPrimary
                    )
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Connect directly to your computer or phone across local Wi-Fi, VPN, or over the Internet. Live streaming uses WebRTC with STUN direct traversal and TURN relay fallback.",
                        fontSize = 12.sp,
                        color = DexoThemeColors.textSecondary
                    )
                    OutlinedTextField(
                        value = ipInput,
                        onValueChange = { ipInput = it },
                        label = { Text("Host or IP Address (e.g. 192.168.1.15, remote.net)") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = DexoThemeColors.textPrimary,
                            unfocusedTextColor = DexoThemeColors.textPrimary,
                            focusedBorderColor = Color(0xFF0066FF),
                            unfocusedBorderColor = DexoThemeColors.border,
                            focusedLabelColor = Color(0xFF0066FF),
                            unfocusedLabelColor = DexoThemeColors.textSecondary
                        )
                    )
                    OutlinedTextField(
                        value = portInput,
                        onValueChange = { portInput = it },
                        label = { Text("Port (default: 52840)") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = DexoThemeColors.textPrimary,
                            unfocusedTextColor = DexoThemeColors.textPrimary,
                            focusedBorderColor = Color(0xFF0066FF),
                            unfocusedBorderColor = DexoThemeColors.border,
                            focusedLabelColor = Color(0xFF0066FF),
                            unfocusedLabelColor = DexoThemeColors.textSecondary
                        )
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val port = portInput.toIntOrNull() ?: 52840
                        if (ipInput.isNotBlank()) {
                            onConnectManual(ipInput.trim(), port)
                            showManualIPDialog = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0066FF)),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Connect", fontWeight = FontWeight.Bold, color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showManualIPDialog = false }) {
                    Text("Cancel", color = DexoThemeColors.textSecondary)
                }
            }
        )
    }

    // Modal: Rename Device Dialog (Local Phone or Paired Mac)
    if (showRenameDialog) {
        val initialName = if (renameTarget == "paired") {
            renameDevice?.deviceName ?: "MacBook"
        } else {
            localDeviceName
        }
        var nameInput by remember(showRenameDialog, renameTarget) { mutableStateOf(initialName) }

        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = DexoThemeColors.surface,
            shape = RoundedCornerShape(20.dp),
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = DexoIcons.Edit,
                        contentDescription = "Rename",
                        modifier = Modifier.size(20.dp),
                        tint = Color(0xFF0066FF)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        if (renameTarget == "paired") "Rename Paired Mac" else "Rename My Device",
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = DexoThemeColors.textPrimary
                    )
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        if (renameTarget == "paired")
                            "Customize the display name for your paired Mac:"
                        else
                            "Set the name broadcasted to your Mac and local Wi-Fi devices:",
                        fontSize = 12.sp,
                        color = DexoThemeColors.textSecondary
                    )
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        label = { Text("Device Name") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = DexoThemeColors.textPrimary,
                            unfocusedTextColor = DexoThemeColors.textPrimary,
                            focusedBorderColor = Color(0xFF0066FF),
                            unfocusedBorderColor = DexoThemeColors.border,
                            focusedLabelColor = Color(0xFF0066FF),
                            unfocusedLabelColor = DexoThemeColors.textSecondary
                        )
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = nameInput.trim()
                        if (trimmed.isNotBlank()) {
                            if (renameTarget == "paired") {
                                renameDevice?.let { onRenamePaired(it.deviceId, trimmed) }
                                renameCount++
                            } else {
                                onUpdateDeviceName(trimmed)
                            }
                            showRenameDialog = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0066FF)),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Save", fontWeight = FontWeight.Bold, color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text("Cancel", color = DexoThemeColors.textSecondary)
                }
            }
        )
    }

    // Modal: Security Overview Dialog
    if (showSecurityDialog) {
        AlertDialog(
            onDismissRequest = { showSecurityDialog = false },
            containerColor = DexoThemeColors.surface,
            shape = RoundedCornerShape(20.dp),
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = DexoIcons.Shield,
                        contentDescription = "Security",
                        modifier = Modifier.size(20.dp),
                        tint = Color(0xFF0066FF)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        "Security & Defense-in-Depth",
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = DexoThemeColors.textPrimary
                    )
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("• Hardware-backed Android Keystore: Pairing keys isolated using AES-256-GCM.", fontSize = 12.sp, color = DexoThemeColors.textPrimary)
                    Text("• TLS & Framing: All socket payloads encrypted with replay protection and length framing.", fontSize = 12.sp, color = DexoThemeColors.textPrimary)
                    Text("• Strict 1-Device Policy: Only 1 authorized device can be paired and transfer files.", fontSize = 12.sp, color = DexoThemeColors.textPrimary)
                    Text("• Sandboxed File Storage: Path traversal prevention (../ filtered) & SHA-256 integrity verification.", fontSize = 12.sp, color = DexoThemeColors.textPrimary)
                    Divider(color = DexoThemeColors.divider)
                    Text(
                        "Defense-in-Depth Notice: We adhere to strict security best practices. However, no wireless software system is completely unhackable. Always keep your devices updated and pair only in trusted networks.",
                        fontSize = 11.sp,
                        color = DexoThemeColors.textSecondary,
                        lineHeight = 15.sp
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { showSecurityDialog = false },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0066FF)),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("Close", fontWeight = FontWeight.Bold)
                }
            }
        )
    }

    // Modal: Delete File Confirmation Dialog
    if (fileToDelete != null) {
        val target = fileToDelete!!
        AlertDialog(
            onDismissRequest = { fileToDelete = null },
            containerColor = DexoThemeColors.surface,
            shape = RoundedCornerShape(20.dp),
            title = {
                Text(
                    "Delete File?",
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = DexoThemeColors.textPrimary
                )
            },
            text = {
                Text(
                    "Are you sure you want to permanently delete \"${target.name}\" from your Downloads folder? This cannot be undone.",
                    color = DexoThemeColors.textSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteFile(target)
                        fileToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Delete", fontWeight = FontWeight.Bold, color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { fileToDelete = null }) {
                    Text("Cancel", color = DexoThemeColors.textSecondary)
                }
            }
        )
    }

    // Modal: Notifications & Activity Logs Dialog
    if (showNotificationsDialog) {
        AlertDialog(
            onDismissRequest = { showNotificationsDialog = false },
            containerColor = DexoThemeColors.surface,
            shape = RoundedCornerShape(20.dp),
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = DexoIcons.Bell,
                        contentDescription = "Notifications",
                        modifier = Modifier.size(20.dp),
                        tint = Color(0xFF0066FF)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        "Activity & Notifications",
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = DexoThemeColors.textPrimary
                    )
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 350.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (!lastSyncedSnippet.isNullOrBlank()) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (DexoThemeColors.isDark) Color(0xFF1E3A8A).copy(alpha = 0.35f) else Color(0xFFEFF6FF)
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text("Last Synced Clipboard", fontWeight = FontWeight.Bold, fontSize = 11.sp, color = Color(0xFF0066FF))
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    "\"${lastSyncedSnippet.take(60)}${if (lastSyncedSnippet.length > 60) "..." else ""}\"",
                                    fontSize = 12.sp,
                                    color = DexoThemeColors.textPrimary
                                )
                            }
                        }
                    }

                    Text("Recent Events:", fontWeight = FontWeight.SemiBold, fontSize = 12.sp, color = DexoThemeColors.textSecondary)

                    if (logs.isEmpty()) {
                        Text(
                            "No recent background alerts. Service is active and monitoring Wi-Fi & clipboard.",
                            fontSize = 12.sp,
                            color = DexoThemeColors.textSecondary
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(logs.take(20)) { logEntry ->
                                Text(
                                    "• $logEntry",
                                    fontSize = 11.sp,
                                    color = DexoThemeColors.textPrimary,
                                    lineHeight = 15.sp
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { onCheckClipboard() }) {
                        Text("Sync Clipboard", color = Color(0xFF0066FF), fontWeight = FontWeight.SemiBold)
                    }
                    if (logs.isNotEmpty()) {
                        TextButton(onClick = { onClearLogs() }) {
                            Text("Clear", color = Color(0xFFEF4444))
                        }
                    }
                    Button(
                        onClick = { showNotificationsDialog = false },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0066FF)),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("OK", color = Color.White)
                    }
                }
            }
        )
    }

    if (showClipboardHistorySheet) {
        ClipboardHistoryDialog(
            history = clipboardHistory,
            onDismiss = { showClipboardHistorySheet = false },
            onDeleteItem = onDeleteClipboardItem,
            onDeleteItems = onDeleteClipboardItems,
            onClearHistory = onClearClipboardHistory
        )
    }

    // Modal: Center Plus Quick Actions (Scan QR Code & Send Files)
    if (showCenterActionsModal) {
        AlertDialog(
            onDismissRequest = { showCenterActionsModal = false },
            containerColor = DexoThemeColors.surface,
            shape = RoundedCornerShape(24.dp),
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF2563EB).copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center
                    ) {
                        DexoIcon(
                            imageVector = DexoIcons.Plus,
                            contentDescription = null,
                            tint = Color(0xFF2563EB),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        "Quick Actions",
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = DexoThemeColors.textPrimary
                    )
                }
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Action 1: Scan QR Code
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                showCenterActionsModal = false
                                navigateToTab(NavTab.QR_CONNECT)
                            },
                        color = DexoThemeColors.cardBackground,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, DexoThemeColors.border)
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF0066FF).copy(alpha = 0.12f)),
                                contentAlignment = Alignment.Center
                            ) {
                                DexoIcon(
                                    imageVector = DexoIcons.QrCode,
                                    contentDescription = null,
                                    tint = Color(0xFF0066FF),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Scan QR Code",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    color = DexoThemeColors.textPrimary
                                )
                                Text(
                                    "Connect or pair quickly with Mac",
                                    fontSize = 12.sp,
                                    color = DexoThemeColors.textSecondary
                                )
                            }
                        }
                    }

                    // Action 2: Send Files
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                showCenterActionsModal = false
                                filePickerLauncher.launch(arrayOf("*/*"))
                            },
                        color = DexoThemeColors.cardBackground,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, DexoThemeColors.border)
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF10B981).copy(alpha = 0.12f)),
                                contentAlignment = Alignment.Center
                            ) {
                                DexoIcon(
                                    imageVector = DexoIcons.Folder,
                                    contentDescription = null,
                                    tint = Color(0xFF10B981),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Send Files",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    color = DexoThemeColors.textPrimary
                                )
                                Text(
                                    "Choose files to transfer to paired Mac",
                                    fontSize = 12.sp,
                                    color = DexoThemeColors.textSecondary
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {}
        )
    }

    Scaffold(
        topBar = {
            if (currentTab != NavTab.QR_CONNECT && !(currentTab == NavTab.SETTINGS && settingsPage != null)) {
            Surface(
                color = DexoThemeColors.surface,
                shadowElevation = 0.5.dp,
                border = BorderStroke(0.5.dp, DexoThemeColors.border)
            ) {
                TopAppBar(
                    navigationIcon = {
                        if (backStack.size > 1 && currentTab != NavTab.HOME && currentTab != NavTab.SETTINGS) {
                            IconButton(onClick = { navigateBack() }) {
                                Icon(
                                    imageVector = DexoIcons.ArrowBack,
                                    contentDescription = "Back",
                                    modifier = Modifier.size(22.dp),
                                    tint = DexoThemeColors.textPrimary
                                )
                            }
                        }
                    },
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            DexoLinkChainIcon(modifier = Modifier.size(30.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    "DexoLink",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp,
                                    color = DexoThemeColors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "$localDeviceName · Visible",
                                    fontSize = 11.sp,
                                    color = DexoThemeColors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.clickable {
                                        renameTarget = "local"
                                        showRenameDialog = true
                                    }
                                )
                            }
                        }
                    },
                    actions = {
                        // 1. Notification bell icon with red dot
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .clickable { showNotificationsDialog = true },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = DexoIcons.Bell,
                                contentDescription = "Notifications",
                                modifier = Modifier.size(22.dp),
                                tint = DexoThemeColors.textPrimary
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))

                        // 3. 3-dots overflow menu
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .clickable { showOverflowMenu = true },
                            contentAlignment = Alignment.Center
                        ) {
                            DexoIcon(
                                imageVector = DexoIcons.MoreVert,
                                contentDescription = "More Options",
                                tint = DexoThemeColors.textPrimary,
                                modifier = Modifier.size(22.dp)
                            )
                            DropdownMenu(
                                expanded = showOverflowMenu,
                                onDismissRequest = { showOverflowMenu = false },
                                modifier = Modifier.background(DexoThemeColors.surface)
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Clipboard History (${clipboardHistory.size})", color = DexoThemeColors.textPrimary) },
                                    onClick = {
                                        showOverflowMenu = false
                                        showClipboardHistorySheet = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Scan / Refresh Wi-Fi", color = DexoThemeColors.textPrimary) },
                                    onClick = {
                                        showOverflowMenu = false
                                        onRefreshDiscovery()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Manual IP Connection", color = DexoThemeColors.textPrimary) },
                                    onClick = {
                                        showOverflowMenu = false
                                        showManualIPDialog = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Pair Devices Nearby", color = Color(0xFF0066FF), fontWeight = FontWeight.Bold) },
                                    onClick = {
                                        showOverflowMenu = false
                                        showPairDevicesSheet = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Security Overview", color = DexoThemeColors.textPrimary) },
                                    onClick = {
                                        showOverflowMenu = false
                                        showSecurityDialog = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Rename My Device", color = DexoThemeColors.textPrimary) },
                                    onClick = {
                                        showOverflowMenu = false
                                        renameTarget = "local"
                                        showRenameDialog = true
                                    }
                                )
                                if (pairedDevice != null) {
                                    DropdownMenuItem(
                                        text = { Text("Rename Paired Mac", color = DexoThemeColors.textPrimary) },
                                        onClick = {
                                            showOverflowMenu = false
                                            renameDevice = pairedDevice
                                            renameTarget = "paired"
                                            showRenameDialog = true
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Clear Activity Log", color = DexoThemeColors.textPrimary) },
                                    onClick = {
                                        showOverflowMenu = false
                                        onClearLogs()
                                    }
                                )
                                if (pairedDevice != null) {
                                    DropdownMenuItem(
                                        text = { Text("Unpair Device", color = Color(0xFFEF4444)) },
                                        onClick = {
                                            showOverflowMenu = false
                                            onUnpair()
                                        }
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.width(6.dp))
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = DexoThemeColors.surface
                    )
                )
            }
            }
        },
        bottomBar = {
            if (currentTab != NavTab.QR_CONNECT && !(currentTab == NavTab.SETTINGS && settingsPage != null)) {
                DexoLinkBottomNavBar(
                    selectedTab = currentTab,
                    activeTransfersCount = activeTransfers.size,
                    onTabSelected = { navigateToTab(it) },
                    onCenterPlusClick = { showCenterActionsModal = true }
                )
            }
        },
        containerColor = DexoThemeColors.background
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            when (currentTab) {
                NavTab.HOME -> {
                    HomeScreenContent(
                        connectionState = connectionState,
                        devices = devices,
                        pairedDevice = pairedDevice,
                        localDeviceName = localDeviceName,
                        lastPingLatency = lastPingLatency,
                        activeTransfers = activeTransfers,
                        onConnectPaired = onConnectPaired,
                        onDisconnect = onDisconnect,
                        onUnpair = onUnpair,
                        onOpenManualIP = { showManualIPDialog = true },
                        onRequestPairing = onRequestPairing,
                        onOpenFilePicker = { filePickerLauncher.launch(arrayOf("*/*")) },
                        onNavigateFiles = { navigateToTab(NavTab.FILES) },
                        onNavigateTransfers = { navigateToTab(NavTab.TRANSFERS) },
                        onNavigateSettings = { navigateToTab(NavTab.SETTINGS) },
                        onOpenSettingsPage = { page ->
                            navigateToTab(NavTab.SETTINGS)
                            settingsPage = page
                            settingsPageFromHome = true
                        },
                        onSendPing = onSendPing,
                        onOpenClipboardHistory = { showClipboardHistorySheet = true },
                        isEnhancedClipboardEnabled = isEnhancedClipboardEnabled,
                        onNavigateQR = { navigateToTab(NavTab.QR_CONNECT) },
                        onConnect = onConnect,
                        onRefreshDiscovery = onRefreshDiscovery,
                        onOpenNotifications = { showNotificationsDialog = true },
                        onRenameDevice = {
                            renameTarget = "local"
                            showRenameDialog = true
                        }
                    )
                }
                NavTab.QR_CONNECT -> {
                    QRConnectScreen(
                        localDeviceName = localDeviceName,
                        localPort = localPort,
                        onBack = { navigateBack() },
                        onConnectManual = onConnectManual,
                        onQRScanned = { payload ->
                            val scanned = runCatching { Uri.parse(payload) }.getOrNull()
                            val host = scanned?.getQueryParameter("host")
                            val port = scanned?.getQueryParameter("port")?.toIntOrNull() ?: 52840
                            if (scanned?.scheme == "dexolink" && scanned.host == "connect" && !host.isNullOrBlank()) {
                                onConnectManual(host, port)
                                navigateBack()
                            } else {
                                Toast.makeText(context, "This QR code is not a DexoLink connection code", Toast.LENGTH_LONG).show()
                            }
                        }
                    )
                }
                NavTab.FILES -> {
                    FilesTabContent(
                        receivedFiles = receivedFiles,
                        onOpenFile = onOpenFile,
                        onShareFile = onShareFile,
                        onDeleteFile = { fileToDelete = it },
                        onSendFiles = { filePickerLauncher.launch(arrayOf("*/*")) }
                    )
                }
                NavTab.TRANSFERS -> {
                    TransfersTabContent(
                        activeTransfers = activeTransfers,
                        completedTransfers = completedTransfers,
                        onCancelTransfer = onCancelTransfer,
                        onResumeTransfer = onResumeTransfer,
                        onPauseTransfer = onPauseTransfer,
                        onResumeOngoingTransfer = onResumeOngoingTransfer,
                        onDeleteTransfer = onDeleteTransfer,
                        onDeleteTransfers = onDeleteTransfers,
                        onClearTransfers = onClearTransfers,
                        onOpenFile = onOpenFile,
                        onShareFile = onShareFile,
                        onSendNewFile = { filePickerLauncher.launch(arrayOf("*/*")) }
                    )
                }
                NavTab.SETTINGS -> {
                    SettingsTabContent(
                        page = settingsPage,
                        onOpenPage = { settingsPage = it },
                        onBack = { navigateBack() },
                        pairedDevice = pairedDevice,
                        localDeviceName = localDeviceName,
                        syncMode = syncMode,
                        onSetDiscovery = { enabled -> if (enabled) onStartDiscovery() else onStopDiscovery() },
                        onModeSelected = onModeSelected,
                        onConnectPaired = onConnectPaired,
                        onUnpairDevice = onUnpairDevice,
                        onOpenRenameLocal = {
                            renameTarget = "local"
                            showRenameDialog = true
                        },
                        onOpenRenamePaired = { device ->
                            renameDevice = device
                            renameTarget = "paired"
                            showRenameDialog = true
                        },
                        renameCount = renameCount,
                        onScanQr = { navigateToTab(NavTab.QR_CONNECT) },
                        onOpenManualIP = { showManualIPDialog = true },
                        onShowSecurity = { showSecurityDialog = true },
                        onSendPing = onSendPing,
                        onOpenClipboardHistory = { showClipboardHistorySheet = true },
                        isEnhancedClipboardEnabled = isEnhancedClipboardEnabled,
                        onToggleEnhancedClipboard = onToggleEnhancedClipboard
                    )
                }
            }
        }
    }
}

// Home Tab Screen Content

@Composable
fun QRConnectScreen(
    localDeviceName: String,
    localPort: Int,
    onBack: () -> Unit,
    onConnectManual: (String, Int) -> Unit,
    onQRScanned: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    var qrPayload by remember(localDeviceName, localPort) {
        val port = localPort
        val devName = localDeviceName
        val host = com.macdroid.MacDroidApplication.discoveryService.getLocalIpAddress().orEmpty()
        mutableStateOf(if (host.isNotBlank()) "dexolink://connect?host=$host&port=$port&name=${Uri.encode(devName)}" else "")
    }
    var qrBitmap by remember(qrPayload) {
        mutableStateOf(qrPayload.takeIf { it.isNotBlank() }?.let { generateQRCodeBitmap(it, 600) })
    }

    val infiniteTransition = rememberInfiniteTransition(label = "scanLine")
    val scanLineOffset by infiniteTransition.animateFloat(
        initialValue = 0.1f,
        targetValue = 0.9f,
        animationSpec = infiniteRepeatable(
            animation = tween(1800, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "scanLineY"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DexoThemeColors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .verticalScroll(rememberScrollState())
    ) {
        // Top Bar
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 20.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(DexoThemeColors.cardBackground)
                    .border(1.dp, DexoThemeColors.border, RoundedCornerShape(14.dp))
                    .clickable { onBack() },
                contentAlignment = Alignment.Center
            ) {
                DexoIcon(
                    imageVector = DexoIcons.ArrowBack,
                    contentDescription = "Back",
                    tint = DexoThemeColors.textPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Text(
                "QR connect",
                fontWeight = FontWeight.Bold,
                fontSize = 22.sp,
                color = DexoThemeColors.textPrimary
            )
        }

        // Card 1: My QR code
        Card(
            colors = CardDefaults.cardColors(containerColor = DexoThemeColors.cardBackground),
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, DexoThemeColors.border),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "My QR code",
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            color = DexoThemeColors.textPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            "Let the other device scan this",
                            fontSize = 13.sp,
                            color = DexoThemeColors.textSecondary
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // Share Button
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .border(1.dp, DexoThemeColors.border, RoundedCornerShape(12.dp))
                                .background(DexoThemeColors.innerContainer)
                                .clickable {
                                    val bitmap = qrBitmap ?: return@clickable
                                    val qrFile = File(context.cacheDir, "dexolink-connection-qr.png")
                                    val wroteImage = runCatching {
                                        qrFile.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                                    }.getOrDefault(false)
                                    if (!wroteImage) {
                                        Toast.makeText(context, "Could not prepare the QR image", Toast.LENGTH_LONG).show()
                                        return@clickable
                                    }
                                    val imageUri = FileProvider.getUriForFile(context, "com.macdroid.fileprovider", qrFile)
                                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "image/png"
                                        putExtra(Intent.EXTRA_STREAM, imageUri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(sendIntent, "Share DexoLink QR Code"))
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            DexoIcon(
                                imageVector = DexoIcons.Share,
                                contentDescription = "Share",
                                tint = Color(0xFF2563EB),
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        // Refresh Button
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .border(1.dp, DexoThemeColors.border, RoundedCornerShape(12.dp))
                                .background(DexoThemeColors.innerContainer)
                                .clickable {
                                    val port = localPort
                                    val devName = localDeviceName
                                    val t = System.currentTimeMillis()
                                    val host = com.macdroid.MacDroidApplication.discoveryService.getLocalIpAddress()
                                    if (host.isNullOrBlank()) {
                                        Toast.makeText(context, "Connect to Wi-Fi before generating a QR code", Toast.LENGTH_LONG).show()
                                    } else {
                                        qrPayload = "dexolink://connect?host=$host&port=$port&name=${Uri.encode(devName)}&t=$t"
                                        qrBitmap = generateQRCodeBitmap(qrPayload, 600)
                                        Toast.makeText(context, "QR code refreshed", Toast.LENGTH_SHORT).show()
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            DexoIcon(
                                imageVector = DexoIcons.Refresh,
                                contentDescription = "Refresh",
                                tint = Color(0xFF2563EB),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                // QR Container - white card background for scannability
                Box(
                    modifier = Modifier
                        .size(230.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .border(1.dp, DexoThemeColors.border, RoundedCornerShape(18.dp))
                        .background(if (qrBitmap != null) Color.White else DexoThemeColors.innerContainer)
                        .padding(14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    qrBitmap?.let { bmp ->
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "QR Code",
                            modifier = Modifier.fillMaxSize()
                        )
                    } ?: Text("Connect to Wi-Fi to generate your QR code", color = DexoThemeColors.textSecondary, fontSize = 13.sp)
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    localDeviceName.ifBlank { "This device" },
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = DexoThemeColors.textPrimary
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        // Section 2: Scan QR code
        Text(
            "Scan QR code",
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp,
            color = DexoThemeColors.textPrimary,
            modifier = Modifier.padding(bottom = 12.dp)
        )

        // Viewfinder Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF0C1322)),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(150.dp)
                    .drawBehind {
                        val stroke = 3.dp.toPx()
                        val length = 28.dp.toPx()
                        val color = Color.White
                        val w = size.width
                        val h = size.height

                        // Top-left
                        drawLine(color, Offset(0f, 0f), Offset(length, 0f), stroke)
                        drawLine(color, Offset(0f, 0f), Offset(0f, length), stroke)

                        // Top-right
                        drawLine(color, Offset(w - length, 0f), Offset(w, 0f), stroke)
                        drawLine(color, Offset(w, 0f), Offset(w, length), stroke)

                        // Bottom-left
                        drawLine(color, Offset(0f, h - length), Offset(0f, h), stroke)
                        drawLine(color, Offset(0f, h), Offset(length, h), stroke)

                        // Bottom-right
                        drawLine(color, Offset(w - length, h), Offset(w, h), stroke)
                        drawLine(color, Offset(w, h - length), Offset(w, h), stroke)

                        // Animated scanning line
                        val lineY = h * scanLineOffset
                        drawLine(
                            Color(0xFF3B82F6),
                            Offset(8.dp.toPx(), lineY),
                            Offset(w - 8.dp.toPx(), lineY),
                            strokeWidth = 2.5.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
            )

            Text(
                "Point the camera at the other device's QR",
                color = Color(0xFFCBD5E1),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 16.dp)
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Full-width blue Scan QR Button
        Button(
            onClick = {
                GmsBarcodeScanning.getClient(context).startScan()
                    .addOnSuccessListener { barcode ->
                        val payload = barcode.rawValue
                        if (!payload.isNullOrBlank()) onQRScanned?.invoke(payload)
                        else Toast.makeText(context, "No QR code was detected", Toast.LENGTH_LONG).show()
                    }
                    .addOnCanceledListener {
                        // User dismissed the scanner; keep the QR screen open.
                    }
                    .addOnFailureListener { error ->
                        Toast.makeText(context, "Unable to scan QR code: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
                    }
            },
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB)),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DexoIcon(
                    imageVector = DexoIcons.QrCode,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    "Scan QR",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = Color.White
                )
            }
        }
    }
}

@Composable
fun FilesTabContent(
    receivedFiles: List<File>,
    onOpenFile: (File) -> Unit,
    onShareFile: (File) -> Unit,
    onDeleteFile: (File) -> Unit,
    onSendFiles: () -> Unit
) {
    var selectedFilter by remember { mutableStateOf("All") }
    val filters = listOf("All", "Photos", "Videos", "Documents", "Downloads")

    val filteredFiles = remember(receivedFiles, selectedFilter) {
        when (selectedFilter) {
            "Photos" -> receivedFiles.filter { it.extension.lowercase() in listOf("jpg", "jpeg", "png", "webp", "gif", "heic", "bmp") }
            "Videos" -> receivedFiles.filter { it.extension.lowercase() in listOf("mp4", "mkv", "mov", "avi", "webm", "3gp") }
            "Documents" -> receivedFiles.filter { it.extension.lowercase() in listOf("pdf", "doc", "docx", "txt", "pages", "xls", "xlsx", "csv", "ppt", "pptx", "rtf") }
            else -> receivedFiles
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DexoThemeColors.background)
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(6.dp))

        // Title Row with "Send File" Pill Button
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column {
                Text(
                    "Files",
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp,
                    color = DexoThemeColors.textPrimary
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    "Browse, send and manage files",
                    fontSize = 12.sp,
                    color = DexoThemeColors.textSecondary
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            Button(
                onClick = onSendFiles,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0066FF)),
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DexoIcon(
                        imageVector = DexoIcons.ArrowUp,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Send File", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Horizontal Category Filter Pills
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(filters) { f ->
                val isSel = f == selectedFilter
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(if (isSel) Color(0xFF0066FF) else DexoThemeColors.innerContainer)
                        .clickable { selectedFilter = f }
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text(
                        f,
                        fontSize = 12.sp,
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                        color = if (isSel) Color.White else DexoThemeColors.textSecondary
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // File List / Real Data Display
        if (filteredFiles.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFEFF6FF)),
                        contentAlignment = Alignment.Center
                    ) {
                        DexoIcon(
                            imageVector = DexoIcons.Folder,
                            contentDescription = null,
                            tint = Color(0xFF0066FF),
                            modifier = Modifier.size(32.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        "No Received Files",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = DexoThemeColors.textPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Files sent from your paired Mac appear here automatically in Downloads/DexoLink.",
                        fontSize = 12.sp,
                        color = DexoThemeColors.textSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 32.dp)
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(filteredFiles) { file ->
                    var showItemMenu by remember { mutableStateOf(false) }

                    Card(
                        colors = CardDefaults.cardColors(containerColor = DexoThemeColors.cardBackground),
                        border = BorderStroke(1.dp, DexoThemeColors.border),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenFile(file) }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(12.dp)
                        ) {
                            FileThumbnailOrIcon(file = file)
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    file.name,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                    color = DexoThemeColors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    "${formatFileSize(file.length())} • ${formatFileDate(file.lastModified())}",
                                    fontSize = 12.sp,
                                    color = DexoThemeColors.textSecondary
                                )
                            }

                            // 3-dots overflow menu
                            Box {
                                IconButton(onClick = { showItemMenu = true }) {
                                    DexoIcon(
                                        imageVector = DexoIcons.MoreVert,
                                        contentDescription = "More Options",
                                        tint = DexoThemeColors.textSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                DropdownMenu(
                                    expanded = showItemMenu,
                                    onDismissRequest = { showItemMenu = false },
                                    modifier = Modifier.background(DexoThemeColors.cardBackground)
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Open", color = DexoThemeColors.textPrimary) },
                                        onClick = {
                                            showItemMenu = false
                                            onOpenFile(file)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Share with All Apps...", color = DexoThemeColors.textPrimary) },
                                        onClick = {
                                            showItemMenu = false
                                            onShareFile(file)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Delete", color = Color(0xFFDC2626)) },
                                        onClick = {
                                            showItemMenu = false
                                            onDeleteFile(file)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// Transfers Tab Screen Content

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TransfersTabContent(
    activeTransfers: List<TransferItem>,
    completedTransfers: List<TransferItem>,
    onCancelTransfer: (String) -> Unit,
    onResumeTransfer: (String) -> Unit,
    onPauseTransfer: (String) -> Unit = {},
    onResumeOngoingTransfer: (String) -> Unit = {},
    onDeleteTransfer: (String) -> Unit = {},
    onDeleteTransfers: (Set<String>) -> Unit = {},
    onClearTransfers: () -> Unit,
    onOpenFile: (File) -> Unit,
    onShareFile: (File) -> Unit,
    onSendNewFile: () -> Unit
) {
    var selectedFilter by remember { mutableStateOf("Ongoing") }
    var isSelectionMode by remember { mutableStateOf(false) }
    val selectedTransferIds = remember { mutableStateListOf<String>() }
    var showDeleteConfirmDialog by remember { mutableStateOf(false) }
    var showClearAllConfirmDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DexoThemeColors.background)
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(6.dp))

        // Title Row
        Column {
            Text(
                "Transfers",
                fontWeight = FontWeight.Bold,
                fontSize = 24.sp,
                color = DexoThemeColors.textPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                "Send and receive files between devices",
                fontSize = 12.sp,
                color = DexoThemeColors.textSecondary
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Filter Pills Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Pill 1: Ongoing with Badge
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(if (selectedFilter == "Ongoing") Color(0xFF0066FF) else DexoThemeColors.innerContainer)
                    .clickable { selectedFilter = "Ongoing" }
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Ongoing",
                        fontSize = 12.sp,
                        fontWeight = if (selectedFilter == "Ongoing") FontWeight.Bold else FontWeight.Medium,
                        color = if (selectedFilter == "Ongoing") Color.White else DexoThemeColors.textSecondary
                    )
                    if (activeTransfers.isNotEmpty()) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (selectedFilter == "Ongoing") Color.White else Color(0xFF0066FF))
                                .padding(horizontal = 6.dp, vertical = 1.dp)
                        ) {
                            Text(
                                activeTransfers.size.toString(),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (selectedFilter == "Ongoing") Color(0xFF0066FF) else Color.White
                            )
                        }
                    }
                }
            }

            // Pill 2: Completed
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(if (selectedFilter == "Completed") Color(0xFF0066FF) else DexoThemeColors.innerContainer)
                    .clickable { selectedFilter = "Completed" }
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Text(
                    "Completed",
                    fontSize = 12.sp,
                    fontWeight = if (selectedFilter == "Completed") FontWeight.Bold else FontWeight.Medium,
                    color = if (selectedFilter == "Completed") Color.White else DexoThemeColors.textSecondary
                )
            }

            // Pill 3: Failed
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(if (selectedFilter == "Failed") Color(0xFF0066FF) else DexoThemeColors.innerContainer)
                    .clickable { selectedFilter = "Failed" }
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Text(
                    "Failed",
                    fontSize = 12.sp,
                    fontWeight = if (selectedFilter == "Failed") FontWeight.Bold else FontWeight.Medium,
                    color = if (selectedFilter == "Failed") Color.White else DexoThemeColors.textSecondary
                )
            }
        }

        val visibleCompleted = remember(completedTransfers, selectedFilter) {
            when (selectedFilter) {
                "Completed" -> completedTransfers.filter { it.state == TransferStatus.COMPLETED }
                "Failed" -> completedTransfers.filter { it.state != TransferStatus.COMPLETED }
                else -> completedTransfers
            }
        }

        // Main List Content
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // If Ongoing filter selected, show active transfers
            if (selectedFilter == "Ongoing" || selectedFilter == "All") {
                if (activeTransfers.isNotEmpty()) {
                    items(activeTransfers) { item ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = DexoThemeColors.cardBackground),
                            border = BorderStroke(1.dp, DexoThemeColors.border),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    FileCategoryIcon(extension = item.name.substringAfterLast('.', ""))
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            item.name,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.sp,
                                            color = DexoThemeColors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val isPaused = item.state == TransferStatus.PAUSED
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            if (isPaused) "Paused • ${formatFileSize(item.bytesTransferred)} / ${formatFileSize(item.size)}"
                                            else "${if (item.isOutgoing) "Sending to Mac" else "Receiving from Mac"} • ${formatFileSize(item.bytesTransferred)} / ${formatFileSize(item.size)}",
                                            fontSize = 11.sp,
                                            color = if (isPaused) Color(0xFFD97706) else DexoThemeColors.textSecondary
                                        )
                                    }

                                    // Pause / Resume and Cancel Action Buttons
                                    val isPaused = item.state == TransferStatus.PAUSED
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Box(
                                            modifier = Modifier
                                                .size(32.dp)
                                                .clip(CircleShape)
                                                .background(if (isPaused) Color(0xFFFEF3C7) else Color(0xFFEFF6FF))
                                                .clickable {
                                                    if (isPaused) {
                                                        onResumeOngoingTransfer(item.id)
                                                    } else {
                                                        onPauseTransfer(item.id)
                                                    }
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (isPaused) {
                                                DexoIcon(
                                                    imageVector = DexoIcons.Play,
                                                    contentDescription = "Resume",
                                                    tint = Color(0xFFD97706),
                                                    modifier = Modifier.size(13.dp)
                                                )
                                            } else {
                                                DexoIcon(
                                                    imageVector = DexoIcons.Pause,
                                                    contentDescription = "Pause",
                                                    tint = Color(0xFF0066FF),
                                                    modifier = Modifier.size(13.dp)
                                                )
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .size(32.dp)
                                                .clip(CircleShape)
                                                .background(Color(0xFFFEE2E2))
                                                .clickable { onCancelTransfer(item.id) },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            DexoIcon(
                                                imageVector = DexoIcons.Close,
                                                contentDescription = "Cancel",
                                                tint = Color(0xFFEF4444),
                                                modifier = Modifier.size(13.dp)
                                            )
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                // Progress Bar with Percentage
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    LinearProgressIndicator(
                                        progress = item.progress,
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(6.dp)
                                            .clip(RoundedCornerShape(3.dp)),
                                        color = if (item.progress >= 0.99f) Color(0xFF10B981) else Color(0xFF0066FF),
                                        trackColor = Color(0xFFE2E8F0)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        "${(item.progress * 100).toInt()}%",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = if (item.progress >= 0.99f) Color(0xFF10B981) else Color(0xFF0066FF)
                                    )
                                }

                                Spacer(modifier = Modifier.height(6.dp))

                                // Speed and ETA Row
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    DexoIcon(
                                        imageVector = DexoIcons.Flash,
                                        contentDescription = null,
                                        tint = Color(0xFFF59E0B),
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(
                                        formatSpeed(item.speedBytesPerSec),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFFF59E0B)
                                    )
                                    Text(
                                        " | ${formatEta(item.etaSeconds)} remaining",
                                        fontSize = 11.sp,
                                        color = DexoThemeColors.textSecondary
                                    )
                                }
                            }
                        }
                    }
                } else if (completedTransfers.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 40.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(
                                    modifier = Modifier
                                        .size(60.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFFEFF6FF)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    DexoIcon(
                                        imageVector = DexoIcons.Transfer,
                                        contentDescription = null,
                                        tint = Color(0xFF0066FF),
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    "No Active Transfers",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp,
                                    color = DexoThemeColors.textPrimary
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    "Tap 'Send File' below or in Files tab to transfer up to 10 GB between phone & Mac.",
                                    fontSize = 12.sp,
                                    color = DexoThemeColors.textSecondary,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(14.dp))
                                Button(
                                    onClick = onSendNewFile,
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0066FF)),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        DexoIcon(
                                            imageVector = DexoIcons.ArrowUp,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Send File", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Recent Transfers Header
            if (visibleCompleted.isNotEmpty()) {
                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                    ) {
                        if (isSelectionMode) {
                            Text(
                                "${selectedTransferIds.size} Selected",
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = DexoThemeColors.textPrimary
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            TextButton(
                                onClick = {
                                    if (selectedTransferIds.size == visibleCompleted.size) {
                                        selectedTransferIds.clear()
                                    } else {
                                        selectedTransferIds.clear()
                                        selectedTransferIds.addAll(visibleCompleted.map { it.id })
                                    }
                                }
                            ) {
                                Text(
                                    if (selectedTransferIds.size == visibleCompleted.size) "Deselect All" else "Select All",
                                    fontSize = 12.sp,
                                    color = Color(0xFF0066FF),
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selectedTransferIds.isNotEmpty()) Color(0xFFDC2626) else Color(0xFFCBD5E1))
                                    .clickable(enabled = selectedTransferIds.isNotEmpty()) {
                                        showDeleteConfirmDialog = true
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    "Delete (${selectedTransferIds.size})",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            TextButton(
                                onClick = {
                                    isSelectionMode = false
                                    selectedTransferIds.clear()
                                }
                            ) {
                                Text("Cancel", fontSize = 12.sp, color = DexoThemeColors.textSecondary)
                            }
                        } else {
                            Text(
                                "Recent Transfers",
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                                color = DexoThemeColors.textPrimary
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFFEFF6FF))
                                    .clickable { isSelectionMode = true }
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    "Select",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF0066FF)
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFFFEE2E2))
                                    .clickable { showClearAllConfirmDialog = true }
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    DexoIcon(
                                        imageVector = DexoIcons.Trash,
                                        contentDescription = null,
                                        tint = Color(0xFFDC2626),
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        "Clear All",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFFDC2626)
                                    )
                                }
                            }
                        }
                    }
                }

                items(visibleCompleted) { item ->
                    val isSuccess = item.state == TransferStatus.COMPLETED
                    val ext = item.name.substringAfterLast('.', "")
                    val localFile: File? = item.localFile ?: run {
                        val downloads: File? = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                        if (downloads != null) {
                            val subFile = File(downloads, "DexoLink/${item.name}")
                            if (subFile.exists()) subFile else File(downloads, item.name).takeIf { f: File -> f.exists() }
                        } else null
                    }
                    var showItemMenu by remember { mutableStateOf(false) }

                    Card(
                        colors = CardDefaults.cardColors(containerColor = DexoThemeColors.cardBackground),
                        border = BorderStroke(
                            1.dp,
                            if (selectedTransferIds.contains(item.id)) Color(0xFF0066FF) else DexoThemeColors.border
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = {
                                    if (isSelectionMode) {
                                        if (selectedTransferIds.contains(item.id)) selectedTransferIds.remove(item.id)
                                        else selectedTransferIds.add(item.id)
                                    } else if (localFile != null && localFile.exists()) {
                                        onOpenFile(localFile)
                                    }
                                },
                                onLongClick = {
                                    isSelectionMode = true
                                    if (!selectedTransferIds.contains(item.id)) {
                                        selectedTransferIds.add(item.id)
                                    }
                                }
                            )
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(12.dp)
                        ) {
                            if (isSelectionMode) {
                                Checkbox(
                                    checked = selectedTransferIds.contains(item.id),
                                    onCheckedChange = { checked ->
                                        if (checked) selectedTransferIds.add(item.id) else selectedTransferIds.remove(item.id)
                                    },
                                    colors = CheckboxDefaults.colors(checkedColor = Color(0xFF0066FF))
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                            }

                            if (localFile != null && localFile.exists()) {
                                FileThumbnailOrIcon(file = localFile)
                            } else {
                                FileCategoryIcon(extension = ext)
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    item.name,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    color = DexoThemeColors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    "${formatFileSize(item.size)} • ${formatFileDate(item.startTime)}",
                                    fontSize = 11.sp,
                                    color = DexoThemeColors.textSecondary
                                )
                            }

                            // Status Pill Badge
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (isSuccess) Color(0xFFDCFCE7) else Color(0xFFFEE2E2))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    if (isSuccess) "Completed" else "Failed",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isSuccess) Color(0xFF16A34A) else Color(0xFFDC2626)
                                )
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            if (isSuccess && localFile != null && localFile.exists()) {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(DexoThemeColors.innerContainer)
                                        .clickable { onOpenFile(localFile) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    DexoIcon(
                                        imageVector = DexoIcons.Folder,
                                        contentDescription = "Open File",
                                        tint = DexoThemeColors.textPrimary,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(4.dp))
                            }

                            if (!isSuccess && item.isOutgoing) {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFFEFF6FF))
                                        .clickable { onResumeTransfer(item.id) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    DexoIcon(
                                        imageVector = DexoIcons.Retry,
                                        contentDescription = "Retry",
                                        tint = Color(0xFF0066FF),
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(4.dp))
                            }

                            // 3-dots menu button
                            Box {
                                IconButton(
                                    onClick = { showItemMenu = true },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    DexoIcon(
                                        imageVector = DexoIcons.MoreVert,
                                        contentDescription = "More Options",
                                        tint = DexoThemeColors.textSecondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                DropdownMenu(
                                    expanded = showItemMenu,
                                    onDismissRequest = { showItemMenu = false },
                                    modifier = Modifier.background(DexoThemeColors.cardBackground)
                                ) {
                                    if (localFile != null && localFile.exists()) {
                                        DropdownMenuItem(
                                            text = { Text("Open File", color = DexoThemeColors.textPrimary) },
                                            onClick = {
                                                showItemMenu = false
                                                onOpenFile(localFile)
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Share with All Apps...", color = DexoThemeColors.textPrimary) },
                                            onClick = {
                                                showItemMenu = false
                                                onShareFile(localFile)
                                            }
                                        )
                                    }
                                    if (!isSuccess) {
                                        DropdownMenuItem(
                                            text = { Text("Retry Transfer", color = Color(0xFF0066FF)) },
                                            onClick = {
                                                showItemMenu = false
                                                onResumeTransfer(item.id)
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Delete from History", color = Color(0xFFDC2626)) },
                                        onClick = {
                                            showItemMenu = false
                                            onDeleteTransfer(item.id)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDeleteConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmDialog = false },
            containerColor = DexoThemeColors.surface,
            shape = RoundedCornerShape(20.dp),
            title = { Text("Delete Selected History?", fontWeight = FontWeight.Bold, color = DexoThemeColors.textPrimary) },
            text = {
                Text(
                    "Remove ${selectedTransferIds.size} item(s) from transfer history?\n\nOriginal files on this device and your Mac will NOT be deleted, and paired devices will stay connected.",
                    fontSize = 13.sp,
                    color = DexoThemeColors.textSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteTransfers(selectedTransferIds.toSet())
                        selectedTransferIds.clear()
                        isSelectionMode = false
                        showDeleteConfirmDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                ) {
                    Text("Delete", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmDialog = false }) {
                    Text("Cancel", color = DexoThemeColors.textSecondary)
                }
            }
        )
    }

    if (showClearAllConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearAllConfirmDialog = false },
            containerColor = DexoThemeColors.surface,
            shape = RoundedCornerShape(20.dp),
            title = { Text("Clear All Transfer History?", fontWeight = FontWeight.Bold, color = DexoThemeColors.textPrimary) },
            text = {
                Text(
                    "Clear all transfer history entries?\n\nOriginal files on this device and your Mac will NOT be deleted, and paired devices will stay connected.",
                    fontSize = 13.sp,
                    color = DexoThemeColors.textSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onClearTransfers()
                        selectedTransferIds.clear()
                        isSelectionMode = false
                        showClearAllConfirmDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                ) {
                    Text("Clear All", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearAllConfirmDialog = false }) {
                    Text("Cancel", color = DexoThemeColors.textSecondary)
                }
            }
        )
    }
}

// Settings Tab Screen Content

@Composable
fun DexoLinkBottomNavBar(
    selectedTab: NavTab,
    activeTransfersCount: Int,
    onTabSelected: (NavTab) -> Unit,
    onCenterPlusClick: () -> Unit = {}
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .navigationBarsPadding(),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = DexoThemeColors.surface,
            shape = RoundedCornerShape(36.dp),
            shadowElevation = 14.dp,
            border = BorderStroke(1.dp, DexoThemeColors.border),
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 1. Home
                FloatingNavTabItem(
                    modifier = Modifier.weight(1f),
                    title = "Home",
                    icon = DexoIcons.Home,
                    isSelected = selectedTab == NavTab.HOME,
                    onClick = { onTabSelected(NavTab.HOME) }
                )

                // 2. Files
                FloatingNavTabItem(
                    modifier = Modifier.weight(1f),
                    title = "Files",
                    icon = DexoIcons.Folder,
                    isSelected = selectedTab == NavTab.FILES,
                    onClick = { onTabSelected(NavTab.FILES) }
                )

                // 3. Center Elevated Plus Button
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF2563EB))
                            .clickable { onCenterPlusClick() },
                        contentAlignment = Alignment.Center
                    ) {
                        DexoIcon(
                            imageVector = DexoIcons.Plus,
                            contentDescription = "Send File",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }

                // 4. Transfers
                FloatingNavTabItem(
                    modifier = Modifier.weight(1f),
                    title = "Transfers",
                    icon = DexoIcons.Transfer,
                    isSelected = selectedTab == NavTab.TRANSFERS,
                    badge = if (activeTransfersCount > 0) activeTransfersCount.toString() else null,
                    onClick = { onTabSelected(NavTab.TRANSFERS) }
                )

                // 5. Settings
                FloatingNavTabItem(
                    modifier = Modifier.weight(1f),
                    title = "Settings",
                    icon = DexoIcons.Settings,
                    isSelected = selectedTab == NavTab.SETTINGS,
                    onClick = { onTabSelected(NavTab.SETTINGS) }
                )
            }
        }
    }
}

@Composable
fun FloatingNavTabItem(
    title: String,
    icon: ImageVector,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    badge: String? = null,
    onClick: () -> Unit
) {
    val activeColor = if (DexoThemeColors.isDark) Color(0xFF5B9DFF) else Color(0xFF2563EB)
    val inactiveColor = DexoThemeColors.textSecondary
    val color = if (isSelected) activeColor else inactiveColor

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .padding(vertical = 6.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            DexoIcon(
                imageVector = icon,
                contentDescription = title,
                tint = color,
                modifier = Modifier.size(22.dp)
            )
            if (badge != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 8.dp, y = (-4).dp)
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFEF4444)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        badge,
                        color = Color.White,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            title,
            fontSize = 11.sp,
            maxLines = 1,
            softWrap = false,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            color = color
        )
    }
}


fun formatFileSize(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt()
    val group = digitGroups.coerceIn(0, units.size - 1)
    return String.format(Locale.US, "%.1f %s", bytes / Math.pow(1024.0, group.toDouble()), units[group])
}

fun formatSpeed(bytesPerSec: Double): String {
    if (bytesPerSec <= 0) return "0 KB/s"
    val mb = bytesPerSec / (1024.0 * 1024.0)
    return if (mb >= 1.0) {
        String.format(Locale.US, "%.1f MB/s", mb)
    } else {
        String.format(Locale.US, "%.0f KB/s", bytesPerSec / 1024.0)
    }
}

fun formatEta(seconds: Long): String {
    if (seconds <= 0L) return "00:00:00"
    return if (seconds < 60L) {
        String.format(Locale.US, "00:00:%02d", seconds)
    } else if (seconds < 3600L) {
        val m = seconds / 60L
        val s = seconds % 60L
        String.format(Locale.US, "00:%02d:%02d", m, s)
    } else {
        val h = seconds / 3600L
        val m = (seconds % 3600L) / 60L
        val s = seconds % 60L
        String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    }
}

fun formatFileDate(timestamp: Long): String {
    if (timestamp <= 0L) return "Recent"
    val now = Calendar.getInstance()
    val fileCal = Calendar.getInstance().apply { timeInMillis = timestamp }
    val timeFormat = SimpleDateFormat("hh:mm a", Locale.getDefault())
    val dateFormat = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())

    val isSameDay = now.get(Calendar.YEAR) == fileCal.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) == fileCal.get(Calendar.DAY_OF_YEAR)
    val isYesterday = now.get(Calendar.YEAR) == fileCal.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) - fileCal.get(Calendar.DAY_OF_YEAR) == 1

    return when {
        isSameDay -> "Today, ${timeFormat.format(Date(timestamp))}"
        isYesterday -> "Yesterday, ${timeFormat.format(Date(timestamp))}"
        else -> dateFormat.format(Date(timestamp))
    }
}

// Clipboard History Dialog

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ClipboardHistoryDialog(
    history: List<ClipboardHistoryItem>,
    onDismiss: () -> Unit,
    onDeleteItem: (String) -> Unit,
    onDeleteItems: (Set<String>) -> Unit,
    onClearHistory: () -> Unit
) {
    val context = LocalContext.current
    var isSelectionMode by remember { mutableStateOf(false) }
    val selectedIds = remember { mutableStateListOf<String>() }
    var showDeleteConfirmDialog by remember { mutableStateOf(false) }
    var showClearAllConfirmDialog by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.85f),
            shape = RoundedCornerShape(20.dp),
            color = DexoThemeColors.cardBackground,
            shadowElevation = 8.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(20.dp)
            ) {
                // Header
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "Clipboard History",
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = DexoThemeColors.textPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color(0xFFEFF6FF))
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            "${history.size}",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF0066FF)
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                        DexoIcon(
                            imageVector = DexoIcons.Close,
                            contentDescription = "Close",
                            tint = DexoThemeColors.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Toolbar / Selection Mode Row
                if (history.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                    ) {
                        if (isSelectionMode) {
                            Text(
                                "${selectedIds.size} Selected",
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = DexoThemeColors.textPrimary
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            TextButton(
                                onClick = {
                                    if (selectedIds.size == history.size) {
                                        selectedIds.clear()
                                    } else {
                                        selectedIds.clear()
                                        selectedIds.addAll(history.map { it.id })
                                    }
                                }
                            ) {
                                Text(
                                    if (selectedIds.size == history.size) "Deselect All" else "Select All",
                                    fontSize = 12.sp,
                                    color = Color(0xFF0066FF),
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selectedIds.isNotEmpty()) Color(0xFFDC2626) else Color(0xFFCBD5E1))
                                    .clickable(enabled = selectedIds.isNotEmpty()) {
                                        showDeleteConfirmDialog = true
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    "Delete (${selectedIds.size})",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            TextButton(
                                onClick = {
                                    isSelectionMode = false
                                    selectedIds.clear()
                                }
                            ) {
                                Text("Cancel", fontSize = 12.sp, color = DexoThemeColors.textSecondary)
                            }
                        } else {
                            Text(
                                "Recent copied items",
                                fontSize = 12.sp,
                                color = DexoThemeColors.textSecondary
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFFEFF6FF))
                                    .clickable { isSelectionMode = true }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    "Select",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF0066FF)
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFFFEE2E2))
                                    .clickable { showClearAllConfirmDialog = true }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    DexoIcon(
                                        imageVector = DexoIcons.Trash,
                                        contentDescription = null,
                                        tint = Color(0xFFDC2626),
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        "Clear All",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFFDC2626)
                                    )
                                }
                            }
                        }
                    }
                    Divider(color = DexoThemeColors.border, modifier = Modifier.padding(vertical = 4.dp))
                }

                if (history.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFFEFF6FF)),
                                contentAlignment = Alignment.Center
                            ) {
                                DexoIcon(
                                    imageVector = DexoIcons.Clipboard,
                                    contentDescription = null,
                                    tint = Color(0xFF0066FF),
                                    modifier = Modifier.size(32.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                "No clipboard history yet",
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = DexoThemeColors.textPrimary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                "Text and snippets synced between your phone and Mac will appear here.",
                                fontSize = 12.sp,
                                color = DexoThemeColors.textSecondary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 24.dp)
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(history, key = { it.id }) { item ->
                            Card(
                                colors = CardDefaults.cardColors(containerColor = DexoThemeColors.innerContainer),
                                border = BorderStroke(
                                    1.dp,
                                    if (selectedIds.contains(item.id)) Color(0xFF0066FF) else DexoThemeColors.border
                                ),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .combinedClickable(
                                        onClick = {
                                            if (isSelectionMode) {
                                                if (selectedIds.contains(item.id)) selectedIds.remove(item.id)
                                                else selectedIds.add(item.id)
                                            }
                                        },
                                        onLongClick = {
                                            isSelectionMode = true
                                            if (!selectedIds.contains(item.id)) selectedIds.add(item.id)
                                        }
                                    )
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (isSelectionMode) {
                                            Checkbox(
                                                checked = selectedIds.contains(item.id),
                                                onCheckedChange = { checked ->
                                                    if (checked) selectedIds.add(item.id) else selectedIds.remove(item.id)
                                                },
                                                colors = CheckboxDefaults.colors(checkedColor = Color(0xFF0066FF))
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                        }

                                        // Direction Pill
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(if (item.isOutgoing) Color(0xFFEFF6FF) else Color(0xFFDCFCE7))
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                if (item.isOutgoing) "Sent to Mac" else "From Mac",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (item.isOutgoing) Color(0xFF0066FF) else Color(0xFF16A34A)
                                            )
                                        }

                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            formatFileDate(item.timestamp),
                                            fontSize = 10.sp,
                                            color = DexoThemeColors.textSecondary
                                        )

                                        Spacer(modifier = Modifier.weight(1f))

                                        // Copy action button
                                        Box(
                                            modifier = Modifier
                                                .size(28.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(DexoThemeColors.cardBackground)
                                                .clickable {
                                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("DexoLink", item.text))
                                                    Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            DexoIcon(
                                                imageVector = DexoIcons.Clipboard,
                                                contentDescription = "Copy",
                                                tint = Color(0xFF0066FF),
                                                modifier = Modifier.size(13.dp)
                                            )
                                        }

                                        Spacer(modifier = Modifier.width(6.dp))

                                        // Delete single action button
                                        Box(
                                            modifier = Modifier
                                                .size(28.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(Color(0xFFFEE2E2))
                                                .clickable { onDeleteItem(item.id) },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            DexoIcon(
                                                imageVector = DexoIcons.Trash,
                                                contentDescription = "Delete",
                                                tint = Color(0xFFDC2626),
                                                modifier = Modifier.size(13.dp)
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(8.dp))

                                    Text(
                                        text = item.text,
                                        fontSize = 12.sp,
                                        color = DexoThemeColors.textPrimary,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Safety Note Footnote
                Text(
                    "Deleting history removes entries from this log. Your active pairing and files are unaffected.",
                    fontSize = 11.sp,
                    color = DexoThemeColors.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    if (showDeleteConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmDialog = false },
            containerColor = DexoThemeColors.cardBackground,
            title = { Text("Delete Selected Items?", fontWeight = FontWeight.Bold, color = DexoThemeColors.textPrimary) },
            text = {
                Text(
                    "Delete ${selectedIds.size} clipboard history item(s)? Original files and paired devices are not affected.",
                    fontSize = 13.sp,
                    color = DexoThemeColors.textSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteItems(selectedIds.toSet())
                        selectedIds.clear()
                        isSelectionMode = false
                        showDeleteConfirmDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                ) {
                    Text("Delete", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmDialog = false }) {
                    Text("Cancel", color = DexoThemeColors.textSecondary)
                }
            }
        )
    }

    if (showClearAllConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearAllConfirmDialog = false },
            containerColor = DexoThemeColors.cardBackground,
            title = { Text("Clear Clipboard History?", fontWeight = FontWeight.Bold, color = DexoThemeColors.textPrimary) },
            text = {
                Text(
                    "Clear all clipboard history entries? This only removes saved snippets from history.",
                    fontSize = 13.sp,
                    color = DexoThemeColors.textSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onClearHistory()
                        selectedIds.clear()
                        isSelectionMode = false
                        showClearAllConfirmDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                ) {
                    Text("Clear All", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearAllConfirmDialog = false }) {
                    Text("Cancel", color = DexoThemeColors.textSecondary)
                }
            }
        )
    }
}

// DexoLink Continuity: Handoff to Mac Dialog
@Composable
fun HandoffToMacDialog(
    onDismiss: () -> Unit,
    onSend: (com.macdroid.continuity.ContinuityActivity) -> Unit
) {
    var activityType by remember { mutableStateOf("webpage") }
    var title by remember { mutableStateOf("") }
    var urlOrPath by remember { mutableStateOf("") }
    var position by remember { mutableStateOf(1) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = DexoThemeColors.cardBackground,
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .padding(vertical = 16.dp),
            shadowElevation = 8.dp
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF06B6D4)),
                        contentAlignment = Alignment.Center
                    ) {
                        DexoIcon(
                            imageVector = DexoIcons.Send,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Continue on Mac",
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                            color = DexoThemeColors.textPrimary
                        )
                        Text(
                            "Seamlessly handoff activity to your Mac",
                            fontSize = 11.sp,
                            color = DexoThemeColors.textSecondary
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Type selector row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val types = listOf(
                        "webpage" to "Webpage",
                        "pdf" to "PDF",
                        "presentation" to "Slide",
                        "document" to "Doc"
                    )
                    types.forEach { (typeKey, typeLabel) ->
                        val isSelected = activityType == typeKey
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSelected) Color(0xFF06B6D4) else DexoThemeColors.innerContainer,
                            modifier = Modifier
                                .weight(1f)
                                .clickable { activityType = typeKey }
                        ) {
                            Text(
                                text = typeLabel,
                                fontSize = 11.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) Color.White else DexoThemeColors.textSecondary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Text("Title", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = DexoThemeColors.textPrimary)
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    placeholder = {
                        Text(
                            if (activityType == "pdf") "e.g. DexoLink Guide.pdf" else "e.g. Wikipedia article",
                            fontSize = 13.sp
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                )

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    if (activityType == "webpage") "Web URL" else "File URL / Name",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DexoThemeColors.textPrimary
                )
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedTextField(
                    value = urlOrPath,
                    onValueChange = { urlOrPath = it },
                    placeholder = { Text("https://example.com/page", fontSize = 13.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                )

                if (activityType == "pdf" || activityType == "presentation" || activityType == "document") {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (activityType == "presentation") "Slide Number" else "Page Number",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DexoThemeColors.textPrimary
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { if (position > 1) position-- }) {
                                Text("-", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = DexoThemeColors.textPrimary)
                            }
                            Text(
                                "$position",
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                color = DexoThemeColors.textPrimary,
                                modifier = Modifier.padding(horizontal = 8.dp)
                            )
                            IconButton(onClick = { position++ }) {
                                Text("+", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = DexoThemeColors.textPrimary)
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        border = BorderStroke(1.dp, DexoThemeColors.border),
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Cancel", color = DexoThemeColors.textSecondary)
                    }
                    Button(
                        onClick = {
                            val trimmedUrl = urlOrPath.trim()
                            val resolvedTitle = title.trim().ifEmpty {
                                Uri.parse(trimmedUrl).lastPathSegment ?: "DexoLink Activity"
                            }
                            val act = com.macdroid.continuity.ContinuityActivity(
                                activityId = UUID.randomUUID().toString(),
                                activityType = activityType,
                                title = resolvedTitle,
                                subtitle = if (activityType == "webpage") (Uri.parse(trimmedUrl).host ?: "") else "Page $position",
                                url = trimmedUrl,
                                contentPayload = null,
                                position = position,
                                progress = 0.0,
                                timestamp = System.currentTimeMillis(),
                                sourceDevice = Build.MODEL ?: "Android Phone"
                            )
                            onSend(act)
                        },
                        enabled = urlOrPath.isNotBlank(),
                        modifier = Modifier.weight(1.3f),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF06B6D4))
                    ) {
                        Text("Continue on Mac", fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
            }
        }
    }
}

