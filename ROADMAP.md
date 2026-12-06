# Roadmap

Planned improvements focused first on **core pointer/gyro/scroll UX**, then **power-user remote gestures**, then **UI polish**.
Repository Markdown file cap: **max 5 `.md` files total** (`README.md`, `AGENTS.md`, `changelog.md`, `IMPROVEMENTS.md`, `ROADMAP.md`).

---

## Phase 1 — Core Feel & Low-Latency Input (Priority)

### 1.1 LG Magic Remote–Style Air Mouse Engine
- [x] **Gravity-compensated 3D gyro projection:** Project angular velocity onto the world gravity vector (`TYPE_GRAVITY` / `TYPE_GAME_ROTATION_VECTOR`) so horizontal/vertical cursor movement stays true regardless of phone tilt or roll angle (zero gimbal lock, zero roll coupling).
- [x] **High-rate sensor sampling:** Upgrade from `SENSOR_DELAY_GAME` (~50 Hz) to `SENSOR_DELAY_FASTEST` (200–400 Hz on Pixel 10 Pro XL; add `HIGH_SAMPLING_RATE_SENSORS` permission) and integrate using exact `event.timestamp` (`dt`).
- [x] **Adaptive 1€ (One-Euro) filter + gyro bias tracking:** Kill 8–12 Hz hand tremor during slow aiming/clicking with near-zero lag on fast flicks; auto-learn static gyro bias to eliminate drift.
- [x] **Soft continuous dead zone & sub-pixel accumulator:** Replace hard dead-zone step and `.toInt()` truncation in `AirMouseController` with smooth knee + fractional residual accumulator.
- [x] **Click stabilization:** Dampen micro-movement for ~60–90 ms on press-down so tapping/clicking does not knock the cursor off small targets, while transitioning smoothly into drag once movement exceeds a small threshold.

### 1.2 Air Mouse Selection, Highlight & Drag
- [x] **Press-and-hold mouse buttons on Air Mouse screen:** Replace `Button(onClick = ...)` in `AirMouseScreen` with press/release touch handling (`LEFT`/`RIGHT` down & up) for text highlighting and drag-and-drop.
- [x] **Press-and-hold physical volume click:** Change volume-button click mapping in `MainActivity` from fixed 50 ms `tapMouseClick` to real `onKeyDown` press / `onKeyUp` release.
- [x] **Quick scroll access from Air Mouse screen:** Add thumb-friendly scroll strip or gesture zone directly on the Air Mouse screen.

### 1.3 Natural Trackpad & Smooth Scroll (macOS-Tuned)
- [x] **Density-independent (`dp`) touch scaling:** Normalize touchpad movement and scroll deltas by screen density instead of raw pixels.
- [x] **Natural pointer acceleration curve:** Velocity-based curve on touchpad (fine precision at slow speed, comfortable sweep across TV screen at fast speed).
- [x] **Trackpad-like scroll pacing & inertia:**
  - Two-finger scroll axis lock (prevent accidental horizontal scroll while scrolling vertically).
  - Reduced, density-scaled base sensitivity so macOS doesn't explode scroll acceleration.
  - Time-paced emission (avoid bursting large `±5..10` ticks in one packet) + momentum/inertia decay on finger lift.
  - Evaluate HID `Resolution Multiplier` (`0x48`) descriptor support + document optional macOS companion (`Mos` / `LinearMouse`) tuning for true pixel-level trackpad smoothness.

### 1.4 Higher Effective Polling Rate & Zero Jitter
- [x] **Dedicated high-priority HID report loop:** Replace `Dispatchers.IO` + `delay(8L)` in `HidReportSender` with a fixed-rate / event-driven high-priority sender thread to remove scheduling jitter.
- [x] **Lower-latency Bluetooth HID QoS:** Tune `BluetoothHidDeviceAppQosSettings` latency down from `11250 µs` (~89 Hz) to `3750–7500 µs` (133–266 Hz request; negotiates to max host-supported Classic HID rate on macOS, ~125–133 Hz).
- [x] **Avoid unnecessary sensor restarts:** Apply `distinctUntilChanged` on air-mouse preferences in `AirMouseController`.

---

## Phase 2 — Smart Remote Gestures & Workflow

- [x] **Eyes-free Trackpad-style Air Mouse Surface:** Portrait-locked full-screen minimal gesture pad on the Air tab (no bottom click buttons, no side scroll strip): 1-finger vertical drag = smooth vertical scroll, 1-finger horizontal swipe = Back/Forward, 1-finger tap = Left click, 1-finger hold (200 ms) or double-tap-and-hold = Hold Left for gyro drag/highlight, 2-finger tap = Right click, 2-finger drag = horizontal/vertical pan, 3-finger swipes = Mission Control / App Exposé / Spaces, 3-finger tap = Middle click, plus quiet bottom guide for both pad gestures and physical volume buttons.
- [x] **Optional macOS Native Helper (`LinkpadHelper.app`):** Lightweight Swift menu-bar companion auto-discovered via Bonjour (`_linkpad._tcp`) for native 120 Hz continuous pixel trackpad scroll + elastic bounce and auto-keyboard on Mac text-field focus, with seamless fallback to standard Bluetooth HID scroll when not running.
- [x] **Portrait-only lock + One-tap Inline Quick Keyboard on Air Pad:** Lock app strictly to portrait mode (no accidental couch rotation) and add a normal-sized Keyboard icon button directly on the Air Pad top bar that pops an inline live-typing bar + Gboard (pausing gyro pointer while typing, with Paste, `⌘ Space`, `Esc`, and `Enter`).
- [x] **Volume-Down macOS App Switcher (`Cmd+Tab`) as default:**
  - Default physical volume behavior (`Vol↑=L / ↓=⌘Tab`): Vol-Up = press-and-hold Left Click; Vol-Down single press = quick `Cmd+Tab` (toggle last app); Vol-Down double press or hold = keep `Cmd` held + **Gyro horizontal yaw** (or thumb swipe on Air Pad) to move between open apps (`Tab` / `Shift+Tab`) with haptic detents, and release / tap to confirm and release `Cmd`.
- [x] **macOS-first shortcut presets:** Expose quick shortcuts for TV/couch use (Spotlight, Mission Control, App Exposé, Back/Forward, Play/Pause, Fullscreen, Zoom, Tabs, Refresh, Cmd+Tab).

---

## Phase 3 — UI & Polish (After Core UX Feels Right)

- [ ] Refined remote-first dark UI tailored for couch/TV distance and one-handed Pixel 10 Pro XL ergonomics.
- [ ] Live tuning overlay / diagnostic HUD (optional debug toggle: live sensor Hz, HID report Hz, cursor velocity) to dial in feel effortlessly.
- [ ] Clean attribution, README updates, and release signing setup for publishing.
