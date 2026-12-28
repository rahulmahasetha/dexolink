package com.macdroid.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Category on the Settings home: icon, name and its current status. */
@Composable
internal fun CategoryRow(icon: ImageVector, page: SettingsPage, summary: String, quiet: Boolean = false, onOpen: (SettingsPage) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { onOpen(page) }
            .heightIn(min = 66.dp)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        DexoIcon(icon, null, modifier = Modifier.size(24.dp), tint = if (quiet) SettingsColors.quietIcon else SettingsColors.accent)
        RowTexts(page.title, summary)
        DexoIcon(DexoIcons.ChevronRight, null, modifier = Modifier.size(18.dp), tint = SettingsColors.chevron)
    }
}

@Composable
internal fun SwitchRow(title: String, subtitle: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        RowTexts(title, subtitle)
        CompactSwitch(checked, enabled)
    }
}

/** 44 x 26 switch. The row around it handles the tap, so this only draws the state. */
@Composable
private fun CompactSwitch(checked: Boolean, enabled: Boolean) {
    val track by animateColorAsState(if (checked) SettingsColors.fill else SettingsColors.switchOff, label = "track")
    val knob by animateDpAsState(if (checked) 21.dp else 3.dp, label = "knob")
    Box(
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.45f)
            .size(width = 44.dp, height = 26.dp)
            .clip(CircleShape)
            .background(track),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(Modifier.offset(x = knob).size(20.dp).clip(CircleShape).background(Color.White))
    }
}

@Composable
internal fun RadioRow(title: String, subtitle: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        RowTexts(title, subtitle)
        Box(
            Modifier
                .size(22.dp)
                .border(
                    if (selected) 7.dp else 2.dp,
                    if (selected) SettingsColors.accent else SettingsColors.chevron,
                    CircleShape
                )
        )
    }
}

/** Full-width picker with equal segments, e.g. Auto / Light / Dark. */
@Composable
internal fun <T> SegmentPicker(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(SettingsColors.button)
            .padding(4.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        for ((value, label) in options) {
            val active = value == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (active) SettingsColors.selectedSegment else Color.Transparent)
                    .selectable(selected = active, role = Role.RadioButton) { onSelect(value) }
                    .heightIn(min = 44.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label,
                    fontSize = 14.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                    color = if (active) DexoThemeColors.textPrimary else SettingsColors.secondary,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

/** Back arrow and page name at the top of a category page. */
@Composable
internal fun SettingsPageHeader(title: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 6.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onBack),
            contentAlignment = Alignment.Center
        ) {
            DexoIcon(DexoIcons.ArrowBack, "Back", modifier = Modifier.size(24.dp), tint = DexoThemeColors.textPrimary)
        }
        Text(
            title,
            fontSize = 22.sp,
            lineHeight = 28.sp,
            fontWeight = FontWeight.Bold,
            color = DexoThemeColors.textPrimary,
            modifier = Modifier.weight(1f).semantics { heading() }
        )
    }
}
