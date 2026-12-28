package com.macdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Colours of the Home and Settings screens. */
internal object SettingsColors {
    private val dark: Boolean @Composable get() = LocalIsDarkTheme.current
    val accent: Color @Composable get() = if (dark) Color(0xFF5B9DFF) else Color(0xFF0066FF)
    val fill: Color @Composable get() = if (dark) Color(0xFF2F7CF6) else Color(0xFF0066FF)
    val secondary: Color @Composable get() = if (dark) Color(0xFFA3AFC2) else Color(0xFF56637A)
    val quietIcon: Color @Composable get() = if (dark) Color(0xFFA3AFC2) else Color(0xFF475569)
    val chevron: Color @Composable get() = if (dark) Color(0xFF71717A) else Color(0xFF94A3B8)
    val switchOff: Color @Composable get() = if (dark) Color(0xFF3F3F46) else Color(0xFFC3CDDA)
    val button: Color @Composable get() = if (dark) Color(0xFF1E1E23) else Color(0xFFEEF2F7)
    val selectedSegment: Color @Composable get() = if (dark) Color(0xFF33333B) else Color.White
    val danger: Color @Composable get() = if (dark) Color(0xFFFF8080) else Color(0xFFC81E1E)
    val hero: Color @Composable get() = if (dark) Color(0xFF14213D) else Color(0xFF0B1B3A)
    val heroInner = Color(0xFF1D3463)
    val heroSecondary = Color(0xFFC9D6EE)
    val online = Color(0xFF3DDC84)
    val offline = Color(0xFF8FA0C2)
    val connecting = Color(0xFFFFC45C)
    val brokenLink = Color(0xFF5F7199)
    val tint: Color @Composable get() = if (dark) Color(0xFF14233F) else Color(0xFFE8F1FF)
    val tintText: Color @Composable get() = if (dark) Color(0xFF8DBBFF) else Color(0xFF0057DB)
    val disabledTint: Color @Composable get() = if (dark) Color(0xFF1C1C22) else Color(0xFFEDF1F6)
    val callout: Color @Composable get() = if (dark) Color(0xFF14233F) else Color(0xFFEAF2FF)
    val warnBackground: Color @Composable get() = if (dark) Color(0xFF33260B) else Color(0xFFFFF3DC)
    val warnText: Color @Composable get() = if (dark) Color(0xFFFFE3AE) else Color(0xFF5A3A00)
    val warnStrong: Color @Composable get() = if (dark) Color(0xFFFFCB70) else Color(0xFF7A4800)
    val goodBackground: Color @Composable get() = if (dark) Color(0xFF0E2A19) else Color(0xFFE3F6EA)
    val goodText: Color @Composable get() = if (dark) Color(0xFF5FE08F) else Color(0xFF0B7A3B)
}

internal enum class BadgeTone { GOOD, WARN, NEUTRAL }

/** Card with an outline that holds a group of rows. */
@Composable
internal fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(DexoThemeColors.cardBackground)
            .border(BorderStroke(1.dp, DexoThemeColors.border), shape)
            .padding(vertical = 4.dp),
        content = content
    )
}

/** Optional heading with an action at its end, a card, and an optional note under it. */
@Composable
internal fun SettingsSection(
    title: String? = null,
    note: String? = null,
    action: @Composable (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = SettingsColors.secondary,
                    modifier = Modifier.weight(1f).semantics { heading() }
                )
                action?.invoke()
            }
        }
        SettingsCard(content)
        if (note != null) {
            Text(note, fontSize = 13.sp, lineHeight = 18.sp, color = SettingsColors.secondary, modifier = Modifier.padding(horizontal = 4.dp))
        }
    }
}

@Composable
internal fun RowScope.RowTexts(title: String, subtitle: String?, singleLine: Boolean = false) {
    val lines = if (singleLine) 1 else Int.MAX_VALUE
    Column(Modifier.weight(1f)) {
        Text(title, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, color = DexoThemeColors.textPrimary, maxLines = lines, overflow = TextOverflow.Ellipsis)
        if (!subtitle.isNullOrEmpty()) {
            Text(subtitle, fontSize = 13.sp, lineHeight = 18.sp, color = SettingsColors.secondary, maxLines = lines, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Plain row; shows a chevron when it opens something. */
@Composable
internal fun PageRow(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    singleLine: Boolean = false,
    onClick: (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (icon != null) DexoIcon(icon, null, modifier = Modifier.size(24.dp), tint = SettingsColors.accent)
        RowTexts(title, subtitle, singleLine)
        trailing?.invoke()
        if (onClick != null) {
            DexoIcon(DexoIcons.ChevronRight, null, modifier = Modifier.size(18.dp), tint = SettingsColors.chevron)
        }
    }
}

@Composable
internal fun Badge(text: String, tone: BadgeTone) {
    val (background, color) = when (tone) {
        BadgeTone.GOOD -> SettingsColors.goodBackground to SettingsColors.goodText
        BadgeTone.WARN -> SettingsColors.warnBackground to SettingsColors.warnStrong
        BadgeTone.NEUTRAL -> SettingsColors.button to SettingsColors.secondary
    }
    Text(
        text,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Bold,
        color = color,
        maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(background).padding(horizontal = 10.dp, vertical = 4.dp)
    )
}

@Composable
internal fun SettingsButton(
    text: String,
    modifier: Modifier = Modifier,
    background: Color = SettingsColors.button,
    color: Color = DexoThemeColors.textPrimary,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(background)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 44.dp)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
