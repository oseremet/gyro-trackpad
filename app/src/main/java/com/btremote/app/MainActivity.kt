package com.btremote.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.btremote.app.bluetooth.AppSwitcherController
import com.btremote.app.bluetooth.ConnectionState
import com.btremote.app.bluetooth.HidServiceController
import com.btremote.app.bluetooth.MouseButtonMask
import com.btremote.app.bluetooth.VolumeShortcutCatalog
import com.btremote.app.bluetooth.VolumeShortcutCatalog.Execution
import com.btremote.app.data.PreferencesRepository
import com.btremote.app.ui.navigation.BTRemoteNavGraph
import com.btremote.app.ui.theme.BTRemoteTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private data class VolumeKeyConfig(
        val volUpAction: String = VolumeShortcutCatalog.DEFAULT_VOL_UP,
        val volUpDoubleAction: String = VolumeShortcutCatalog.DEFAULT_VOL_UP_DOUBLE,
        val volDownAction: String = VolumeShortcutCatalog.DEFAULT_VOL_DOWN,
        val passThroughSystem: Boolean = false
    )

    @Inject lateinit var controller: HidServiceController
    @Inject lateinit var preferencesRepository: PreferencesRepository
    @Inject lateinit var appSwitcherController: AppSwitcherController

    @Volatile
    private var serviceStarted: Boolean = false

    private lateinit var volumeConfigFlow: StateFlow<VolumeKeyConfig>

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants[Manifest.permission.BLUETOOTH_CONNECT] == true) {
            startServiceOnce()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        volumeConfigFlow = preferencesRepository.preferences
            .map {
                VolumeKeyConfig(
                    volUpAction = it.volUpAction,
                    volUpDoubleAction = it.volUpDoubleAction,
                    volDownAction = it.volDownAction,
                    passThroughSystem = it.volumeButtonsSystem
                )
            }
            .stateIn(lifecycleScope, SharingStarted.Eagerly, VolumeKeyConfig())

        ensurePermissionsAndStart()

        setContent {
            val prefs by preferencesRepository.preferences.collectAsState(initial = null)
            val themeMode = prefs?.themeMode ?: "system"

            LaunchedEffect(prefs?.keepScreenOn) {
                if (prefs?.keepScreenOn == true) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
            LaunchedEffect(prefs?.showOverLockScreen) {
                applyOverLockScreen(prefs?.showOverLockScreen ?: false)
            }
            LaunchedEffect(prefs?.fullscreenMode) {
                applyFullscreen(prefs?.fullscreenMode ?: false)
            }

            val onboardingDone by preferencesRepository.preferences
                .map { it.onboardingComplete }
                .collectAsState(initial = null)

            BTRemoteTheme(themeMode = themeMode) {
                val start = when (onboardingDone) {
                    false -> com.btremote.app.ui.navigation.Routes.ONBOARDING
                    true  -> com.btremote.app.ui.navigation.Routes.HOME
                    null  -> null
                }
                if (start != null) {
                    androidx.compose.runtime.key(start) {
                        BTRemoteNavGraph(startDestination = start)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        controller.airMouseController.setAppInForeground(true)
        controller.macCompanionClient.refreshPermissionState()
        if (!serviceStarted && hasBluetoothPermissions()) {
            startServiceOnce()
        }
    }

    private fun ensurePermissionsAndStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (hasBluetoothPermissions()) {
                startServiceOnce()
            } else {
                val toRequest = mutableListOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN
                )
                permLauncher.launch(toRequest.toTypedArray())
            }
        } else {
            startServiceOnce()
        }
    }

    private fun hasBluetoothPermissions(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val connect = ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
        return connect == PackageManager.PERMISSION_GRANTED
    }

    private fun startServiceOnce() {
        if (serviceStarted) return
        serviceStarted = true
        lifecycleScope.launch {
            val bgRun = preferencesRepository.preferences.first().backgroundServiceNotification
            controller.start(bgRun)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onPause() {
        controller.airMouseController.setAppInForeground(false)
        cancelPendingVolumeActions()
        releaseHeldVolumeMouseButtons()
        appSwitcherController.cancel()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            cancelPendingVolumeActions()
            releaseHeldVolumeMouseButtons()
            appSwitcherController.cancel()
        }
    }

    override fun onDestroy() {
        cancelPendingVolumeActions()
        releaseHeldVolumeMouseButtons()
        appSwitcherController.cancel()
        super.onDestroy()
        if (isFinishing && serviceStarted) {
            controller.stop()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (handleVolumeKey(keyCode, isDown = true, repeatCount = event?.repeatCount ?: 0)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (handleVolumeKey(keyCode, isDown = false, repeatCount = 0)) return true
        return super.onKeyUp(keyCode, event)
    }

    @Volatile
    private var lastPassThroughSystem: Boolean = false

    // Tracks physical volume keys currently held down as mouse buttons (keyCode -> MouseButtonMask.mask)
    private val heldVolumeMouseButtons = mutableMapOf<Int, Int>()

    // Vol-Up single/hold vs double-press disambiguation state
    private var volUpHoldJob: Job? = null
    private var volUpPendingSingleJob: Job? = null
    private var volUpConsumedAsDouble: Boolean = false
    private var volUpDeferredSingleExec: Execution? = null

    private fun cancelPendingVolumeActions() {
        volUpHoldJob?.cancel(); volUpHoldJob = null
        volUpPendingSingleJob?.cancel(); volUpPendingSingleJob = null
        volUpConsumedAsDouble = false
        volUpDeferredSingleExec = null
    }

    private fun releaseHeldVolumeMouseButtons() {
        if (heldVolumeMouseButtons.isEmpty()) return
        val masksToRelease = heldVolumeMouseButtons.values.toList()
        heldVolumeMouseButtons.clear()
        for (mask in masksToRelease) {
            controller.reportSender.setMouseButton(mask, false)
        }
    }

    private fun executeOneShot(exec: Execution) {
        when (exec) {
            Execution.None -> Unit
            is Execution.MouseButton -> {
                lifecycleScope.launch { controller.reportSender.tapMouseClick(exec.mask.mask) }
            }
            Execution.MacAppSwitcher -> {
                appSwitcherController.onVolumeDownPress()
                appSwitcherController.onVolumeDownRelease()
            }
            Execution.CenterCursor -> {
                controller.airMouseController.calibrate()
                controller.macCompanionClient.sendCenterCursor()
            }
            is Execution.KeyCombo -> {
                lifecycleScope.launch {
                    controller.reportSender.pressAndRelease(exec.key, exec.modifiers, holdMs = 24L)
                }
            }
            is Execution.Consumer -> {
                lifecycleScope.launch {
                    controller.reportSender.sendConsumerKey(exec.usage)
                }
            }
        }
    }

    private fun handleVolumeKey(keyCode: Int, isDown: Boolean, repeatCount: Int): Boolean {
        val isVolume = keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if (!isVolume) return false

        // Always handle key-up cleanly so buttons/modifiers can never stick
        if (!isDown) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && appSwitcherController.isCmdHeld) {
                appSwitcherController.onVolumeDownRelease()
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                volUpHoldJob?.cancel()
                volUpHoldJob = null
                if (volUpConsumedAsDouble) {
                    volUpConsumedAsDouble = false
                    return true
                }
                val heldMask = heldVolumeMouseButtons.remove(keyCode)
                if (heldMask != null) {
                    if (heldMask !in heldVolumeMouseButtons.values) {
                        controller.reportSender.setMouseButton(heldMask, false)
                    }
                    volUpDeferredSingleExec = null
                    return true
                }
                val deferred = volUpDeferredSingleExec
                if (deferred != null) {
                    volUpDeferredSingleExec = null
                    volUpPendingSingleJob?.cancel()
                    volUpPendingSingleJob = lifecycleScope.launch {
                        delay(VOL_UP_DOUBLE_PRESS_WINDOW_MS)
                        volUpPendingSingleJob = null
                        executeOneShot(deferred)
                    }
                    return true
                }
            } else {
                val heldMask = heldVolumeMouseButtons.remove(keyCode)
                if (heldMask != null) {
                    if (heldMask !in heldVolumeMouseButtons.values) {
                        controller.reportSender.setMouseButton(heldMask, false)
                    }
                    return true
                }
            }
            if (controller.connectionState.value is ConnectionState.Connected) {
                return !lastPassThroughSystem
            }
            return false
        }

        val state = controller.connectionState.value
        if (state !is ConnectionState.Connected) return false

        val cfg = volumeConfigFlow.value
        lastPassThroughSystem = cfg.passThroughSystem
        if (cfg.passThroughSystem) return false

        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (appSwitcherController.isActive.value) {
                if (repeatCount == 0) appSwitcherController.confirmAndClose()
                return true
            }
            if (repeatCount > 0) return true

            val singleExec = VolumeShortcutCatalog.find(cfg.volUpAction).execution
            val doubleExec = VolumeShortcutCatalog.find(cfg.volUpDoubleAction).execution

            if (doubleExec == Execution.None) {
                if (singleExec is Execution.MouseButton) {
                    heldVolumeMouseButtons[keyCode] = singleExec.mask.mask
                    controller.reportSender.setMouseButton(singleExec.mask.mask, true)
                } else {
                    executeOneShot(singleExec)
                }
                return true
            }

            // Double-press configured on Volume Up:
            if (volUpPendingSingleJob?.isActive == true) {
                // Second press arrived inside double-press window -> fire double-press shortcut!
                volUpPendingSingleJob?.cancel()
                volUpPendingSingleJob = null
                volUpHoldJob?.cancel()
                volUpHoldJob = null
                volUpDeferredSingleExec = null
                volUpConsumedAsDouble = true
                executeOneShot(doubleExec)
                return true
            }

            volUpConsumedAsDouble = false
            volUpDeferredSingleExec = singleExec
            if (singleExec is Execution.MouseButton) {
                // Holding Vol-Up (>= 170ms) engages MouseButton drag immediately without waiting!
                volUpHoldJob?.cancel()
                volUpHoldJob = lifecycleScope.launch {
                    delay(VOL_UP_HOLD_DRAG_MS)
                    volUpDeferredSingleExec = null
                    heldVolumeMouseButtons[keyCode] = singleExec.mask.mask
                    controller.reportSender.setMouseButton(singleExec.mask.mask, true)
                }
            }
            return true
        }

        // Volume Down
        val downExec = VolumeShortcutCatalog.find(cfg.volDownAction).execution
        when (downExec) {
            Execution.MacAppSwitcher -> {
                if (repeatCount == 0) appSwitcherController.onVolumeDownPress()
            }
            is Execution.MouseButton -> {
                if (repeatCount == 0 && !heldVolumeMouseButtons.containsKey(keyCode)) {
                    heldVolumeMouseButtons[keyCode] = downExec.mask.mask
                    controller.reportSender.setMouseButton(downExec.mask.mask, true)
                }
            }
            else -> {
                if (repeatCount == 0) executeOneShot(downExec)
            }
        }
        return true
    }

    private fun applyOverLockScreen(enable: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(enable)
            setTurnScreenOn(enable)
        } else {
            @Suppress("DEPRECATION")
            if (enable) {
                window.addFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                )
            } else {
                window.clearFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                )
            }
        }
    }

    private fun applyFullscreen(enable: Boolean) {
        @Suppress("DEPRECATION")
        if (enable) {
            window.decorView.systemUiVisibility = (
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or
                    android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                )
        } else {
            window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_VISIBLE
        }
    }

    companion object {
        private const val VOL_UP_HOLD_DRAG_MS = 170L
        private const val VOL_UP_DOUBLE_PRESS_WINDOW_MS = 240L
    }
}
