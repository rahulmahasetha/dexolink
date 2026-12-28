package com.macdroid.ui

import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Clean, minimal, professional vector icon design system for DexoLink Android.
 * Designed on a 24x24 grid with standard 2dp stroke, rounded caps, and consistent visual weight.
 */
object DexoIcons {

    private fun strokedIcon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector {
        return ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply(block).build()
    }

    // Core Navigation & Tabs
    val Home: ImageVector = strokedIcon("Home") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(3f, 10f)
            lineTo(12f, 3f)
            lineTo(21f, 10f)
            lineTo(21f, 20f)
            curveTo(21f, 20.6f, 20.6f, 21f, 20f, 21f)
            lineTo(4f, 21f)
            curveTo(3.4f, 21f, 3f, 20.6f, 3f, 20f)
            close()
            moveTo(9f, 21f)
            lineTo(9f, 14f)
            lineTo(15f, 14f)
            lineTo(15f, 21f)
        }
    }
    val Folder: ImageVector = strokedIcon("Folder") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(3f, 7f)
            curveTo(3f, 5.9f, 3.9f, 5f, 5f, 5f)
            lineTo(10f, 5f)
            lineTo(12f, 7f)
            lineTo(19f, 7f)
            curveTo(20.1f, 7f, 21f, 7.9f, 21f, 9f)
            lineTo(21f, 18f)
            curveTo(21f, 19.1f, 20.1f, 20f, 19f, 20f)
            lineTo(5f, 20f)
            curveTo(3.9f, 20f, 3f, 19.1f, 3f, 18f)
            close()
        }
    }
    val Transfer: ImageVector = strokedIcon("Transfer") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(7f, 4f)
            lineTo(7f, 18f)
            moveTo(3.5f, 14.5f)
            lineTo(7f, 18f)
            lineTo(10.5f, 14.5f)
            moveTo(17f, 20f)
            lineTo(17f, 6f)
            moveTo(13.5f, 9.5f)
            lineTo(17f, 6f)
            lineTo(20.5f, 9.5f)
        }
    }
    val Settings: ImageVector = run {
        val gearPath = PathParser().parsePathString(
            "M10.14 4.53L10.33 2.04L13.67 2.04L13.86 4.53A7.7 7.7 0 0 1 15.97 5.40L17.87 3.78L20.22 6.13L18.60 8.03A7.7 7.7 0 0 1 19.47 10.14L21.96 10.33L21.96 13.67L19.47 13.86A7.7 7.7 0 0 1 18.60 15.97L20.22 17.87L17.87 20.22L15.97 18.60A7.7 7.7 0 0 1 13.86 19.47L13.67 21.96L10.33 21.96L10.14 19.47A7.7 7.7 0 0 1 8.03 18.60L6.13 20.22L3.78 17.87L5.40 15.97A7.7 7.7 0 0 1 4.53 13.86L2.04 13.67L2.04 10.33L4.53 10.14A7.7 7.7 0 0 1 5.40 8.03L3.78 6.13L6.13 3.78L8.03 5.40A7.7 7.7 0 0 1 10.14 4.53Z"
        ).toNodes()
        val hubPath = PathParser().parsePathString(
            "M12 16.2a4.2 4.2 0 1 0 0-8.4 4.2 4.2 0 0 0 0 8.4z"
        ).toNodes()

        ImageVector.Builder(
            name = "Settings",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).addPath(
            pathData = gearPath,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ).addPath(
            pathData = hubPath,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ).build()
    }

    val Sliders: ImageVector = strokedIcon("Sliders") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(4f, 7f)
            lineTo(13f, 7f)
            moveTo(17f, 7f)
            lineTo(20f, 7f)
            moveTo(4f, 17f)
            lineTo(7f, 17f)
            moveTo(11f, 17f)
            lineTo(20f, 17f)
            moveTo(13f, 7f)
            arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 17f, 7f)
            arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 13f, 7f)
            moveTo(7f, 17f)
            arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 11f, 17f)
            arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 7f, 17f)
        }
    }
    val Warning: ImageVector = strokedIcon("Warning") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(12f, 4f)
            lineTo(3f, 19.5f)
            lineTo(21f, 19.5f)
            close()
            moveTo(12f, 10f)
            lineTo(12f, 13.5f)
            moveTo(12f, 16.5f)
            lineTo(12.01f, 16.5f)
        }
    }

    /** Icon drawn as 1.8-wide lines from SVG path data. */
    private fun lineIcon(name: String, vararg paths: String): ImageVector =
        ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
            for (data in paths) {
                addPath(
                    pathData = PathParser().parsePathString(data).toNodes(),
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 1.8f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round
                )
            }
        }.build()

    // Home shortcuts
    val Upload: ImageVector = lineIcon(
        "Upload",
        "M12 15.5V4M7.5 8.5L12 4L16.5 8.5",
        "M4 15V18.5A1.5 1.5 0 0 0 5.5 20H18.5A1.5 1.5 0 0 0 20 18.5V15"
    )
    val ClipboardSend: ImageVector = lineIcon(
        "ClipboardSend",
        "M7.5 4.5H16.5A2.5 2.5 0 0 1 19 7V19A2.5 2.5 0 0 1 16.5 21.5H7.5A2.5 2.5 0 0 1 5 19V7A2.5 2.5 0 0 1 7.5 4.5Z",
        "M10.2 2.5H13.8A1.2 1.2 0 0 1 15 3.7V5.3A1.2 1.2 0 0 1 13.8 6.5H10.2A1.2 1.2 0 0 1 9 5.3V3.7A1.2 1.2 0 0 1 10.2 2.5Z",
        "M12 17V11M9.5 13.2L12 10.7L14.5 13.2"
    )
    val MirrorScreen: ImageVector = lineIcon(
        "MirrorScreen",
        "M5 5H9.5A2 2 0 0 1 11.5 7V17.5A2 2 0 0 1 9.5 19.5H5A2 2 0 0 1 3 17.5V7A2 2 0 0 1 5 5Z",
        "M14.5 9.5L17 12L14.5 14.5M17 12H14.5",
        "M20.5 6V18"
    )
    val PhoneControl: ImageVector = lineIcon(
        "PhoneControl",
        "M10 21.5H6.5A2.5 2.5 0 0 1 4 19V5A2.5 2.5 0 0 1 6.5 2.5H12.5A2.5 2.5 0 0 1 15 5V8.5",
        "M11.5 11.5L20.5 14.9L16.6 16.5L15 20.4Z"
    )

    // Actions & Navigation
    val ArrowBack: ImageVector = strokedIcon("ArrowBack") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(19f, 12f)
            lineTo(5f, 12f)
            moveTo(11f, 6f)
            lineTo(5f, 12f)
            lineTo(11f, 18f)
        }
    }
    val Close: ImageVector = strokedIcon("Close") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(6f, 6f)
            lineTo(18f, 18f)
            moveTo(18f, 6f)
            lineTo(6f, 18f)
        }
    }
    val ChevronRight: ImageVector = strokedIcon("ChevronRight") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(9f, 6f)
            lineTo(15f, 12f)
            lineTo(9f, 18f)
        }
    }
    val Bell: ImageVector = strokedIcon("Bell") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(18f, 16f)
            lineTo(18f, 11f)
            curveTo(18f, 7.7f, 15.3f, 5f, 12f, 5f)
            curveTo(8.7f, 5f, 6f, 7.7f, 6f, 11f)
            lineTo(6f, 16f)
            lineTo(4f, 18f)
            lineTo(20f, 18f)
            close()
            moveTo(10f, 19f)
            curveTo(10f, 20.1f, 10.9f, 21f, 12f, 21f)
            curveTo(13.1f, 21f, 14f, 20.1f, 14f, 19f)
        }
    }
    val Trash: ImageVector = strokedIcon("Trash") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(4f, 7f); lineTo(20f, 7f)
            moveTo(10f, 11f); lineTo(10f, 17f)
            moveTo(14f, 11f); lineTo(14f, 17f)
            moveTo(6f, 7f)
            lineTo(7f, 19f)
            curveTo(7f, 20.1f, 7.9f, 21f, 9f, 21f)
            lineTo(15f, 21f)
            curveTo(16.1f, 21f, 17f, 20.1f, 17f, 19f)
            lineTo(18f, 7f)
            moveTo(9f, 7f)
            lineTo(9f, 4f)
            curveTo(9f, 3.4f, 9.4f, 3f, 10f, 3f)
            lineTo(14f, 3f)
            curveTo(14.6f, 3f, 15f, 3.4f, 15f, 4f)
            lineTo(15f, 7f)
        }
    }
    val Search: ImageVector = strokedIcon("Search") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(11f, 18f)
            curveTo(14.9f, 18f, 18f, 14.9f, 18f, 11f)
            curveTo(18f, 7.1f, 14.9f, 4f, 11f, 4f)
            curveTo(7.1f, 4f, 4f, 7.1f, 4f, 11f)
            curveTo(4f, 14.9f, 7.1f, 18f, 11f, 18f)
            close()
            moveTo(16f, 16f)
            lineTo(21f, 21f)
        }
    }
    val Edit: ImageVector = strokedIcon("Edit") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(18.5f, 2.5f)
            curveTo(19.3f, 1.7f, 20.7f, 1.7f, 21.5f, 2.5f)
            curveTo(22.3f, 3.3f, 22.3f, 4.7f, 21.5f, 5.5f)
            lineTo(8.5f, 18.5f)
            lineTo(3f, 21f)
            lineTo(5.5f, 15.5f)
            close()
            moveTo(15f, 6f)
            lineTo(18f, 9f)
        }
    }
    val Check: ImageVector = strokedIcon("Check") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(4f, 12f)
            lineTo(9.5f, 17f)
            lineTo(20f, 6.5f)
        }
    }
    val Send: ImageVector = strokedIcon("Send") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(22f, 2f)
            lineTo(11f, 13f)
            moveTo(22f, 2f)
            lineTo(15f, 22f)
            lineTo(11f, 13f)
            lineTo(2f, 9f)
            close()
        }
    }
    val Play: ImageVector = ImageVector.Builder(
        name = "Play",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(7f, 5f)
            lineTo(19f, 12f)
            lineTo(7f, 19f)
            close()
        }
    }.build()
    val Pause: ImageVector = strokedIcon("Pause") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 3.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(8f, 5f); lineTo(8f, 19f)
            moveTo(16f, 5f); lineTo(16f, 19f)
        }
    }
    val MoreVert: ImageVector = ImageVector.Builder(
        name = "MoreVert",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(12f, 6f)
            curveTo(13f, 6f, 13.8f, 5.2f, 13.8f, 4.2f)
            curveTo(13.8f, 3.2f, 13f, 2.4f, 12f, 2.4f)
            curveTo(11f, 2.4f, 10.2f, 3.2f, 10.2f, 4.2f)
            curveTo(10.2f, 5.2f, 11f, 6f, 12f, 6f)
            close()
            moveTo(12f, 13.8f)
            curveTo(13f, 13.8f, 13.8f, 13f, 13.8f, 12f)
            curveTo(13.8f, 11f, 13f, 10.2f, 12f, 10.2f)
            curveTo(11f, 10.2f, 10.2f, 11f, 10.2f, 12f)
            curveTo(10.2f, 13f, 11f, 13.8f, 12f, 13.8f)
            close()
            moveTo(12f, 21.6f)
            curveTo(13f, 21.6f, 13.8f, 20.8f, 13.8f, 19.8f)
            curveTo(13.8f, 18.8f, 13f, 18f, 12f, 18f)
            curveTo(11f, 18f, 10.2f, 18.8f, 10.2f, 19.8f)
            curveTo(10.2f, 20.8f, 11f, 21.6f, 12f, 21.6f)
            close()
        }
    }.build()
    val ArrowUp: ImageVector = strokedIcon("ArrowUp") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(12f, 19f)
            lineTo(12f, 5f)
            moveTo(5f, 12f)
            lineTo(12f, 5f)
            lineTo(19f, 12f)
        }
    }
    val ArrowDown: ImageVector = strokedIcon("ArrowDown") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(12f, 5f)
            lineTo(12f, 19f)
            moveTo(5f, 12f)
            lineTo(12f, 19f)
            lineTo(19f, 12f)
        }
    }
    val Retry: ImageVector = strokedIcon("Retry") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(4f, 12f)
            curveTo(4f, 7.6f, 7.6f, 4f, 12f, 4f)
            curveTo(15.5f, 4f, 18.5f, 6.2f, 19.5f, 9.5f)
            moveTo(20f, 4f); lineTo(19.5f, 9.5f); lineTo(14f, 9f)
            moveTo(20f, 12f)
            curveTo(20f, 16.4f, 16.4f, 20f, 12f, 20f)
            curveTo(8.5f, 20f, 5.5f, 17.8f, 4.5f, 14.5f)
            moveTo(4f, 20f); lineTo(4.5f, 14.5f); lineTo(10f, 15f)
        }
    }

    // Features & Device Status
    val Clipboard: ImageVector = strokedIcon("Clipboard") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(16f, 4f)
            lineTo(18f, 4f)
            curveTo(19.1f, 4f, 20f, 4.9f, 20f, 6f)
            lineTo(20f, 20f)
            curveTo(20f, 21.1f, 19.1f, 22f, 18f, 22f)
            lineTo(6f, 22f)
            curveTo(4.9f, 22f, 4f, 21.1f, 4f, 20f)
            lineTo(4f, 6f)
            curveTo(4f, 4.9f, 4.9f, 4f, 6f, 4f)
            lineTo(8f, 4f)
            moveTo(8f, 4f)
            curveTo(8f, 2.9f, 8.9f, 2f, 10f, 2f)
            lineTo(14f, 2f)
            curveTo(15.1f, 2f, 16f, 2.9f, 16f, 4f)
            close()
            moveTo(8f, 11f); lineTo(16f, 11f)
            moveTo(8f, 15f); lineTo(14f, 15f)
        }
    }
    val History: ImageVector = strokedIcon("History") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(12f, 21f)
            curveTo(17f, 21f, 21f, 17f, 21f, 12f)
            curveTo(21f, 7f, 17f, 3f, 12f, 3f)
            curveTo(7f, 3f, 3f, 7f, 3f, 12f)
            curveTo(3f, 17f, 7f, 21f, 12f, 21f)
            close()
            moveTo(12f, 7f)
            lineTo(12f, 12f)
            lineTo(16f, 14f)
        }
    }
    val Link: ImageVector = strokedIcon("Link") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(10f, 13f)
            curveTo(9.4f, 13.6f, 8.5f, 14f, 7.5f, 14f)
            curveTo(5.6f, 14f, 4f, 12.4f, 4f, 10.5f)
            curveTo(4f, 8.6f, 5.6f, 7f, 7.5f, 7f)
            lineTo(10f, 7f)
            moveTo(14f, 11f)
            curveTo(14.6f, 10.4f, 15.5f, 10f, 16.5f, 10f)
            curveTo(18.4f, 10f, 20f, 11.6f, 20f, 13.5f)
            curveTo(20f, 15.4f, 18.4f, 17f, 16.5f, 17f)
            lineTo(14f, 17f)
            moveTo(8f, 12f)
            lineTo(16f, 12f)
        }
    }
    val Sync: ImageVector = strokedIcon("Sync") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(21f, 12f)
            curveTo(21f, 7.03f, 16.97f, 3f, 12f, 3f)
            curveTo(8.13f, 3f, 4.88f, 5.43f, 3.65f, 8.9f)
            moveTo(3f, 3f); lineTo(3.65f, 8.9f); lineTo(9.5f, 8.5f)
            moveTo(3f, 12f)
            curveTo(3f, 16.97f, 7.03f, 21f, 12f, 21f)
            curveTo(15.87f, 21f, 19.12f, 18.57f, 20.35f, 15.1f)
            moveTo(21f, 21f); lineTo(20.35f, 15.1f); lineTo(14.5f, 15.5f)
        }
    }
    val Wifi: ImageVector = strokedIcon("Wifi") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(2f, 8.5f)
            curveTo(8f, 3.5f, 16f, 3.5f, 22f, 8.5f)
            moveTo(5.5f, 12.5f)
            curveTo(9.5f, 9f, 14.5f, 9f, 18.5f, 12.5f)
            moveTo(9f, 16.5f)
            curveTo(10.8f, 15f, 13.2f, 15f, 15f, 16.5f)
            moveTo(12f, 20f)
            lineTo(12.01f, 20f)
        }
    }
    val WifiOff: ImageVector = strokedIcon("WifiOff") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(2f, 2f)
            lineTo(22f, 22f)
            moveTo(8.5f, 5f)
            curveTo(12.5f, 3.5f, 17f, 4f, 22f, 8.5f)
            moveTo(14f, 9.5f)
            curveTo(15.5f, 10.5f, 17f, 11.5f, 18.5f, 12.5f)
            moveTo(2f, 8.5f)
            curveTo(4f, 6.8f, 6.2f, 5.8f, 8.5f, 5f)
            moveTo(9.5f, 15.5f)
            curveTo(10.2f, 15.1f, 11.1f, 15f, 12f, 15f)
            curveTo(13.2f, 15f, 14.2f, 15.5f, 15f, 16.5f)
            moveTo(12f, 20f)
            lineTo(12.01f, 20f)
        }
    }
    val Antenna: ImageVector = strokedIcon("Antenna") {
        path(
            fill = SolidColor(Color.Black)
        ) {
            moveTo(10f, 10.5f)
            curveTo(10f, 9.4f, 10.9f, 8.5f, 12f, 8.5f)
            curveTo(13.1f, 8.5f, 14f, 9.4f, 14f, 10.5f)
            curveTo(14f, 11.6f, 13.1f, 12.5f, 12f, 12.5f)
            curveTo(10.9f, 12.5f, 10f, 11.6f, 10f, 10.5f)
            close()
        }
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(12f, 12.5f)
            lineTo(12f, 21f)
            moveTo(8.18f, 6.68f)
            arcTo(5.4f, 5.4f, 0f, false, false, 8.18f, 14.32f)
            moveTo(15.82f, 6.68f)
            arcTo(5.4f, 5.4f, 0f, false, true, 15.82f, 14.32f)
            moveTo(5.64f, 4.14f)
            arcTo(9.0f, 9.0f, 0f, false, false, 5.64f, 16.86f)
            moveTo(18.36f, 4.14f)
            arcTo(9.0f, 9.0f, 0f, false, true, 18.36f, 16.86f)
        }
    }
    val Flash: ImageVector = strokedIcon("Flash") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(13f, 2f)
            lineTo(4f, 13f)
            lineTo(11f, 13f)
            lineTo(10f, 22f)
            lineTo(20f, 10f)
            lineTo(13f, 10f)
            close()
        }
    }
    val Shield: ImageVector = strokedIcon("Shield") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(12f, 2f)
            lineTo(20f, 5f)
            lineTo(20f, 11f)
            curveTo(20f, 16.5f, 16.6f, 20.7f, 12f, 22f)
            curveTo(7.4f, 20.7f, 4f, 16.5f, 4f, 11f)
            lineTo(4f, 5f)
            close()
        }
    }
    val Lock: ImageVector = strokedIcon("Lock") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(5f, 11f)
            curveTo(5f, 9.9f, 5.9f, 9f, 7f, 9f)
            lineTo(17f, 9f)
            curveTo(18.1f, 9f, 19f, 9.9f, 19f, 11f)
            lineTo(19f, 19f)
            curveTo(19f, 20.1f, 18.1f, 21f, 17f, 21f)
            lineTo(7f, 21f)
            curveTo(5.9f, 21f, 5f, 20.1f, 5f, 19f)
            close()
            moveTo(8f, 9f)
            lineTo(8f, 6f)
            curveTo(8f, 3.8f, 9.8f, 2f, 12f, 2f)
            curveTo(14.2f, 2f, 16f, 3.8f, 16f, 6f)
            lineTo(16f, 9f)
            moveTo(12f, 13.5f)
            lineTo(12f, 16.5f)
        }
    }
    val Key: ImageVector = strokedIcon("Key") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(21f, 2f)
            lineTo(10.5f, 12.5f)
            moveTo(14.5f, 8.5f)
            lineTo(18.5f, 12.5f)
            moveTo(12.5f, 10.5f)
            lineTo(15.5f, 13.5f)
            moveTo(7.5f, 19.5f)
            curveTo(9.7f, 19.5f, 11.5f, 17.7f, 11.5f, 15.5f)
            curveTo(11.5f, 13.3f, 9.7f, 11.5f, 7.5f, 11.5f)
            curveTo(5.3f, 11.5f, 3.5f, 13.3f, 3.5f, 15.5f)
            curveTo(3.5f, 17.7f, 5.3f, 19.5f, 7.5f, 19.5f)
            close()
        }
    }
    val DeviceMac: ImageVector = strokedIcon("DeviceMac") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(4f, 5f)
            curveTo(4f, 4.4f, 4.4f, 4f, 5f, 4f)
            lineTo(19f, 4f)
            curveTo(19.6f, 4f, 20f, 4.4f, 20f, 5f)
            lineTo(20f, 15f)
            lineTo(4f, 15f)
            close()
            moveTo(2f, 18f)
            lineTo(22f, 18f)
            moveTo(9f, 18f)
            lineTo(15f, 18f)
        }
    }
    val DevicePhone: ImageVector = strokedIcon("DevicePhone") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(6f, 4f)
            curveTo(6f, 2.9f, 6.9f, 2f, 8f, 2f)
            lineTo(16f, 2f)
            curveTo(17.1f, 2f, 18f, 2.9f, 18f, 4f)
            lineTo(18f, 20f)
            curveTo(18f, 21.1f, 17.1f, 22f, 16f, 22f)
            lineTo(8f, 22f)
            curveTo(6.9f, 22f, 6f, 21.1f, 6f, 20f)
            close()
            moveTo(11f, 18.5f)
            lineTo(13f, 18.5f)
        }
    }
    val Disconnect: ImageVector = strokedIcon("Disconnect") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(9f, 3f); lineTo(9f, 7f)
            moveTo(15f, 3f); lineTo(15f, 7f)
            moveTo(6f, 7f); lineTo(18f, 7f)
            lineTo(17f, 13f)
            curveTo(17f, 15.2f, 15.2f, 17f, 13f, 17f)
            lineTo(11f, 17f)
            curveTo(8.8f, 17f, 7f, 15.2f, 7f, 13f)
            close()
            moveTo(12f, 17f); lineTo(12f, 21f)
        }
    }
    val Globe: ImageVector = strokedIcon("Globe") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(12f, 21f)
            curveTo(17f, 21f, 21f, 17f, 21f, 12f)
            curveTo(21f, 7f, 17f, 3f, 12f, 3f)
            curveTo(7f, 3f, 3f, 7f, 3f, 12f)
            curveTo(3f, 17f, 7f, 21f, 12f, 21f)
            close()
            moveTo(3f, 12f); lineTo(21f, 12f)
            moveTo(12f, 3f)
            curveTo(15f, 7f, 15f, 17f, 12f, 21f)
            curveTo(9f, 17f, 9f, 7f, 12f, 3f)
        }
    }
    val Message: ImageVector = strokedIcon("Message") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(21f, 11.5f)
            curveTo(21f, 6.8f, 17f, 3f, 12f, 3f)
            curveTo(7f, 3f, 3f, 6.8f, 3f, 11.5f)
            curveTo(3f, 14.1f, 4.3f, 16.4f, 6.4f, 17.9f)
            lineTo(5f, 21f)
            lineTo(9.5f, 19.5f)
            curveTo(10.3f, 19.8f, 11.1f, 20f, 12f, 20f)
            curveTo(17f, 20f, 21f, 16.2f, 21f, 11.5f)
            close()
        }
    }

    // File Category Minimalist Icons
    val CategoryImage: ImageVector = strokedIcon("CategoryImage") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(4f, 5f)
            curveTo(4f, 4.4f, 4.4f, 4f, 5f, 4f)
            lineTo(19f, 4f)
            curveTo(19.6f, 4f, 20f, 4.4f, 20f, 5f)
            lineTo(20f, 19f)
            curveTo(20f, 19.6f, 19.6f, 20f, 19f, 20f)
            lineTo(5f, 20f)
            curveTo(4.4f, 20f, 4f, 19.6f, 4f, 19f)
            close()
            moveTo(8.5f, 9.5f)
            curveTo(9f, 9.5f, 9.5f, 9f, 9.5f, 8.5f)
            curveTo(9.5f, 8f, 9f, 7.5f, 8.5f, 7.5f)
            curveTo(8f, 7.5f, 7.5f, 8f, 7.5f, 8.5f)
            curveTo(7.5f, 9f, 8f, 9.5f, 8.5f, 9.5f)
            close()
            moveTo(4f, 16f)
            lineTo(9f, 12f)
            lineTo(14f, 16f)
            lineTo(17f, 13.5f)
            lineTo(20f, 16f)
        }
    }
    val CategoryPdf: ImageVector = strokedIcon("CategoryPdf") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(14f, 2f)
            lineTo(5f, 2f)
            curveTo(4.4f, 2f, 4f, 2.4f, 4f, 3f)
            lineTo(4f, 21f)
            curveTo(4f, 21.6f, 4.4f, 22f, 5f, 22f)
            lineTo(19f, 22f)
            curveTo(19.6f, 22f, 20f, 21.6f, 20f, 21f)
            lineTo(20f, 8f)
            close()
            moveTo(14f, 2f)
            lineTo(20f, 8f)
            moveTo(8f, 13f); lineTo(16f, 13f)
            moveTo(8f, 17f); lineTo(13f, 17f)
        }
    }
    val CategoryDoc: ImageVector = strokedIcon("CategoryDoc") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(14f, 2f)
            lineTo(5f, 2f)
            curveTo(4.4f, 2f, 4f, 2.4f, 4f, 3f)
            lineTo(4f, 21f)
            curveTo(4f, 21.6f, 4.4f, 22f, 5f, 22f)
            lineTo(19f, 22f)
            curveTo(19.6f, 22f, 20f, 21.6f, 20f, 21f)
            lineTo(20f, 8f)
            close()
            moveTo(14f, 2f)
            lineTo(20f, 8f)
            moveTo(8f, 12f); lineTo(16f, 12f)
            moveTo(8f, 16f); lineTo(16f, 16f)
        }
    }
    val CategoryVideo: ImageVector = strokedIcon("CategoryVideo") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(3f, 6f)
            curveTo(3f, 4.9f, 3.9f, 4f, 5f, 4f)
            lineTo(15f, 4f)
            curveTo(16.1f, 4f, 17f, 4.9f, 17f, 6f)
            lineTo(17f, 18f)
            curveTo(17f, 19.1f, 16.1f, 20f, 15f, 20f)
            lineTo(5f, 20f)
            curveTo(3.9f, 20f, 3f, 19.1f, 3f, 18f)
            close()
            moveTo(17f, 9.5f)
            lineTo(22f, 6.5f)
            lineTo(22f, 17.5f)
            lineTo(17f, 14.5f)
        }
    }
    val CategoryAudio: ImageVector = strokedIcon("CategoryAudio") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(9f, 18f)
            curveTo(7.9f, 18f, 7f, 17.1f, 7f, 16f)
            curveTo(7f, 14.9f, 7.9f, 14f, 9f, 14f)
            curveTo(10.1f, 14f, 11f, 14.9f, 11f, 16f)
            lineTo(11f, 4f)
            lineTo(19f, 2f)
            lineTo(19f, 14f)
            moveTo(19f, 16f)
            curveTo(17.9f, 16f, 17f, 15.1f, 17f, 14f)
            curveTo(17f, 12.9f, 17.9f, 12f, 19f, 12f)
            curveTo(20.1f, 12f, 21f, 12.9f, 21f, 14f)
            close()
        }
    }
    val CategoryZip: ImageVector = strokedIcon("CategoryZip") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(3f, 4f)
            lineTo(21f, 4f)
            lineTo(21f, 8f)
            lineTo(3f, 8f)
            close()
            moveTo(5f, 8f)
            lineTo(5f, 19f)
            curveTo(5f, 20.1f, 5.9f, 21f, 7f, 21f)
            lineTo(17f, 21f)
            curveTo(18.1f, 21f, 19f, 20.1f, 19f, 19f)
            lineTo(19f, 8f)
            moveTo(10f, 12f)
            lineTo(14f, 12f)
        }
    }
    val CategoryFile: ImageVector = strokedIcon("CategoryFile") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(14f, 2f)
            lineTo(5f, 2f)
            curveTo(4.4f, 2f, 4f, 2.4f, 4f, 3f)
            lineTo(4f, 21f)
            curveTo(4f, 21.6f, 4.4f, 22f, 5f, 22f)
            lineTo(19f, 22f)
            curveTo(19.6f, 22f, 20f, 21.6f, 20f, 21f)
            lineTo(20f, 8f)
            close()
            moveTo(14f, 2f)
            lineTo(20f, 8f)
        }
    }

    val Sparkles: ImageVector = strokedIcon("Sparkles") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(12f, 3f)
            curveTo(12f, 7.5f, 15.5f, 11f, 20f, 11f)
            curveTo(15.5f, 11f, 12f, 14.5f, 12f, 19f)
            curveTo(12f, 14.5f, 8.5f, 11f, 4f, 11f)
            curveTo(8.5f, 11f, 12f, 7.5f, 12f, 3f)
            close()
        }
    }

    val QrCode: ImageVector = strokedIcon("QrCode") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            // Top-left
            moveTo(3f, 3f)
            lineTo(9f, 3f)
            lineTo(9f, 9f)
            lineTo(3f, 9f)
            close()
            moveTo(6f, 6f)
            lineTo(6.01f, 6f)
            // Top-right
            moveTo(15f, 3f)
            lineTo(21f, 3f)
            lineTo(21f, 9f)
            lineTo(15f, 9f)
            close()
            moveTo(18f, 6f)
            lineTo(18.01f, 6f)
            // Bottom-left
            moveTo(3f, 15f)
            lineTo(9f, 15f)
            lineTo(9f, 21f)
            lineTo(3f, 21f)
            close()
            moveTo(6f, 18f)
            lineTo(6.01f, 18f)
            // Bottom-right elements
            moveTo(15f, 15f)
            lineTo(17f, 15f)
            moveTo(21f, 15f)
            lineTo(21.01f, 15f)
            moveTo(15f, 21f)
            lineTo(15.01f, 21f)
            moveTo(19f, 19f)
            lineTo(21f, 19f)
            lineTo(21f, 21f)
        }
    }

    val Share: ImageVector = strokedIcon("Share") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            // Circle 1 (top right)
            moveTo(18f, 6f)
            curveTo(19.1f, 6f, 20f, 5.1f, 20f, 4f)
            curveTo(20f, 2.9f, 19.1f, 2f, 18f, 2f)
            curveTo(16.9f, 2f, 16f, 2.9f, 16f, 4f)
            curveTo(16f, 5.1f, 16.9f, 6f, 18f, 6f)
            close()
            // Circle 2 (bottom right)
            moveTo(18f, 22f)
            curveTo(19.1f, 22f, 20f, 21.1f, 20f, 20f)
            curveTo(20f, 18.9f, 19.1f, 18f, 18f, 18f)
            curveTo(16.9f, 18f, 16f, 18.9f, 16f, 20f)
            curveTo(16f, 21.1f, 16.9f, 22f, 18f, 22f)
            close()
            // Circle 3 (left middle)
            moveTo(6f, 14f)
            curveTo(7.1f, 14f, 8f, 13.1f, 8f, 12f)
            curveTo(8f, 10.9f, 7.1f, 10f, 6f, 10f)
            curveTo(4.9f, 10f, 4f, 10.9f, 4f, 12f)
            curveTo(4f, 13.1f, 4.9f, 14f, 6f, 14f)
            close()
            // Connecting lines
            moveTo(7.8f, 11.2f)
            lineTo(16.2f, 4.8f)
            moveTo(7.8f, 12.8f)
            lineTo(16.2f, 19.2f)
        }
    }

    val Refresh: ImageVector = strokedIcon("Refresh") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(21f, 12f)
            curveTo(21f, 16.97f, 16.97f, 21f, 12f, 21f)
            curveTo(7.03f, 21f, 3f, 16.97f, 3f, 12f)
            curveTo(3f, 7.03f, 7.03f, 3f, 12f, 3f)
            curveTo(15.1f, 3f, 17.8f, 4.57f, 19.4f, 7f)
            moveTo(15f, 7f)
            lineTo(20f, 7f)
            lineTo(20f, 2f)
        }
    }

    val DevicePc: ImageVector = strokedIcon("DevicePc") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(3f, 4f)
            lineTo(21f, 4f)
            curveTo(21.55f, 4f, 22f, 4.45f, 22f, 5f)
            lineTo(22f, 16f)
            curveTo(22f, 16.55f, 21.55f, 17f, 21f, 17f)
            lineTo(3f, 17f)
            curveTo(2.45f, 17f, 2f, 16.55f, 2f, 16f)
            lineTo(2f, 5f)
            curveTo(2f, 4.45f, 2.45f, 4f, 3f, 4f)
            close()
            moveTo(12f, 17f)
            lineTo(12f, 21f)
            moveTo(8f, 21f)
            lineTo(16f, 21f)
        }
    }

    val BroadcastWaves: ImageVector = strokedIcon("BroadcastWaves") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(12f, 12f)
            lineTo(12.01f, 12f)
            moveTo(9f, 9.5f)
            curveTo(7.5f, 11f, 7.5f, 13f, 9f, 14.5f)
            moveTo(15f, 9.5f)
            curveTo(16.5f, 11f, 16.5f, 13f, 15f, 14.5f)
            moveTo(6f, 6.5f)
            curveTo(3f, 9.5f, 3f, 14.5f, 6f, 17.5f)
            moveTo(18f, 6.5f)
            curveTo(21f, 9.5f, 21f, 14.5f, 18f, 17.5f)
        }
    }

    val DexoLogo: ImageVector = strokedIcon("DexoLogo") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(8f, 8f)
            curveTo(5.8f, 8f, 4f, 9.8f, 4f, 12f)
            curveTo(4f, 14.2f, 5.8f, 16f, 8f, 16f)
            curveTo(10.5f, 16f, 12f, 12f, 12f, 12f)
            curveTo(12f, 12f, 13.5f, 8f, 16f, 8f)
            curveTo(18.2f, 8f, 20f, 9.8f, 20f, 12f)
            curveTo(20f, 14.2f, 18.2f, 16f, 16f, 16f)
            curveTo(13.5f, 16f, 12f, 12f, 12f, 12f)
            curveTo(12f, 12f, 10.5f, 8f, 8f, 8f)
            close()
        }
    }

    val Plus: ImageVector = strokedIcon("Plus") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.5f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(12f, 5f)
            lineTo(12f, 19f)
            moveTo(5f, 12f)
            lineTo(19f, 12f)
        }
    }
}

/**
 * Standard composable wrapper for DexoIcons.
 */
@Composable
fun DexoIcon(
    imageVector: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current
) {
    Icon(
        imageVector = imageVector,
        contentDescription = contentDescription,
        modifier = modifier,
        tint = tint
    )
}
