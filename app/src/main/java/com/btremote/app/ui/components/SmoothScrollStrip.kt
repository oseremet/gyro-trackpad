package com.btremote.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.unit.dp
import com.btremote.app.network.MacCompanionClient
import com.btremote.app.ui.input.SmoothScrollController

/**
 * Thumb-friendly vertical scroll strip shared by TouchpadScreen and AirMouseScreen.
 *
 * Uses density-independent dp deltas, macOS-friendly anti-burst pacing, and trackpad-like
 * momentum decay on finger lift (cancelled immediately on next touch).
 */
@Composable
fun SmoothScrollStrip(
    scrollSpeed: Int,
    onScroll: (Int) -> Unit,
    modifier: Modifier = Modifier,
    resolutionMultiplierProvider: () -> Int = { 1 },
    macCompanion: MacCompanionClient? = null,
    invertScroll: Boolean = false
) {
    val coroutineScope = rememberCoroutineScope()
    val currentOnScroll by rememberUpdatedState(onScroll)
    val currentScrollSpeed by rememberUpdatedState(scrollSpeed)
    val currentMultiplierProvider by rememberUpdatedState(resolutionMultiplierProvider)
    val currentInvertScroll by rememberUpdatedState(invertScroll)
    var isTouching by remember { mutableStateOf(false) }

    val scrollController = remember(coroutineScope, macCompanion) {
        SmoothScrollController(
            scope = coroutineScope,
            onVerticalScroll = { tick -> currentOnScroll(tick) },
            resolutionMultiplierProvider = { currentMultiplierProvider() },
            macCompanion = macCompanion,
            invertProvider = { currentInvertScroll }
        )
    }

    DisposableEffect(scrollController) {
        onDispose { scrollController.cancel() }
    }

    val shape = RoundedCornerShape(20.dp)
    val borderColor = if (isTouching) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
    } else {
        MaterialTheme.colorScheme.outline
    }
    val tintColor = if (isTouching) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outline
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(
                if (isTouching) MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
                else MaterialTheme.colorScheme.surface
            )
            .border(1.dp, borderColor, shape)
            .pointerInput(scrollController) {
                awaitEachGesture {
                    val first = awaitFirstDown(requireUnconsumed = false)
                    var lastTimeMs = first.uptimeMillis
                    isTouching = true
                    scrollController.onTouchDown()
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            val change = event.changes.firstOrNull { it.pressed } ?: break
                            val nowMs = change.uptimeMillis
                            val dtSec = ((nowMs - lastTimeMs).coerceAtLeast(1L)) / 1000f
                            lastTimeMs = nowMs

                            val dyDp = change.positionChange().y / density
                            if (dyDp != 0f) {
                                scrollController.onVerticalDeltaDp(
                                    signedDeltaDp = -dyDp,
                                    scrollSpeed = currentScrollSpeed,
                                    dtSec = dtSec
                                )
                            }
                            change.consume()
                        }
                    } finally {
                        isTouching = false
                        scrollController.onTouchUp()
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                Icons.Outlined.KeyboardArrowUp,
                contentDescription = "Scroll up",
                tint = tintColor,
                modifier = Modifier.size(20.dp)
            )
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(60.dp)
                    .background(tintColor.copy(alpha = 0.45f))
            )
            Icon(
                Icons.Outlined.KeyboardArrowDown,
                contentDescription = "Scroll down",
                tint = tintColor,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
