package com.btremote.app.ui.screens.airmouse

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.KeyboardHide
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.btremote.app.bluetooth.ConnectionState
import com.btremote.app.bluetooth.HidKeyCode
import com.btremote.app.bluetooth.MODIFIER_LEFT_GUI
import com.btremote.app.bluetooth.MouseButtonMask
import com.btremote.app.bluetooth.VolumeShortcutCatalog
import com.btremote.app.bluetooth.deviceName
import com.btremote.app.ui.input.AirSurfaceGestureEngine
import com.btremote.app.ui.input.SmoothScrollController
import com.btremote.app.ui.theme.ErrorRed
import com.btremote.app.ui.theme.NeonGreen
import com.btremote.app.ui.theme.TouchpadGradientEnd
import com.btremote.app.ui.theme.TouchpadGradientStart
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val INLINE_KB_SENTINEL = "\u200B"

/**
 * Eyes-free Trackpad-style Air Mouse Screen (portrait-only).
 *
 * - Gyroscope handles pointer movement.
 * - Top bar has status, normal-sized quick-keyboard button (pops inline typing right on Air Pad),
 *   recenter icon, and Air Mouse ON/OFF toggle.
 * - Entire lower screen is one clean gesture surface (no bottom click buttons, no side scroll strip):
 *     • 1-finger vertical drag             -> Smooth scroll with axis lock & inertia
 *     • 1-finger horizontal swipe          -> Browser Back / Forward
 *     • 1-finger tap                       -> Left Click (2× tap = Double Click)
 *     • 1-finger hold (200 ms) / 2×-hold   -> Hold Left (move phone to drag / highlight text)
 *     • 2-finger tap                       -> Right Click
 *     • 2-finger drag                      -> Horizontal / vertical smooth pan
 *     • 3-finger swipe UP / DOWN           -> Mission Control / App Exposé
 *     • 3-finger swipe LEFT / RIGHT        -> Next Space / Previous Space
 *     • 3-finger tap                       -> Middle Click (open in new tab)
 */
@Composable
fun AirMouseScreen(
    modifier: Modifier = Modifier,
    onOpenConnect: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    viewModel: AirMouseViewModel = hiltViewModel()
) {
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val tilt by viewModel.tilt.collectAsStateWithLifecycle()
    val sensorAvailable by viewModel.sensorAvailable.collectAsStateWithLifecycle()
    val isAppSwitcherActive by viewModel.isAppSwitcherActive.collectAsStateWithLifecycle()
    val isMacHelperConnected by viewModel.isMacHelperConnected.collectAsStateWithLifecycle()
    val isMacTextInputFocused by viewModel.isMacTextInputFocused.collectAsStateWithLifecycle()
    val hasNetworkPermission by viewModel.hasNetworkPermission.collectAsStateWithLifecycle()

    // Automatically activate Air Mouse gyro while on this tab, and shut it off immediately upon leaving
    DisposableEffect(viewModel) {
        viewModel.setAirScreenVisible(true)
        onDispose { viewModel.setAirScreenVisible(false) }
    }

    val enabled = sensorAvailable
    val scrollSpeed = (prefs?.scrollSpeed ?: 5).coerceIn(1, 10)
    val scrollInvert = prefs?.scrollInvert ?: false
    val touchVibrations = prefs?.touchVibrations ?: true
    val volUpId = prefs?.volUpAction ?: VolumeShortcutCatalog.DEFAULT_VOL_UP
    val volUpDoubleId = prefs?.volUpDoubleAction ?: VolumeShortcutCatalog.DEFAULT_VOL_UP_DOUBLE
    val volDownId = prefs?.volDownAction ?: VolumeShortcutCatalog.DEFAULT_VOL_DOWN
    val volPassThroughSystem = prefs?.volumeButtonsSystem ?: false

    val coroutineScope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val localDensity = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    val currentScrollSpeed by rememberUpdatedState(scrollSpeed)
    val currentScrollInvert by rememberUpdatedState(scrollInvert)
    val currentVibrations by rememberUpdatedState(touchVibrations)
    val currentSwitcherActive by rememberUpdatedState(isAppSwitcherActive)

    var isHoldingLeft by remember { mutableStateOf(false) }
    var keyboardOpen by remember { mutableStateOf(false) }
    var keyboardOpenedByMacFocus by remember { mutableStateOf(false) }
    var imeHasShownForSession by remember { mutableStateOf(false) }
    var dismissedForCurrentMacFocus by remember { mutableStateOf(false) }
    var networkBannerDismissed by remember { mutableStateOf(false) }
    var gestureBadge by remember { mutableStateOf<String?>(null) }
    var badgeJob by remember { mutableStateOf<Job?>(null) }

    val isImeVisible = WindowInsets.ime.getBottom(localDensity) > 0

    fun closeInlineKeyboard(userDismissed: Boolean) {
        keyboardOpen = false
        keyboardOpenedByMacFocus = false
        imeHasShownForSession = false
        if (userDismissed && isMacTextInputFocused) {
            dismissedForCurrentMacFocus = true
        }
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
    }

    // Pressing Android Back while quick keyboard bar is open restores Air Mouse immediately
    BackHandler(enabled = keyboardOpen) {
        closeInlineKeyboard(userDismissed = true)
    }

    // When the user dismisses the phone's soft keyboard (Back / hide-IME arrow),
    // automatically close the inline bar and restore Air Mouse gyro control.
    LaunchedEffect(keyboardOpen, isImeVisible) {
        if (!keyboardOpen) {
            imeHasShownForSession = false
        } else if (isImeVisible) {
            imeHasShownForSession = true
        } else if (imeHasShownForSession) {
            // Brief grace window so IME mode switches (e.g. emoji/symbols) don't falsely dismiss
            delay(140L)
            closeInlineKeyboard(userDismissed = true)
        }
    }

    // Auto-open/close inline Quick Keyboard when Mac Helper reports text input focus changes
    LaunchedEffect(isMacTextInputFocused, isMacHelperConnected) {
        if (!isMacHelperConnected) {
            dismissedForCurrentMacFocus = false
            if (keyboardOpenedByMacFocus) {
                closeInlineKeyboard(userDismissed = false)
            }
            return@LaunchedEffect
        }
        if (!isMacTextInputFocused) {
            dismissedForCurrentMacFocus = false
            if (keyboardOpenedByMacFocus) {
                closeInlineKeyboard(userDismissed = false)
            }
        } else if (!keyboardOpen && !dismissedForCurrentMacFocus) {
            keyboardOpen = true
            keyboardOpenedByMacFocus = true
        }
    }

    // Pause gyro pointer while inline soft keyboard is open so typing never jiggles cursor
    LaunchedEffect(keyboardOpen) {
        viewModel.setAirMousePausedForTyping(keyboardOpen)
        if (!keyboardOpen) {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
        }
    }

    fun showBadge(text: String, sticky: Boolean = false) {
        badgeJob?.cancel()
        gestureBadge = text
        if (!sticky) {
            badgeJob = coroutineScope.launch {
                delay(900L)
                gestureBadge = null
            }
        }
    }

    fun clearStickyBadge() {
        badgeJob?.cancel()
        gestureBadge = null
    }

    fun vibrateIfEnabled() {
        if (currentVibrations) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    val scrollController = remember(coroutineScope, viewModel) {
        SmoothScrollController(
            scope = coroutineScope,
            onVerticalScroll = { viewModel.scroll(it) },
            onHorizontalScroll = { viewModel.hScroll(it) },
            resolutionMultiplierProvider = { viewModel.scrollResolutionMultiplier() },
            macCompanion = viewModel.macCompanion,
            invertProvider = { currentScrollInvert }
        )
    }

    val gestureEngine = remember { AirSurfaceGestureEngine() }

    fun dispatchEvents(events: List<AirSurfaceGestureEngine.Event>, dtSec: Float) {
        for (ev in events) {
            when (ev) {
                AirSurfaceGestureEngine.Event.LeftTap -> {
                    viewModel.tapClick(MouseButtonMask.LEFT)
                    vibrateIfEnabled()
                    showBadge("Left Click")
                }
                AirSurfaceGestureEngine.Event.RightTap -> {
                    viewModel.tapClick(MouseButtonMask.RIGHT)
                    vibrateIfEnabled()
                    showBadge("Right Click")
                }
                AirSurfaceGestureEngine.Event.MiddleTap -> {
                    viewModel.tapClick(MouseButtonMask.MIDDLE)
                    vibrateIfEnabled()
                    showBadge("Middle Click")
                }
                AirSurfaceGestureEngine.Event.LeftHoldStart -> {
                    isHoldingLeft = true
                    viewModel.buttonPress(MouseButtonMask.LEFT, true)
                    vibrateIfEnabled()
                    showBadge("Holding Left · Move phone to drag", sticky = true)
                }
                AirSurfaceGestureEngine.Event.LeftHoldEnd -> {
                    if (isHoldingLeft) {
                        isHoldingLeft = false
                        viewModel.buttonPress(MouseButtonMask.LEFT, false)
                        clearStickyBadge()
                    }
                }
                AirSurfaceGestureEngine.Event.ScrollStart -> {
                    scrollController.onTouchDown()
                }
                is AirSurfaceGestureEngine.Event.ScrollDelta -> {
                    if (ev.dyDp != 0f) {
                        scrollController.onVerticalDeltaDp(-ev.dyDp, currentScrollSpeed, dtSec)
                    }
                    if (ev.dxDp != 0f) {
                        scrollController.onHorizontalDeltaDp(ev.dxDp, currentScrollSpeed, dtSec)
                    }
                }
                is AirSurfaceGestureEngine.Event.ScrollEnd -> {
                    if (ev.allowInertia) scrollController.onTouchUp() else scrollController.cancel()
                }
                AirSurfaceGestureEngine.Event.BrowserBack -> {
                    viewModel.browserBack()
                    vibrateIfEnabled()
                    showBadge("← Back")
                }
                AirSurfaceGestureEngine.Event.BrowserForward -> {
                    viewModel.browserForward()
                    vibrateIfEnabled()
                    showBadge("Forward →")
                }
                AirSurfaceGestureEngine.Event.MissionControl -> {
                    viewModel.missionControl()
                    vibrateIfEnabled()
                    showBadge("Mission Control")
                }
                AirSurfaceGestureEngine.Event.AppExpose -> {
                    viewModel.appExpose()
                    vibrateIfEnabled()
                    showBadge("App Exposé")
                }
                AirSurfaceGestureEngine.Event.NextSpace -> {
                    viewModel.nextSpace()
                    vibrateIfEnabled()
                    showBadge("Next Space →")
                }
                AirSurfaceGestureEngine.Event.PrevSpace -> {
                    viewModel.prevSpace()
                    vibrateIfEnabled()
                    showBadge("← Prev Space")
                }
            }
        }
    }

    DisposableEffect(scrollController, gestureEngine) {
        onDispose {
            viewModel.setAirMousePausedForTyping(false)
            scrollController.cancel()
            val cancelEvents = gestureEngine.onCancel()
            if (cancelEvents.isNotEmpty() || isHoldingLeft) {
                isHoldingLeft = false
                viewModel.buttonPress(MouseButtonMask.LEFT, false)
            }
        }
    }

    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val surfaceColors = if (isLight) {
        listOf(Color(0xFFE8EEFA), Color(0xFFF4F7FC))
    } else {
        listOf(TouchpadGradientStart, TouchpadGradientEnd)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // ── Ultra-compact top toolbar (status pill + Keyboard + Recenter + Settings) ──
        val btConnectedName = (connectionState as? ConnectionState.Connected)?.deviceName
        val isBtConnected = connectionState is ConnectionState.Connected
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        when {
                            isAppSwitcherActive -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f)
                            isHoldingLeft -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                            else -> MaterialTheme.colorScheme.surface.copy(alpha = 0.75f)
                        }
                    )
                    .border(
                        width = 1.dp,
                        color = when {
                            isAppSwitcherActive -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.55f)
                            isHoldingLeft -> MaterialTheme.colorScheme.primary
                            isBtConnected -> MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                            else -> ErrorRed.copy(alpha = 0.45f)
                        },
                        shape = RoundedCornerShape(14.dp)
                    )
                    .clickable(onClick = onOpenConnect)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(if (isBtConnected) NeonGreen else ErrorRed)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            isAppSwitcherActive -> "⌘+Tab Switcher"
                            keyboardOpen -> "Quick Keyboard"
                            isHoldingLeft -> "Holding Left · Drag"
                            !sensorAvailable -> "No Gyroscope"
                            btConnectedName != null -> btConnectedName
                            connectionState is ConnectionState.Connecting -> "Connecting…"
                            else -> "Not Connected · Tap"
                        },
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = if (isHoldingLeft || isAppSwitcherActive || keyboardOpen)
                            MaterialTheme.colorScheme.primary
                        else
                            MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                    Text(
                        text = when {
                            isAppSwitcherActive -> "Tilt or swipe · Tap to confirm"
                            keyboardOpen -> if (keyboardOpenedByMacFocus) "Auto-opened · Gyro paused" else "Gyro paused while typing"
                            isHoldingLeft -> "Move phone to drag or highlight"
                            !isBtConnected -> "Tap to pair or reconnect"
                            isMacHelperConnected -> "120Hz Native · Auto-KB"
                            else -> "Bluetooth HID"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isBtConnected && isMacHelperConnected && !keyboardOpen && !isHoldingLeft)
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                        else
                            MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }

            // Quick-keyboard icon button (pops inline typing right on Air Pad)
            IconButton(
                onClick = {
                    if (keyboardOpen) {
                        closeInlineKeyboard(userDismissed = true)
                    } else {
                        dismissedForCurrentMacFocus = false
                        keyboardOpen = true
                        keyboardOpenedByMacFocus = false
                    }
                    vibrateIfEnabled()
                },
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (keyboardOpen) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                    )
            ) {
                Icon(
                    imageVector = if (keyboardOpen) Icons.Outlined.KeyboardHide else Icons.Outlined.Keyboard,
                    contentDescription = if (keyboardOpen) "Hide Keyboard" else "Open Keyboard",
                    tint = if (keyboardOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(20.dp)
                )
            }

            if (sensorAvailable) {
                IconButton(
                    onClick = {
                        viewModel.calibrate()
                        vibrateIfEnabled()
                        showBadge(if (isMacHelperConnected) "Cursor Centered" else "Recentered")
                    },
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                ) {
                    Icon(
                        Icons.Outlined.Refresh,
                        contentDescription = "Recenter Air Mouse & Find Cursor",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            ) {
                Icon(
                    Icons.Outlined.Settings,
                    contentDescription = "Settings",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        // ── Optional Network permission hint (only visible on ROMs like GrapheneOS where INTERNET is off) ──
        if (!hasNetworkPermission && !isMacHelperConnected && !networkBannerDismissed) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f))
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                    .clickable {
                        val intent = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null)
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { context.startActivity(intent) }
                    }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Network permission is off · Tap to open App Info for Mac Helper 120Hz scroll",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { networkBannerDismissed = true },
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        Icons.Outlined.Close,
                        contentDescription = "Dismiss",
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        // ── Inline Quick-Keyboard bar (appears right above Air Pad when keyboard button tapped) ──
        if (keyboardOpen) {
            InlineAirKeyboardBar(
                context = context,
                viewModel = viewModel,
                onClose = { closeInlineKeyboard(userDismissed = true) }
            )
        }

        // ── Full-surface eyes-free gesture pad ─────────────────────────
        val cursorPulse by rememberInfiniteTransition(label = "cursor").animateFloat(
            initialValue = 1f,
            targetValue = if (enabled && sensorAvailable && !keyboardOpen) 1.18f else 1f,
            animationSpec = infiniteRepeatable(tween(750), repeatMode = RepeatMode.Reverse),
            label = "cursorScale"
        )

        val borderColor = when {
            isAppSwitcherActive -> MaterialTheme.colorScheme.tertiary
            isHoldingLeft -> MaterialTheme.colorScheme.primary
            enabled && sensorAvailable -> MaterialTheme.colorScheme.primary.copy(alpha = 0.38f)
            else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(26.dp))
                .background(
                    Brush.radialGradient(
                        colors = surfaceColors,
                        center = Offset.Unspecified,
                        radius = 1100f
                    )
                )
                .border(
                    width = if (isHoldingLeft || isAppSwitcherActive) 2.dp else 1.dp,
                    color = borderColor,
                    shape = RoundedCornerShape(26.dp)
                )
                .pointerInput(scrollController, gestureEngine) {
                    awaitEachGesture {
                        val first = awaitFirstDown(requireUnconsumed = false)
                        val downTime = first.uptimeMillis

                        // Special handling when macOS Cmd+Tab App Switcher is open:
                        // swipe left/right steps apps, tap confirms & closes switcher!
                        if (currentSwitcherActive) {
                            var accumX = 0f
                            var moved = false
                            while (true) {
                                val ev = awaitPointerEvent(PointerEventPass.Main)
                                val active = ev.changes.filter { it.pressed }
                                if (active.isEmpty()) break
                                val dxDp = active.first().positionChange().x / density
                                accumX += dxDp
                                if (abs(accumX) >= 32f) {
                                    viewModel.stepAppSwitcher(next = accumX > 0f)
                                    accumX = 0f
                                    moved = true
                                }
                                ev.changes.forEach { it.consume() }
                            }
                            if (!moved) {
                                viewModel.confirmAppSwitcher()
                                vibrateIfEnabled()
                                showBadge("Switched App")
                            }
                            return@awaitEachGesture
                        }

                        // Touching down immediately catches & stops any active scroll inertia
                        scrollController.cancel()

                        var lastEventTime = downTime
                        var holdJob: Job? = null
                        val startEvents = gestureEngine.onFirstDown(downTime)
                        dispatchEvents(startEvents, 0.016f)

                        if (gestureEngine.mode == AirSurfaceGestureEngine.Mode.PENDING_SINGLE) {
                            holdJob = coroutineScope.launch {
                                delay(AirSurfaceGestureEngine.HOLD_TIMEOUT_MS)
                                val holdEvents = gestureEngine.onHoldTimeout()
                                if (holdEvents.isNotEmpty()) {
                                    dispatchEvents(holdEvents, 0.016f)
                                }
                            }
                        }

                        var completedNormally = false
                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Main)
                                val pressedChanges = event.changes.filter { it.pressed }
                                val eventTime = event.changes.firstOrNull()?.uptimeMillis ?: lastEventTime
                                val dtSec = ((eventTime - lastEventTime).coerceAtLeast(1L)) / 1000f
                                lastEventTime = eventTime

                                if (pressedChanges.isEmpty()) {
                                    completedNormally = true
                                    break
                                }

                                val count = pressedChanges.size
                                var sumDx = 0f
                                var sumDy = 0f
                                for (c in pressedChanges) {
                                    val delta = c.positionChange()
                                    sumDx += delta.x
                                    sumDy += delta.y
                                }
                                val avgDxDp = (sumDx / count) / density
                                val avgDyDp = (sumDy / count) / density

                                val moveEvents = gestureEngine.onPointerMove(
                                    activePointers = count,
                                    avgDxDp = avgDxDp,
                                    avgDyDp = avgDyDp,
                                    nowMs = eventTime
                                )
                                if (gestureEngine.mode != AirSurfaceGestureEngine.Mode.PENDING_SINGLE) {
                                    holdJob?.cancel()
                                    holdJob = null
                                }
                                if (moveEvents.isNotEmpty()) {
                                    dispatchEvents(moveEvents, dtSec)
                                }
                                event.changes.forEach { it.consume() }
                            }
                        } finally {
                            holdJob?.cancel()
                            val endEvents = if (completedNormally) {
                                gestureEngine.onAllUp(lastEventTime)
                            } else {
                                gestureEngine.onCancel()
                            }
                            dispatchEvents(endEvents, 0.016f)
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val outline = MaterialTheme.colorScheme.outline
            val primary = MaterialTheme.colorScheme.primary

            // Subtle ambient crosshair showing live gyro motion when glancing down
            Canvas(modifier = Modifier.fillMaxSize().padding(28.dp)) {
                val cx = size.width / 2f
                val cy = size.height / 2f
                val rOuter = size.minDimension * 0.44f
                val rMid = size.minDimension * 0.27f
                val rInner = size.minDimension * 0.12f

                drawLine(outline.copy(alpha = 0.14f), Offset(0f, cy), Offset(size.width, cy), 0.7.dp.toPx())
                drawLine(outline.copy(alpha = 0.14f), Offset(cx, 0f), Offset(cx, size.height), 0.7.dp.toPx())

                drawCircle(outline.copy(alpha = 0.28f), rOuter, Offset(cx, cy), style = Stroke(0.9.dp.toPx()))
                drawCircle(outline.copy(alpha = 0.20f), rMid, Offset(cx, cy), style = Stroke(0.7.dp.toPx()))
                drawCircle(outline.copy(alpha = 0.15f), rInner, Offset(cx, cy), style = Stroke(0.5.dp.toPx()))

                if (enabled && sensorAvailable && !keyboardOpen) {
                    val maxOffset = rOuter * 0.85f
                    val (dx, dy) = tilt
                    val visualX = (dx * 6f).coerceIn(-maxOffset, maxOffset)
                    val visualY = (dy * 6f).coerceIn(-maxOffset, maxOffset)
                    val pos = Offset(cx + visualX, cy + visualY)

                    val haloScale = if (isHoldingLeft) 1.45f else cursorPulse
                    drawCircle(primary.copy(alpha = if (isHoldingLeft) 0.22f else 0.12f), 34f * haloScale, pos)
                    drawCircle(primary.copy(alpha = 0.28f), 14f, pos)
                    drawCircle(primary, if (isHoldingLeft) 10f else 8f, pos)
                    drawCircle(Color.White.copy(alpha = 0.85f), 3f, pos)
                }
            }

            // Transient gesture confirmation pill at top of surface
            androidx.compose.animation.AnimatedVisibility(
                visible = gestureBadge != null || isAppSwitcherActive,
                enter = fadeIn(tween(100)),
                exit = fadeOut(tween(220)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 18.dp)
            ) {
                val pillText = if (isAppSwitcherActive) {
                    "⌘+Tab · Tilt or swipe · Tap to select"
                } else {
                    gestureBadge.orEmpty()
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f))
                        .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), RoundedCornerShape(50))
                        .padding(horizontal = 16.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = pillText,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            // Quiet eyes-free gesture + customizable volume buttons guide at the bottom of the pad
            val volumeHint = if (volPassThroughSystem) {
                "Vol↑ / Vol↓ Phone Volume (customize in Settings)"
            } else {
                val upLabel = VolumeShortcutCatalog.find(volUpId).shortLabel
                val up2xAction = VolumeShortcutCatalog.find(volUpDoubleId)
                val downLabel = VolumeShortcutCatalog.find(volDownId).shortLabel
                if (up2xAction.id != "none") {
                    "Vol↑ $upLabel · 2× ${up2xAction.shortLabel}  |  Vol↓ $downLabel"
                } else {
                    "Vol↑ $upLabel  |  Vol↓ $downLabel"
                }
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 14.dp, vertical = 12.dp)
            ) {
                Text(
                    text = "1F Scroll (↕) · Back/Fwd (↔) · Tap Left · 2×Tap/Hold Drag  |  2F Right  |  3F Spaces",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.50f),
                    textAlign = TextAlign.Center
                )
                Text(
                    text = volumeHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.62f),
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun InlineAirKeyboardBar(
    context: Context,
    viewModel: AirMouseViewModel,
    onClose: () -> Unit
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    var value by remember {
        mutableStateOf(TextFieldValue(INLINE_KB_SENTINEL, TextRange(INLINE_KB_SENTINEL.length)))
    }
    var prev by remember { mutableStateOf(INLINE_KB_SENTINEL) }

    LaunchedEffect(Unit) {
        delay(80L)
        runCatching { focusRequester.requestFocus() }
        keyboardController?.show()
    }

    fun resetField() {
        prev = INLINE_KB_SENTINEL
        value = TextFieldValue(INLINE_KB_SENTINEL, TextRange(INLINE_KB_SENTINEL.length))
    }

    fun pasteClipboard() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val text = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() ?: return
        if (text.isNotEmpty()) viewModel.typeText(text)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (prev == INLINE_KB_SENTINEL) {
                    Text(
                        "Type to Mac…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = { new ->
                        val newText = new.text
                        val oldText = prev
                        if (oldText == newText) {
                            value = new
                            return@BasicTextField
                        }
                        val oldClean = oldText.removePrefix(INLINE_KB_SENTINEL)
                        val newClean = newText.removePrefix(INLINE_KB_SENTINEL)

                        if (newText.isEmpty() || !newText.startsWith(INLINE_KB_SENTINEL)) {
                            repeat(oldClean.length + 1) { viewModel.pressKey(HidKeyCode.BACKSPACE) }
                            resetField()
                            return@BasicTextField
                        }

                        var common = 0
                        val minLen = minOf(oldClean.length, newClean.length)
                        while (common < minLen && oldClean[common] == newClean[common]) common++

                        repeat(oldClean.length - common) { viewModel.pressKey(HidKeyCode.BACKSPACE) }
                        for (c in newClean.substring(common)) viewModel.typeChar(c)

                        value = new
                        prev = newText
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .onPreviewKeyEvent { ev ->
                            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (ev.key) {
                                Key.Enter, Key.NumPadEnter -> {
                                    viewModel.pressKey(HidKeyCode.ENTER)
                                    resetField()
                                    true
                                }
                                Key.Tab -> {
                                    viewModel.pressKey(HidKeyCode.TAB)
                                    true
                                }
                                Key.Escape -> {
                                    viewModel.pressKey(HidKeyCode.ESCAPE)
                                    true
                                }
                                else -> {
                                    val code = ev.utf16CodePoint
                                    if (code in 32..126) {
                                        viewModel.typeChar(code.toChar())
                                        true
                                    } else {
                                        false
                                    }
                                }
                            }
                        },
                    singleLine = true,
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    textStyle = TextStyle(
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = MaterialTheme.typography.bodyMedium.fontSize
                    ),
                    keyboardOptions = KeyboardOptions(
                        autoCorrect = false,
                        capitalization = KeyboardCapitalization.None,
                        imeAction = ImeAction.Send
                    ),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            viewModel.pressKey(HidKeyCode.ENTER)
                            resetField()
                        }
                    )
                )
            }

            IconButton(onClick = { pasteClipboard() }, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Outlined.ContentPaste,
                    contentDescription = "Paste to Mac",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }

            IconButton(
                onClick = {
                    keyboardController?.hide()
                    onClose()
                },
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    Icons.Outlined.Close,
                    contentDescription = "Close Keyboard",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // Quick action chips for instant couch typing (Spotlight, Esc, Enter)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            QuickInlineKeyChip(
                label = "⌘ Space",
                modifier = Modifier.weight(1f),
                onClick = { viewModel.pressKey(HidKeyCode.SPACE, MODIFIER_LEFT_GUI) }
            )
            QuickInlineKeyChip(
                label = "Esc",
                modifier = Modifier.weight(0.75f),
                onClick = { viewModel.pressKey(HidKeyCode.ESCAPE) }
            )
            QuickInlineKeyChip(
                label = "Enter ↵",
                modifier = Modifier.weight(1f),
                primary = true,
                onClick = {
                    viewModel.pressKey(HidKeyCode.ENTER)
                    resetField()
                }
            )
        }
    }
}

@Composable
private fun QuickInlineKeyChip(
    label: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .height(34.dp)
            .clip(shape)
            .background(
                if (primary) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
            )
            .border(
                1.dp,
                if (primary) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                shape
            )
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val ev = awaitPointerEvent(PointerEventPass.Main)
                    } while (ev.changes.any { it.pressed })
                    onClick()
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
            color = if (primary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
        )
    }
}
