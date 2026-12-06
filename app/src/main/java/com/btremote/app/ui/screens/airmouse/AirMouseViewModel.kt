package com.btremote.app.ui.screens.airmouse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.btremote.app.bluetooth.AppSwitcherController
import com.btremote.app.bluetooth.ConnectionState
import com.btremote.app.bluetooth.HidKeyCode
import com.btremote.app.bluetooth.HidServiceController
import com.btremote.app.bluetooth.MODIFIER_LEFT_ALT
import com.btremote.app.bluetooth.MODIFIER_LEFT_CTRL
import com.btremote.app.bluetooth.MODIFIER_LEFT_GUI
import com.btremote.app.bluetooth.MouseButtonMask
import com.btremote.app.data.AppPreferences
import com.btremote.app.data.HostProfileRepository
import com.btremote.app.data.PreferencesRepository
import com.btremote.app.network.MacCompanionClient
import com.btremote.app.sensor.AirMouseController
import com.btremote.app.sensor.AirMouseSensor
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class AirMouseViewModel @Inject constructor(
    private val controller: HidServiceController,
    private val sensor: AirMouseSensor,
    private val airMouseController: AirMouseController,
    private val appSwitcherController: AppSwitcherController,
    private val prefs: PreferencesRepository,
    private val profileRepo: HostProfileRepository
) : ViewModel() {

    val preferences: StateFlow<AppPreferences?> = prefs.preferences
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val effectiveTargetOs: StateFlow<String> =
        combine(prefs.preferences, profileRepo.state) { p, profilesState ->
            val profileOs = profilesState.active?.targetOs
            if (!profileOs.isNullOrBlank() && profileOs != "auto") profileOs else p.targetOs
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "mac")

    private val _sensorAvailable = MutableStateFlow(sensor.isAvailable())
    val sensorAvailable: StateFlow<Boolean> = _sensorAvailable.asStateFlow()

    val isGameModeAvailable: Boolean get() = airMouseController.isGameModeAvailable

    /** Live (visualX, visualY) velocity from the global AirMouseController (~60 Hz). */
    val tilt: StateFlow<Pair<Float, Float>> = airMouseController.tilt

    /** True while macOS Cmd+Tab App Switcher is interactively open. */
    val isAppSwitcherActive: StateFlow<Boolean> = appSwitcherController.isActive

    /** Bluetooth HID host connection state for the compact Air Pad status pill. */
    val connectionState: StateFlow<ConnectionState> = controller.connectionState

    /** Optional LAN/USB LinkpadHelper bridge for native 120Hz trackpad scroll & auto-keyboard. */
    val macCompanion: MacCompanionClient get() = controller.macCompanionClient
    val isMacHelperConnected: StateFlow<Boolean> = controller.macCompanionClient.isConnected
    val isMacTextInputFocused: StateFlow<Boolean> = controller.macCompanionClient.isMacTextInputFocused
    val hasNetworkPermission: StateFlow<Boolean> = controller.macCompanionClient.hasNetworkPermission

    private sealed class KeyOp {
        data class Press(val code: HidKeyCode, val modifier: Int, val holdMs: Long = 14L) : KeyOp()
        data class Type(val char: Char) : KeyOp()
    }

    private val keyQueue = Channel<KeyOp>(capacity = Channel.UNLIMITED)

    init {
        viewModelScope.launch(Dispatchers.IO) {
            keyQueue.consumeAsFlow().collect { op ->
                val sender = controller.reportSender
                if (!sender.isReady()) return@collect
                when (op) {
                    is KeyOp.Press -> sender.pressAndRelease(op.code, op.modifier, op.holdMs)
                    is KeyOp.Type -> sender.typeChar(op.char)
                }
            }
        }
    }

    fun calibrate() {
        airMouseController.calibrate()
        macCompanion.sendCenterCursor()
    }

    fun setAirScreenVisible(visible: Boolean) {
        airMouseController.setAirScreenVisible(visible)
    }

    fun setAirMousePausedForTyping(paused: Boolean) {
        airMouseController.setTemporarilyPaused(paused)
    }

    fun buttonPress(mask: MouseButtonMask, down: Boolean) {
        val sender = controller.reportSender
        if (!sender.isReady()) return
        sender.setMouseButton(mask.mask, down)
    }

    fun tapClick(mask: MouseButtonMask) {
        val sender = controller.reportSender
        if (!sender.isReady()) return
        viewModelScope.launch { sender.tapMouseClick(mask.mask) }
    }

    fun scroll(delta: Int) {
        val sender = controller.reportSender
        if (!sender.isReady()) return
        sender.queueScroll(delta)
    }

    fun hScroll(delta: Int) {
        val sender = controller.reportSender
        if (!sender.isReady()) return
        sender.queueHScroll(delta)
    }

    fun scrollResolutionMultiplier(): Int = controller.reportSender.getScrollResolutionMultiplier()

    // ── Inline Quick Keyboard helpers ──────────────────────────────────

    fun pressKey(code: HidKeyCode, modifier: Int = 0) {
        keyQueue.trySend(KeyOp.Press(code, modifier))
    }

    fun typeChar(c: Char) {
        keyQueue.trySend(KeyOp.Type(c))
    }

    fun typeText(text: String) {
        for (c in text) keyQueue.trySend(KeyOp.Type(c))
    }

    // ── macOS Trackpad 3-finger & 2-finger gesture shortcuts ───────────

    fun missionControl() {
        val isWinOrLinux = effectiveTargetOs.value == "windows" || effectiveTargetOs.value == "linux"
        if (isWinOrLinux) {
            sendCombo(HidKeyCode.TAB, MODIFIER_LEFT_GUI)
        } else {
            sendCombo(HidKeyCode.UP_ARROW, MODIFIER_LEFT_CTRL)
        }
    }

    fun appExpose() {
        val isWinOrLinux = effectiveTargetOs.value == "windows" || effectiveTargetOs.value == "linux"
        if (isWinOrLinux) {
            sendCombo(HidKeyCode.D, MODIFIER_LEFT_GUI)
        } else {
            sendCombo(HidKeyCode.DOWN_ARROW, MODIFIER_LEFT_CTRL)
        }
    }

    fun nextSpace() {
        val isWinOrLinux = effectiveTargetOs.value == "windows" || effectiveTargetOs.value == "linux"
        if (isWinOrLinux) {
            sendCombo(HidKeyCode.RIGHT_ARROW, MODIFIER_LEFT_CTRL or MODIFIER_LEFT_GUI)
        } else {
            sendCombo(HidKeyCode.RIGHT_ARROW, MODIFIER_LEFT_CTRL)
        }
    }

    fun prevSpace() {
        val isWinOrLinux = effectiveTargetOs.value == "windows" || effectiveTargetOs.value == "linux"
        if (isWinOrLinux) {
            sendCombo(HidKeyCode.LEFT_ARROW, MODIFIER_LEFT_CTRL or MODIFIER_LEFT_GUI)
        } else {
            sendCombo(HidKeyCode.LEFT_ARROW, MODIFIER_LEFT_CTRL)
        }
    }

    fun browserBack() {
        val isWinOrLinux = effectiveTargetOs.value == "windows" || effectiveTargetOs.value == "linux"
        if (isWinOrLinux) {
            sendCombo(HidKeyCode.LEFT_ARROW, MODIFIER_LEFT_ALT)
        } else {
            sendCombo(HidKeyCode.LEFT_BRACKET, MODIFIER_LEFT_GUI)
        }
    }

    fun browserForward() {
        val isWinOrLinux = effectiveTargetOs.value == "windows" || effectiveTargetOs.value == "linux"
        if (isWinOrLinux) {
            sendCombo(HidKeyCode.RIGHT_ARROW, MODIFIER_LEFT_ALT)
        } else {
            sendCombo(HidKeyCode.RIGHT_BRACKET, MODIFIER_LEFT_GUI)
        }
    }

    fun stepAppSwitcher(next: Boolean) {
        appSwitcherController.stepByTouch(next)
    }

    fun confirmAppSwitcher() {
        appSwitcherController.confirmAndClose()
    }

    private fun sendCombo(key: HidKeyCode, modifiers: Int) {
        keyQueue.trySend(KeyOp.Press(key, modifiers, holdMs = 20L))
    }

    fun setEnabled(enabled: Boolean) {
        viewModelScope.launch { prefs.setAirMouseEnabled(enabled) }
    }

    override fun onCleared() {
        airMouseController.setTemporarilyPaused(false)
        keyQueue.close()
        super.onCleared()
    }
}
