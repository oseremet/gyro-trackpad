package com.btremote.app.ui.screens.settings

import android.content.Intent
import android.net.Uri
import android.provider.Settings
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.btremote.app.bluetooth.VolumeShortcutCatalog
import kotlin.math.roundToInt

private enum class VolumeSlot(val title: String, val doubleOnly: Boolean) {
    VOL_UP("Volume Up (1× / Hold)", false),
    VOL_UP_DOUBLE("Volume Up (2× Double-Press)", true),
    VOL_DOWN("Volume Down", false)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val helperConnected by viewModel.isMacHelperConnected.collectAsStateWithLifecycle()
    val helperHost by viewModel.macHelperHostName.collectAsStateWithLifecycle()
    val hasNetworkPerm by viewModel.hasNetworkPermission.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var pickingSlot by remember { mutableStateOf<VolumeSlot?>(null) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // ── 1. Air Mouse & Scroll ─────────────────────────────────────────
        SettingsCard(title = "AIR MOUSE & SCROLL") {
            SmoothSliderRow(
                title = "Gyro sensitivity",
                subtitle = "Pointer speed with smooth acceleration curve",
                value = prefs.airMouseSensitivity,
                range = 1..20,
                onChange = viewModel::setAirMouseSensitivity
            )
            CardDivider()
            SmoothSliderRow(
                title = "Scroll speed",
                subtitle = "1-finger vertical scroll & 2-finger pan speed",
                value = prefs.scrollSpeed,
                range = 1..10,
                onChange = viewModel::setScrollSpeed
            )
            CardDivider()
            ToggleSettingRow(
                title = "Reverse gyro direction",
                subtitle = "Invert air mouse pointer axes",
                checked = prefs.airMouseInvert,
                onCheckedChange = viewModel::setAirMouseInvert
            )
            CardDivider()
            ToggleSettingRow(
                title = "Reverse scroll direction",
                subtitle = "Invert scroll in both Mac Helper & Bluetooth HID",
                checked = prefs.scrollInvert,
                onCheckedChange = viewModel::setScrollInvert
            )
            if (viewModel.isGameModeAvailable()) {
                CardDivider()
                ToggleSettingRow(
                    title = "Orientation-invariant gyro (Game Mode)",
                    subtitle = "Same feel upright, flat, or tilted",
                    checked = prefs.airMouseGameMode,
                    onCheckedChange = viewModel::setAirMouseGameMode
                )
            }
            if (viewModel.isAbsoluteModeAvailable()) {
                CardDivider()
                ToggleSettingRow(
                    title = "Absolute laser-pointer mode",
                    subtitle = "Locks screen edges to phone angle when Mac Helper is connected",
                    checked = prefs.airMouseAbsoluteMode,
                    onCheckedChange = viewModel::setAirMouseAbsoluteMode
                )
            }
        }

        // ── 2. Physical Volume Button Shortcuts ───────────────────────────
        val volUpAction = VolumeShortcutCatalog.find(prefs.volUpAction)
        val volUpDoubleAction = VolumeShortcutCatalog.find(prefs.volUpDoubleAction)
        val volDownAction = VolumeShortcutCatalog.find(prefs.volDownAction)

        SettingsCard(title = "VOLUME BUTTON SHORTCUTS") {
            ToggleSettingRow(
                title = "Use for phone volume",
                subtitle = "Pass volume keys through to Android instead of shortcuts",
                checked = prefs.volumeButtonsSystem,
                onCheckedChange = viewModel::setVolumeButtonsSystem
            )
            if (!prefs.volumeButtonsSystem) {
                CardDivider()
                ShortcutSlotRow(
                    slotTitle = "Volume Up (1× / Hold)",
                    actionLabel = volUpAction.label,
                    badge = volUpAction.badge,
                    onClick = { pickingSlot = VolumeSlot.VOL_UP }
                )
                CardDivider()
                ShortcutSlotRow(
                    slotTitle = "Volume Up (2× Double-Press)",
                    actionLabel = volUpDoubleAction.label,
                    badge = volUpDoubleAction.badge,
                    onClick = { pickingSlot = VolumeSlot.VOL_UP_DOUBLE }
                )
                CardDivider()
                ShortcutSlotRow(
                    slotTitle = "Volume Down",
                    actionLabel = volDownAction.label,
                    badge = volDownAction.badge,
                    onClick = { pickingSlot = VolumeSlot.VOL_DOWN }
                )
            }
        }

        // ── 3. Mac Helper Status & Setup ──────────────────────────────────
        SettingsCard(title = "MAC HELPER (120HZ SCROLL · AUTO-KB · FIND CURSOR)") {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = when {
                        helperConnected -> "Connected · ${helperHost ?: "Mac Helper"} (Native 120Hz active)"
                        !hasNetworkPerm -> "Network permission is off · Using Bluetooth HID fallback"
                        else -> "Standby · Using standard Bluetooth HID"
                    },
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = if (helperConnected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "1. Run ./setup.sh on Mac to install /Applications/LinkpadHelper.app.\n" +
                        "2. Enable Linkpad Helper in macOS Privacy & Security → Accessibility.\n" +
                        "3. Keep Mac & phone on the same Wi-Fi (or USB adb reverse). On GrapheneOS, enable Network in Android App Info.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!hasNetworkPerm) {
                    Button(
                        onClick = {
                            val intent = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null)
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            runCatching { context.startActivity(intent) }
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "OPEN APP PERMISSIONS (ENABLE NETWORK)",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White
                        )
                    }
                }
            }
        }

        // ── 4. Display & Feel ─────────────────────────────────────────────
        SettingsCard(title = "DISPLAY & FEEL") {
            ThemePickerRow(
                selected = prefs.themeMode,
                onSelect = viewModel::setThemeMode
            )
            CardDivider()
            ToggleSettingRow(
                title = "Keep screen on",
                subtitle = "Prevent sleep while using Air Pad",
                checked = prefs.keepScreenOn,
                onCheckedChange = viewModel::setKeepScreenOn
            )
            CardDivider()
            ToggleSettingRow(
                title = "Touch vibrations",
                subtitle = "Haptic feedback on clicks & gestures",
                checked = prefs.touchVibrations,
                onCheckedChange = viewModel::setTouchVibrations
            )
            CardDivider()
            ToggleSettingRow(
                title = "Run in background",
                subtitle = "Keep Bluetooth connected with status notification",
                checked = prefs.backgroundServiceNotification,
                onCheckedChange = viewModel::setBackgroundServiceNotification
            )
        }

        // ── 5. Gesture Reference ──────────────────────────────────────────
        SettingsCard(title = "AIR PAD GESTURES") {
            Text(
                text = "• 1-finger drag ↑/↓: Smooth vertical scroll\n" +
                    "• 1-finger swipe ←/→: Browser Forward / Back\n" +
                    "• 1-finger tap: Left click · 2× tap: Double click\n" +
                    "• 2× tap & hold (instant) or hold still (380 ms): Drag / highlight with gyro\n" +
                    "• 2-finger tap: Right click · 2-finger drag: Pan\n" +
                    "• 3-finger swipe: Mission Control (↑), Exposé (↓), Spaces (←/→)\n" +
                    "• 3-finger tap: Middle click (open in new tab)\n" +
                    "• Recenter (↻): Calibrate gyro & center cursor on TV/main screen",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
            )
        }

        Spacer(Modifier.height(16.dp))
    }

    // ── Bottom Sheet Shortcut Picker ──────────────────────────────────────
    val activeSlot = pickingSlot
    if (activeSlot != null) {
        val currentId = when (activeSlot) {
            VolumeSlot.VOL_UP -> prefs.volUpAction
            VolumeSlot.VOL_UP_DOUBLE -> prefs.volUpDoubleAction
            VolumeSlot.VOL_DOWN -> prefs.volDownAction
        }
        val choices = remember(activeSlot) {
            if (activeSlot.doubleOnly) VolumeShortcutCatalog.forDoublePress()
            else VolumeShortcutCatalog.allActions
        }
        ShortcutPickerSheet(
            title = activeSlot.title,
            actions = choices,
            selectedId = currentId,
            onSelect = { chosenId ->
                when (activeSlot) {
                    VolumeSlot.VOL_UP -> viewModel.setVolUpAction(chosenId)
                    VolumeSlot.VOL_UP_DOUBLE -> viewModel.setVolUpDoubleAction(chosenId)
                    VolumeSlot.VOL_DOWN -> viewModel.setVolDownAction(chosenId)
                }
                pickingSlot = null
            },
            onDismiss = { pickingSlot = null }
        )
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 6.dp)
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
        ) {
            content()
        }
    }
}

@Composable
private fun CardDivider() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
        thickness = 0.5.dp,
        modifier = Modifier.padding(horizontal = 14.dp)
    )
}

@Composable
private fun SmoothSliderRow(
    title: String,
    subtitle: String,
    value: Int,
    range: IntRange,
    onChange: (Int) -> Unit
) {
    var localValue by remember(value) { mutableFloatStateOf(value.toFloat()) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "${localValue.roundToInt()}",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
        Slider(
            value = localValue,
            onValueChange = { localValue = it },
            onValueChangeFinished = { onChange(localValue.roundToInt().coerceIn(range)) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
            )
        )
    }
}

@Composable
private fun ToggleSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.surface,
                checkedTrackColor = MaterialTheme.colorScheme.primary,
                uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                uncheckedBorderColor = MaterialTheme.colorScheme.outline
            )
        )
    }
}

@Composable
private fun ShortcutSlotRow(
    slotTitle: String,
    actionLabel: String,
    badge: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = slotTitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                text = badge,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.primary
            )
        }
        Icon(
            imageVector = Icons.Outlined.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun ThemePickerRow(
    selected: String,
    onSelect: (String) -> Unit
) {
    val options = remember { listOf("Dark" to "dark", "Light" to "light", "System" to "system") }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "Theme",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        options.forEach { (label, value) ->
            val isSelected = selected == value
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                    )
                    .border(
                        width = 1.dp,
                        color = if (isSelected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(10.dp)
                    )
                    .clickable { onSelect(value) }
                    .padding(horizontal = 12.dp, vertical = 7.dp)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                    ),
                    color = if (isSelected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShortcutPickerSheet(
    title: String,
    actions: List<VolumeShortcutCatalog.Action>,
    selectedId: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val grouped = remember(actions) {
        VolumeShortcutCatalog.Category.entries.mapNotNull { cat ->
            val list = actions.filter { it.category == cat }
            if (list.isEmpty()) null else cat to list
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(10.dp))

            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                grouped.forEach { (category, catActions) ->
                    item(key = "cat_${category.name}") {
                        Text(
                            text = category.title.uppercase(),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp, start = 4.dp)
                        )
                    }
                    items(catActions, key = { it.id }) { action ->
                        val isSelected = action.id == selectedId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                    else Color.Transparent
                                )
                                .clickable { onSelect(action.id) }
                                .padding(horizontal = 12.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = action.label,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                ),
                                color = if (isSelected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = action.badge,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Outlined.Check,
                                    contentDescription = "Selected",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
