package com.btremote.app.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.btremote.app.bluetooth.VolumeShortcutCatalog
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.preferencesDataStore by preferencesDataStore(name = "bt_remote_prefs")

/**
 * A single user-defined shortcut button.
 *
 * @param id      Stable UUID string.
 * @param label   Display name shown on the button (e.g. "Screenshot").
 * @param os      "mac", "win", or "both".
 * @param modifiers Bitmask of HID modifier keys (CTRL/SHIFT/ALT/GUI).
 * @param keyCode HID key code byte value (0x00 = modifier-only combo).
 */
data class CustomShortcut(
    val id: String,
    val label: String,
    val os: String,       // "mac" | "win" | "both"
    val modifiers: Int,   // HID modifier bitmask
    val keyCode: Int      // HID key code (0x00–0x65)
) {
    /** Serialises to a single pipe-delimited string for DataStore storage. */
    fun serialise(): String = "$id|$label|$os|$modifiers|$keyCode"

    companion object {
        fun deserialise(raw: String): CustomShortcut? {
            val parts = raw.split("|").takeIf { it.size == 5 } ?: return null
            return runCatching {
                CustomShortcut(
                    id        = parts[0],
                    label     = parts[1],
                    os        = parts[2],
                    modifiers = parts[3].toInt(),
                    keyCode   = parts[4].toInt()
                )
            }.getOrNull()
        }

        /** Serialise list → one DataStore string. */
        fun encodeList(list: List<CustomShortcut>): String =
            list.joinToString(";") { it.serialise() }

        /** Deserialise DataStore string → list. */
        fun decodeList(raw: String): List<CustomShortcut> =
            if (raw.isBlank()) emptyList()
            else raw.split(";").mapNotNull { deserialise(it) }
    }
}
data class AppPreferences(
    val pointerSpeed: Int,
    val scrollSpeed: Int,
    val scrollInvert: Boolean,
    val airMouseEnabled: Boolean,
    val airMouseSensitivity: Int,
    val airMouseInvert: Boolean,
    val airMouseShowLeft: Boolean,
    val airMouseShowRight: Boolean,
    val airMouseShowMiddle: Boolean,
    val airMouseShowReset: Boolean,
    /** True = use TYPE_GAME_ROTATION_VECTOR (drift-free). False = raw gyroscope. */
    val airMouseGameMode: Boolean,
    /** True = map absolute phone orientation to screen coordinates when Mac Helper is connected. */
    val airMouseAbsoluteMode: Boolean,
    val scrollBarPosition: String,
    val mouseButtonLayout: String,
    val mouseButtonsPosition: String,
    val showShortcutsWin: Boolean,
    val showShortcutsMac: Boolean,
    val showFKeys: Boolean,
    val showArrows: Boolean,
    val showEdit: Boolean,
    val showMediaButtons: Boolean,
    val themeMode: String,
    val keepScreenOn: Boolean,
    val showOverLockScreen: Boolean,
    val touchVibrations: Boolean,
    /**
     * Controls what physical volume buttons do:
     *   "remote"             → send HID Consumer Volume Up/Down to PC
     *   "system"             → pass through to Android (device volume)
     *   "disabled"           → swallow key, do nothing
     *   "left_click"         → both buttons send left mouse click
     *   "right_click"        → both buttons send right mouse click
     *   "up_left_down_right" → Vol Up = left click, Vol Down = right click
     *   "up_right_down_left" → Vol Up = right click, Vol Down = left click
     *   "mac_app_switcher"   → Vol Up = hold left click, Vol Down = macOS Cmd+Tab switcher
     */
    val volumeButtonAction: String,
    /** Action ID from [VolumeShortcutCatalog] for Volume Up single press / hold. */
    val volUpAction: String,
    /** Action ID from [VolumeShortcutCatalog] for Volume Up quick double-press. */
    val volUpDoubleAction: String,
    /** Action ID from [VolumeShortcutCatalog] for Volume Down press / hold. */
    val volDownAction: String,
    /** When true, physical volume buttons control phone volume normally instead of remote shortcuts. */
    val volumeButtonsSystem: Boolean,
    val lastConnectedDeviceAddress: String,
    val directInputMode: Boolean,
    val fullscreenMode: Boolean,
    val showAndroidNavButtons: Boolean,
    val targetOs: String,
    /** True to show persistent status bar notification to prevent OS reclaim. */
    val backgroundServiceNotification: Boolean,
    /** True after the user completes or skips onboarding. */
    val onboardingComplete: Boolean,
    /** User-defined custom shortcut buttons. */
    val customShortcuts: List<CustomShortcut>,
    /** True to show the custom shortcuts row in KeyboardScreen. */
    val showCustomShortcuts: Boolean
) {
    companion object {
        val DEFAULT = AppPreferences(
            pointerSpeed = 8,
            scrollSpeed = 5,
            scrollInvert = false,
            airMouseEnabled = false,
            airMouseSensitivity = 8,
            airMouseInvert = false,
            airMouseShowLeft = true,
            airMouseShowRight = true,
            airMouseShowMiddle = false,
            airMouseShowReset = false,
            airMouseGameMode = true,
            airMouseAbsoluteMode = true,
            scrollBarPosition = "right",
            mouseButtonLayout = "left_right",
            mouseButtonsPosition = "bottom",
            showShortcutsWin = false,
            showShortcutsMac = true,
            showFKeys = false,
            showArrows = false,
            showEdit = false,
            showMediaButtons = false,
            themeMode = "system",
            keepScreenOn = false,
            showOverLockScreen = true,
            touchVibrations = true,
            volumeButtonAction = "mac_app_switcher",
            volUpAction = VolumeShortcutCatalog.DEFAULT_VOL_UP,
            volUpDoubleAction = VolumeShortcutCatalog.DEFAULT_VOL_UP_DOUBLE,
            volDownAction = VolumeShortcutCatalog.DEFAULT_VOL_DOWN,
            volumeButtonsSystem = false,
            lastConnectedDeviceAddress = "",
            directInputMode = false,
            fullscreenMode = false,
            showAndroidNavButtons = false,
            targetOs = "auto",
            backgroundServiceNotification = false,
            onboardingComplete = false,
            customShortcuts = emptyList(),
            showCustomShortcuts = false
        )
    }
}

@Singleton
class PreferencesRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val dataStore = context.preferencesDataStore

    private object Keys {
        val POINTER_SPEED          = intPreferencesKey("pointer_speed")
        val SCROLL_SPEED           = intPreferencesKey("scroll_speed")
        val SCROLL_INVERT          = booleanPreferencesKey("scroll_invert")
        val AIR_MOUSE_ENABLED      = booleanPreferencesKey("air_mouse_enabled")
        val AIR_MOUSE_SENSITIVITY  = intPreferencesKey("air_mouse_sensitivity")
        val AIR_MOUSE_INVERT       = booleanPreferencesKey("air_mouse_invert")
        val AIR_MOUSE_SHOW_LEFT    = booleanPreferencesKey("air_mouse_show_left")
        val AIR_MOUSE_SHOW_RIGHT   = booleanPreferencesKey("air_mouse_show_right")
        val AIR_MOUSE_SHOW_MIDDLE  = booleanPreferencesKey("air_mouse_show_middle")
        val AIR_MOUSE_SHOW_RESET   = booleanPreferencesKey("air_mouse_show_reset")
        val AIR_MOUSE_GAME_MODE    = booleanPreferencesKey("air_mouse_game_mode")
        val AIR_MOUSE_ABSOLUTE_MODE = booleanPreferencesKey("air_mouse_absolute_mode")
        val SCROLL_BAR_POSITION    = stringPreferencesKey("scroll_bar_position")
        val MOUSE_BUTTON_LAYOUT    = stringPreferencesKey("mouse_button_layout")
        val MOUSE_BUTTONS_POSITION = stringPreferencesKey("mouse_buttons_position")
        val SHOW_SHORTCUTS_WIN     = booleanPreferencesKey("show_shortcuts_win")
        val SHOW_SHORTCUTS_MAC     = booleanPreferencesKey("show_shortcuts_mac")
        val SHOW_FKEYS             = booleanPreferencesKey("show_fkeys")
        val SHOW_ARROWS            = booleanPreferencesKey("show_arrows")
        val SHOW_EDIT              = booleanPreferencesKey("show_edit")
        val SHOW_MEDIA_BUTTONS     = booleanPreferencesKey("show_media_buttons")
        val THEME_MODE             = stringPreferencesKey("theme_mode")
        val KEEP_SCREEN_ON         = booleanPreferencesKey("keep_screen_on")
        val SHOW_OVER_LOCK_SCREEN  = booleanPreferencesKey("show_over_lock_screen")
        val TOUCH_VIBRATIONS       = booleanPreferencesKey("touch_vibrations")
        val VOLUME_BUTTON_ACTION   = stringPreferencesKey("volume_button_action")
        val VOL_UP_ACTION          = stringPreferencesKey("vol_up_action")
        val VOL_UP_DOUBLE_ACTION   = stringPreferencesKey("vol_up_double_action")
        val VOL_DOWN_ACTION        = stringPreferencesKey("vol_down_action")
        val VOLUME_BUTTONS_SYSTEM  = booleanPreferencesKey("volume_buttons_system")
        val LAST_DEVICE_ADDRESS    = stringPreferencesKey("last_connected_device_address")
        val DIRECT_INPUT_MODE      = booleanPreferencesKey("direct_input_mode")
        val FULLSCREEN_MODE        = booleanPreferencesKey("fullscreen_mode")
        val SHOW_ANDROID_NAV_BUTTONS = booleanPreferencesKey("show_android_nav_buttons")
        val TARGET_OS              = stringPreferencesKey("target_os")
        val BACKGROUND_SERVICE_NOTIFICATION = booleanPreferencesKey("background_service_notification")
        val ONBOARDING_COMPLETE    = booleanPreferencesKey("onboarding_complete")
        val CUSTOM_SHORTCUTS       = stringPreferencesKey("custom_shortcuts")
        val SHOW_CUSTOM_SHORTCUTS  = booleanPreferencesKey("show_custom_shortcuts")
    }

    val preferences: Flow<AppPreferences> = dataStore.data.map { it.toAppPreferences() }

    private fun Preferences.toAppPreferences() = AppPreferences(
        pointerSpeed              = this[Keys.POINTER_SPEED] ?: 8,
        scrollSpeed               = this[Keys.SCROLL_SPEED] ?: 5,
        scrollInvert              = this[Keys.SCROLL_INVERT] ?: false,
        airMouseEnabled           = this[Keys.AIR_MOUSE_ENABLED] ?: false,
        airMouseSensitivity       = this[Keys.AIR_MOUSE_SENSITIVITY] ?: 8,
        airMouseInvert            = this[Keys.AIR_MOUSE_INVERT] ?: false,
        airMouseShowLeft          = this[Keys.AIR_MOUSE_SHOW_LEFT] ?: true,
        airMouseShowRight         = this[Keys.AIR_MOUSE_SHOW_RIGHT] ?: true,
        airMouseShowMiddle        = this[Keys.AIR_MOUSE_SHOW_MIDDLE] ?: false,
        airMouseShowReset         = this[Keys.AIR_MOUSE_SHOW_RESET] ?: false,
        airMouseGameMode          = this[Keys.AIR_MOUSE_GAME_MODE] ?: true,
        airMouseAbsoluteMode      = this[Keys.AIR_MOUSE_ABSOLUTE_MODE] ?: true,
        scrollBarPosition         = this[Keys.SCROLL_BAR_POSITION] ?: "right",
        mouseButtonLayout         = this[Keys.MOUSE_BUTTON_LAYOUT] ?: "left_right",
        mouseButtonsPosition      = this[Keys.MOUSE_BUTTONS_POSITION] ?: "bottom",
        showShortcutsWin          = this[Keys.SHOW_SHORTCUTS_WIN] ?: false,
        showShortcutsMac          = this[Keys.SHOW_SHORTCUTS_MAC] ?: true,
        showFKeys                 = this[Keys.SHOW_FKEYS] ?: false,
        showArrows                = this[Keys.SHOW_ARROWS] ?: false,
        showEdit                  = this[Keys.SHOW_EDIT] ?: false,
        showMediaButtons          = this[Keys.SHOW_MEDIA_BUTTONS] ?: false,
        themeMode                 = this[Keys.THEME_MODE] ?: "system",
        keepScreenOn              = this[Keys.KEEP_SCREEN_ON] ?: false,
        showOverLockScreen        = this[Keys.SHOW_OVER_LOCK_SCREEN] ?: true,
        touchVibrations           = this[Keys.TOUCH_VIBRATIONS] ?: true,
        volumeButtonAction        = this[Keys.VOLUME_BUTTON_ACTION] ?: "mac_app_switcher",
        volUpAction               = this[Keys.VOL_UP_ACTION] ?: VolumeShortcutCatalog.DEFAULT_VOL_UP,
        volUpDoubleAction         = this[Keys.VOL_UP_DOUBLE_ACTION] ?: VolumeShortcutCatalog.DEFAULT_VOL_UP_DOUBLE,
        volDownAction             = this[Keys.VOL_DOWN_ACTION] ?: VolumeShortcutCatalog.DEFAULT_VOL_DOWN,
        volumeButtonsSystem       = this[Keys.VOLUME_BUTTONS_SYSTEM] ?: (this[Keys.VOLUME_BUTTON_ACTION] == "system"),
        lastConnectedDeviceAddress = this[Keys.LAST_DEVICE_ADDRESS] ?: "",
        directInputMode           = this[Keys.DIRECT_INPUT_MODE] ?: false,
        fullscreenMode            = this[Keys.FULLSCREEN_MODE] ?: false,
        showAndroidNavButtons     = this[Keys.SHOW_ANDROID_NAV_BUTTONS] ?: false,
        targetOs                  = this[Keys.TARGET_OS] ?: "auto",
        backgroundServiceNotification = this[Keys.BACKGROUND_SERVICE_NOTIFICATION] ?: false,
        onboardingComplete        = this[Keys.ONBOARDING_COMPLETE] ?: false,
        customShortcuts           = CustomShortcut.decodeList(this[Keys.CUSTOM_SHORTCUTS] ?: ""),
        showCustomShortcuts       = this[Keys.SHOW_CUSTOM_SHORTCUTS] ?: false
    )

    suspend fun setPointerSpeed(value: Int)           = dataStore.edit { it[Keys.POINTER_SPEED] = value }
    suspend fun setScrollSpeed(value: Int)            = dataStore.edit { it[Keys.SCROLL_SPEED] = value }
    suspend fun setScrollInvert(value: Boolean)       = dataStore.edit { it[Keys.SCROLL_INVERT] = value }
    suspend fun setAirMouseEnabled(value: Boolean)    = dataStore.edit { it[Keys.AIR_MOUSE_ENABLED] = value }
    suspend fun setAirMouseSensitivity(value: Int)    = dataStore.edit { it[Keys.AIR_MOUSE_SENSITIVITY] = value }
    suspend fun setAirMouseInvert(value: Boolean)     = dataStore.edit { it[Keys.AIR_MOUSE_INVERT] = value }
    suspend fun setAirMouseShowLeft(value: Boolean)   = dataStore.edit { it[Keys.AIR_MOUSE_SHOW_LEFT] = value }
    suspend fun setAirMouseShowRight(value: Boolean)  = dataStore.edit { it[Keys.AIR_MOUSE_SHOW_RIGHT] = value }
    suspend fun setAirMouseShowMiddle(value: Boolean) = dataStore.edit { it[Keys.AIR_MOUSE_SHOW_MIDDLE] = value }
    suspend fun setAirMouseShowReset(value: Boolean)  = dataStore.edit { it[Keys.AIR_MOUSE_SHOW_RESET] = value }
    suspend fun setAirMouseGameMode(value: Boolean)   = dataStore.edit { it[Keys.AIR_MOUSE_GAME_MODE] = value }
    suspend fun setAirMouseAbsoluteMode(value: Boolean) = dataStore.edit { it[Keys.AIR_MOUSE_ABSOLUTE_MODE] = value }
    suspend fun setScrollBarPosition(value: String)   = dataStore.edit { it[Keys.SCROLL_BAR_POSITION] = value }
    suspend fun setMouseButtonLayout(value: String)   = dataStore.edit { it[Keys.MOUSE_BUTTON_LAYOUT] = value }
    suspend fun setMouseButtonsPosition(value: String)= dataStore.edit { it[Keys.MOUSE_BUTTONS_POSITION] = value }
    suspend fun setShowShortcutsWin(value: Boolean)   = dataStore.edit { it[Keys.SHOW_SHORTCUTS_WIN] = value }
    suspend fun setShowShortcutsMac(value: Boolean)   = dataStore.edit { it[Keys.SHOW_SHORTCUTS_MAC] = value }
    suspend fun setShowFKeys(value: Boolean)          = dataStore.edit { it[Keys.SHOW_FKEYS] = value }
    suspend fun setShowArrows(value: Boolean)         = dataStore.edit { it[Keys.SHOW_ARROWS] = value }
    suspend fun setShowEdit(value: Boolean)           = dataStore.edit { it[Keys.SHOW_EDIT] = value }
    suspend fun setShowMediaButtons(value: Boolean)   = dataStore.edit { it[Keys.SHOW_MEDIA_BUTTONS] = value }
    suspend fun setThemeMode(value: String)           = dataStore.edit { it[Keys.THEME_MODE] = value }
    suspend fun setKeepScreenOn(value: Boolean)       = dataStore.edit { it[Keys.KEEP_SCREEN_ON] = value }
    suspend fun setShowOverLockScreen(value: Boolean) = dataStore.edit { it[Keys.SHOW_OVER_LOCK_SCREEN] = value }
    suspend fun setTouchVibrations(value: Boolean)    = dataStore.edit { it[Keys.TOUCH_VIBRATIONS] = value }
    suspend fun setVolumeButtonAction(value: String)  = dataStore.edit { it[Keys.VOLUME_BUTTON_ACTION] = value }
    suspend fun setVolUpAction(value: String)         = dataStore.edit { it[Keys.VOL_UP_ACTION] = value }
    suspend fun setVolUpDoubleAction(value: String)   = dataStore.edit { it[Keys.VOL_UP_DOUBLE_ACTION] = value }
    suspend fun setVolDownAction(value: String)       = dataStore.edit { it[Keys.VOL_DOWN_ACTION] = value }
    suspend fun setVolumeButtonsSystem(value: Boolean)= dataStore.edit { it[Keys.VOLUME_BUTTONS_SYSTEM] = value }
    suspend fun setLastConnectedDeviceAddress(value: String) = dataStore.edit { it[Keys.LAST_DEVICE_ADDRESS] = value }
    suspend fun setDirectInputMode(value: Boolean)    = dataStore.edit { it[Keys.DIRECT_INPUT_MODE] = value }
    suspend fun setFullscreenMode(value: Boolean)     = dataStore.edit { it[Keys.FULLSCREEN_MODE] = value }
    suspend fun setShowAndroidNavButtons(value: Boolean) = dataStore.edit { it[Keys.SHOW_ANDROID_NAV_BUTTONS] = value }
    suspend fun setTargetOs(value: String)            = dataStore.edit { it[Keys.TARGET_OS] = value }
    suspend fun setBackgroundServiceNotification(value: Boolean) = dataStore.edit { it[Keys.BACKGROUND_SERVICE_NOTIFICATION] = value }
    suspend fun setOnboardingComplete(value: Boolean) = dataStore.edit { it[Keys.ONBOARDING_COMPLETE] = value }
    suspend fun setCustomShortcuts(list: List<CustomShortcut>) =
        dataStore.edit { it[Keys.CUSTOM_SHORTCUTS] = CustomShortcut.encodeList(list) }
    suspend fun setShowCustomShortcuts(value: Boolean) = dataStore.edit { it[Keys.SHOW_CUSTOM_SHORTCUTS] = value }
}
