package com.btremote.app.bluetooth

/**
 * Curated catalog of assignable physical Volume-button actions tailored for
 * macOS developers and everyday couch/desktop workflows.
 */
object VolumeShortcutCatalog {

    enum class Category(val title: String) {
        MOUSE_SYSTEM("Mouse & System"),
        SCREENSHOT("Screenshot & Capture"),
        DEVELOPER("Developer & Editing"),
        WINDOW_MEDIA("Windows, Browser & Media")
    }

    sealed class Execution {
        object None : Execution()
        data class MouseButton(val mask: MouseButtonMask) : Execution()
        object MacAppSwitcher : Execution()
        object CenterCursor : Execution()
        data class KeyCombo(val key: HidKeyCode, val modifiers: Int) : Execution()
        data class Consumer(val usage: ConsumerUsage) : Execution()
    }

    data class Action(
        val id: String,
        val label: String,
        val shortLabel: String,
        val badge: String,
        val category: Category,
        val execution: Execution,
        /** True when this action is valid for double-press slots (single-shot / non-hold). */
        val allowOnDoublePress: Boolean = true
    )

    const val DEFAULT_VOL_UP = "left_click"
    const val DEFAULT_VOL_UP_DOUBLE = "screenshot_clipboard"
    const val DEFAULT_VOL_DOWN = "mac_app_switcher"

    private const val CMD = MODIFIER_LEFT_GUI
    private const val SHIFT = MODIFIER_LEFT_SHIFT
    private const val CTRL = MODIFIER_LEFT_CTRL

    val allActions: List<Action> = listOf(
        // ── Mouse & System ────────────────────────────────────────────────
        Action(
            id = "left_click",
            label = "Left Click / Hold Drag",
            shortLabel = "Left/Drag",
            badge = "L-Click",
            category = Category.MOUSE_SYSTEM,
            execution = Execution.MouseButton(MouseButtonMask.LEFT)
        ),
        Action(
            id = "right_click",
            label = "Right Click",
            shortLabel = "Right",
            badge = "R-Click",
            category = Category.MOUSE_SYSTEM,
            execution = Execution.MouseButton(MouseButtonMask.RIGHT)
        ),
        Action(
            id = "middle_click",
            label = "Middle Click (Open in Tab)",
            shortLabel = "Middle",
            badge = "M-Click",
            category = Category.MOUSE_SYSTEM,
            execution = Execution.MouseButton(MouseButtonMask.MIDDLE)
        ),
        Action(
            id = "mac_app_switcher",
            label = "⌘+Tab App Switcher (Gyro)",
            shortLabel = "⌘Tab",
            badge = "⌘Tab",
            category = Category.MOUSE_SYSTEM,
            execution = Execution.MacAppSwitcher,
            allowOnDoublePress = false
        ),
        Action(
            id = "center_cursor",
            label = "Find & Center Cursor on TV",
            shortLabel = "Find Cursor",
            badge = "Center",
            category = Category.MOUSE_SYSTEM,
            execution = Execution.CenterCursor
        ),
        Action(
            id = "none",
            label = "Disabled",
            shortLabel = "Off",
            badge = "Off",
            category = Category.MOUSE_SYSTEM,
            execution = Execution.None
        ),

        // ── Screenshot & Capture ──────────────────────────────────────────
        Action(
            id = "screenshot_clipboard",
            label = "Screenshot Area → Clipboard",
            shortLabel = "⌘⇧⌃4 SS",
            badge = "⌘⇧⌃4",
            category = Category.SCREENSHOT,
            execution = Execution.KeyCombo(HidKeyCode.NUM_4, CMD or SHIFT or CTRL)
        ),
        Action(
            id = "screenshot_file",
            label = "Screenshot Area → Save File",
            shortLabel = "⌘⇧4 SS",
            badge = "⌘⇧4",
            category = Category.SCREENSHOT,
            execution = Execution.KeyCombo(HidKeyCode.NUM_4, CMD or SHIFT)
        ),
        Action(
            id = "screenshot_menu",
            label = "Screenshot & Screen Record Menu",
            shortLabel = "⌘⇧5 Rec",
            badge = "⌘⇧5",
            category = Category.SCREENSHOT,
            execution = Execution.KeyCombo(HidKeyCode.NUM_5, CMD or SHIFT)
        ),

        // ── Developer & Editing ───────────────────────────────────────────
        Action(
            id = "spotlight",
            label = "Spotlight / Launcher",
            shortLabel = "⌘Space",
            badge = "⌘Space",
            category = Category.DEVELOPER,
            execution = Execution.KeyCombo(HidKeyCode.SPACE, CMD)
        ),
        Action(
            id = "command_palette",
            label = "Command Palette (VS Code / Cursor)",
            shortLabel = "⌘⇧P",
            badge = "⌘⇧P",
            category = Category.DEVELOPER,
            execution = Execution.KeyCombo(HidKeyCode.P, CMD or SHIFT)
        ),
        Action(
            id = "quick_open",
            label = "Quick Open File",
            shortLabel = "⌘P",
            badge = "⌘P",
            category = Category.DEVELOPER,
            execution = Execution.KeyCombo(HidKeyCode.P, CMD)
        ),
        Action(
            id = "toggle_terminal",
            label = "Toggle IDE Terminal",
            shortLabel = "⌃` Term",
            badge = "⌃`",
            category = Category.DEVELOPER,
            execution = Execution.KeyCombo(HidKeyCode.GRAVE, CTRL)
        ),
        Action(
            id = "copy",
            label = "Copy",
            shortLabel = "⌘C",
            badge = "⌘C",
            category = Category.DEVELOPER,
            execution = Execution.KeyCombo(HidKeyCode.C, CMD)
        ),
        Action(
            id = "paste",
            label = "Paste",
            shortLabel = "⌘V",
            badge = "⌘V",
            category = Category.DEVELOPER,
            execution = Execution.KeyCombo(HidKeyCode.V, CMD)
        ),
        Action(
            id = "undo",
            label = "Undo",
            shortLabel = "⌘Z",
            badge = "⌘Z",
            category = Category.DEVELOPER,
            execution = Execution.KeyCombo(HidKeyCode.Z, CMD)
        ),
        Action(
            id = "redo",
            label = "Redo",
            shortLabel = "⌘⇧Z",
            badge = "⌘⇧Z",
            category = Category.DEVELOPER,
            execution = Execution.KeyCombo(HidKeyCode.Z, CMD or SHIFT)
        ),
        Action(
            id = "find",
            label = "Find",
            shortLabel = "⌘F",
            badge = "⌘F",
            category = Category.DEVELOPER,
            execution = Execution.KeyCombo(HidKeyCode.F, CMD)
        ),
        Action(
            id = "save",
            label = "Save",
            shortLabel = "⌘S",
            badge = "⌘S",
            category = Category.DEVELOPER,
            execution = Execution.KeyCombo(HidKeyCode.S, CMD)
        ),
        Action(
            id = "comment_line",
            label = "Toggle Line Comment",
            shortLabel = "⌘/",
            badge = "⌘/",
            category = Category.DEVELOPER,
            execution = Execution.KeyCombo(HidKeyCode.SLASH, CMD)
        ),
        Action(
            id = "escape",
            label = "Escape",
            shortLabel = "Esc",
            badge = "Esc",
            category = Category.DEVELOPER,
            execution = Execution.KeyCombo(HidKeyCode.ESCAPE, 0)
        ),
        Action(
            id = "enter",
            label = "Enter / Confirm",
            shortLabel = "Enter",
            badge = "↵",
            category = Category.DEVELOPER,
            execution = Execution.KeyCombo(HidKeyCode.ENTER, 0)
        ),

        // ── Windows, Browser & Media ──────────────────────────────────────
        Action(
            id = "mission_control",
            label = "Mission Control",
            shortLabel = "Mission Ctrl",
            badge = "⌃↑",
            category = Category.WINDOW_MEDIA,
            execution = Execution.KeyCombo(HidKeyCode.UP_ARROW, CTRL)
        ),
        Action(
            id = "app_expose",
            label = "App Exposé",
            shortLabel = "Exposé",
            badge = "⌃↓",
            category = Category.WINDOW_MEDIA,
            execution = Execution.KeyCombo(HidKeyCode.DOWN_ARROW, CTRL)
        ),
        Action(
            id = "prev_space",
            label = "Previous Space",
            shortLabel = "Prev Space",
            badge = "⌃←",
            category = Category.WINDOW_MEDIA,
            execution = Execution.KeyCombo(HidKeyCode.LEFT_ARROW, CTRL)
        ),
        Action(
            id = "next_space",
            label = "Next Space",
            shortLabel = "Next Space",
            badge = "⌃→",
            category = Category.WINDOW_MEDIA,
            execution = Execution.KeyCombo(HidKeyCode.RIGHT_ARROW, CTRL)
        ),
        Action(
            id = "browser_back",
            label = "Browser Back",
            shortLabel = "Back",
            badge = "⌘[",
            category = Category.WINDOW_MEDIA,
            execution = Execution.KeyCombo(HidKeyCode.LEFT_BRACKET, CMD)
        ),
        Action(
            id = "browser_forward",
            label = "Browser Forward",
            shortLabel = "Forward",
            badge = "⌘]",
            category = Category.WINDOW_MEDIA,
            execution = Execution.KeyCombo(HidKeyCode.RIGHT_BRACKET, CMD)
        ),
        Action(
            id = "new_tab",
            label = "New Tab",
            shortLabel = "⌘T",
            badge = "⌘T",
            category = Category.WINDOW_MEDIA,
            execution = Execution.KeyCombo(HidKeyCode.T, CMD)
        ),
        Action(
            id = "close_tab",
            label = "Close Tab",
            shortLabel = "⌘W",
            badge = "⌘W",
            category = Category.WINDOW_MEDIA,
            execution = Execution.KeyCombo(HidKeyCode.W, CMD)
        ),
        Action(
            id = "reopen_tab",
            label = "Reopen Closed Tab",
            shortLabel = "⌘⇧T",
            badge = "⌘⇧T",
            category = Category.WINDOW_MEDIA,
            execution = Execution.KeyCombo(HidKeyCode.T, CMD or SHIFT)
        ),
        Action(
            id = "refresh",
            label = "Reload Page",
            shortLabel = "⌘R",
            badge = "⌘R",
            category = Category.WINDOW_MEDIA,
            execution = Execution.KeyCombo(HidKeyCode.R, CMD)
        ),
        Action(
            id = "fullscreen",
            label = "Toggle Fullscreen",
            shortLabel = "Fullscreen",
            badge = "⌃⌘F",
            category = Category.WINDOW_MEDIA,
            execution = Execution.KeyCombo(HidKeyCode.F, CTRL or CMD)
        ),
        Action(
            id = "play_pause",
            label = "Play / Pause Media",
            shortLabel = "Play/Pause",
            badge = "⏯",
            category = Category.WINDOW_MEDIA,
            execution = Execution.Consumer(ConsumerUsage.PLAY_PAUSE)
        ),
        Action(
            id = "mute",
            label = "Mute Mac Audio",
            shortLabel = "Mute",
            badge = "🔇",
            category = Category.WINDOW_MEDIA,
            execution = Execution.Consumer(ConsumerUsage.MUTE)
        ),
        Action(
            id = "vol_up",
            label = "Mac Volume Up",
            shortLabel = "Mac Vol+",
            badge = "Vol+",
            category = Category.WINDOW_MEDIA,
            execution = Execution.Consumer(ConsumerUsage.VOLUME_UP)
        ),
        Action(
            id = "vol_down",
            label = "Mac Volume Down",
            shortLabel = "Mac Vol−",
            badge = "Vol−",
            category = Category.WINDOW_MEDIA,
            execution = Execution.Consumer(ConsumerUsage.VOLUME_DOWN)
        ),
        Action(
            id = "lock_screen",
            label = "Lock Mac Screen",
            shortLabel = "Lock Mac",
            badge = "⌃⌘Q",
            category = Category.WINDOW_MEDIA,
            execution = Execution.KeyCombo(HidKeyCode.Q, CTRL or CMD)
        )
    )

    private val byId: Map<String, Action> = allActions.associateBy { it.id }

    fun find(id: String): Action = byId[id] ?: byId.getValue("none")

    fun forDoublePress(): List<Action> = allActions.filter { it.allowOnDoublePress }
}
