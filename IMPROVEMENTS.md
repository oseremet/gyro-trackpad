# Improvements

Engineering log for **Gyro Trackpad** (`gyro-trackpad`, MIT License).

> Note: Keep this file concise and factual — only record shipped, verified changes.

## Architecture Baseline
- Android Kotlin + Jetpack Compose + Hilt + DataStore Bluetooth Classic HID engine (`com.btremote.app`).
- Optional zero-dependency Swift macOS companion (`mac-helper/LinkpadHelper.swift`).

## Shipped Changes

### Phase 1 — Core Feel & Low-Latency Input
- **LG Magic Remote–style Air Mouse engine (`AirMouseProcessor`, `OneEuroFilter`, `AirMouseSensor`, `AirMouseController`):**
  - Projects 3D gyro angular velocity onto the world gravity vector (`TYPE_GRAVITY`, fallback `TYPE_GAME_ROTATION_VECTOR` row 3) for roll- and pitch-invariant horizontal/vertical aiming with zero gimbal lock.
  - Upgraded sampling from `SENSOR_DELAY_GAME` (~50 Hz on UI thread) to `SENSOR_DELAY_FASTEST` (200–400 Hz on a dedicated `THREAD_PRIORITY_URGENT_DISPLAY` `HandlerThread`, with `HIGH_SAMPLING_RATE_SENSORS` permission) and exact `event.timestamp` (`dt`) integration.
  - Added adaptive 1€ (One-Euro) filtering (10 Hz hand tremor suppression with low-lag fast flicks), automatic static gyro bias tracking, C¹-continuous radial soft dead zone, sub-pixel fractional residual accumulator, and 80 ms press-down click stabilization with instant drag breakout.
  - Applied `distinctUntilChanged()` on air-mouse preferences and live sensitivity/invert updates so unrelated settings changes never restart the hardware sensor or wipe learned bias.
- **Press-and-hold selection, highlight & drag (`AirMouseScreen`, `AirMouseViewModel`, `MouseButton`, `MainActivity`):**
  - Replaced tap-only `Button(onClick)` controls on `AirMouseScreen` with real press/release touch buttons (`LEFT`/`MIDDLE`/`RIGHT`) with stuck-button `try/finally` + `DisposableEffect` protection.
  - Added a thumb-friendly `SmoothScrollStrip` directly alongside the Air Mouse crosshair canvas (respects left/right scroll strip setting).
  - Upgraded physical volume-key mouse mappings in `MainActivity` from 50 ms tap to real `onKeyDown` press / `onKeyUp` release (ignoring key repeats and safely releasing held buttons on pause/focus loss).
- **macOS-tuned Trackpad & Smooth Scroll (`TouchpadKinematics`, `SmoothScrollController`, `SmoothScrollStrip`, `TouchpadScreen`):**
  - Normalized touchpad pointer movement, tap/slop thresholds, and scroll deltas by screen density (`dp`).
  - Added velocity-based touchpad pointer acceleration (`0.80x` slow precision → `2.60x` fast TV sweep) with sub-pixel accumulation.
  - Added two-finger vertical/horizontal axis lock, calmer macOS-calibrated scroll scale, zero dead-start first-tick pre-charge (with immediate initial travel forwarding in `AirSurfaceGestureEngine` and synchronous first-tick dispatch), anti-burst time-paced tick emission, and exponential momentum/inertia decay with instant touch-down catch.
  - **HID `Resolution Multiplier` (`0x48`) Hi-Res Scroll (`HidDescriptors`, `HidService`, `HidReportSender`, `SmoothScrollAxisEngine`):** Added a spec-compliant USB-IF HUTRR 32 Logical Collection around `Wheel` & `AC Pan` with a 1-byte Feature Report (`Usage 0x48`, Logical `0..1`, Physical `1..12` = 12× sub-detent resolution) while keeping the 5-byte Mouse Input Report layout intact and handling `onGetReport`/`onSetReport` negotiation dynamically (falls back cleanly to 1× if host does not enable it; requires forgetting & re-pairing Linkpad on macOS once so macOS reads the updated SDP HID descriptor).
- **Higher polling rate & lower jitter (`HidReportSender`, `HidService`):**
  - Replaced `Dispatchers.IO` + `delay(8L)` with a dedicated `THREAD_PRIORITY_URGENT_DISPLAY` `HidReportLoop` thread using fixed-rate `7.5 ms` (`133.3 Hz`, aligned to Bluetooth Classic 1.25 ms slot pairs) `LockSupport.parkNanos` scheduling, reusable 5-byte payload buffer, and lock-free `ConcurrentLinkedQueue` immediate button wakeup.
  - Lowered `BluetoothHidDeviceAppQosSettings` latency & delay variation from `11250 µs` to `5000 µs` (`SERVICE_BEST_EFFORT`) so macOS negotiates its maximum Classic HID rate (~125–133 Hz).
- **Verification:** Added JVM unit tests (`AirMouseProcessorTests`, `TouchpadKinematicsTests`) covering 1€ tremor attenuation, gravity-compensated roll/pitch invariance, rate-independent `dt` integration, auto-bias tracking, sub-pixel accumulation, click stabilization + drag breakout, touchpad acceleration, two-finger axis lock, anti-burst scroll pacing, and inertia catch/pause; verified `./gradlew :app:testDebugUnitTest :app:assembleDebug` green.

### Phase 2 — Eyes-Free Air Pad, Smart Remote Gestures & Workflow
- **Eyes-free Trackpad-style Air Mouse Surface (`AirMouseScreen`, `AirMouseViewModel`, `AirSurfaceGestureEngine`):**
  - Removed bottom click buttons and side scroll strip from `AirMouseScreen`, dedicating the full screen to an eyes-free dark gesture pad with a slim status/calibrate/toggle top bar and ambient crosshair + transient gesture pill.
  - Gesture mapping: 1-finger vertical drag = smooth vertical scroll; 1-finger horizontal swipe = Browser Back (`⌘+[`) / Forward (`⌘+]`); 1-finger tap = Left click; 1-finger hold (200 ms) or double-tap-and-hold = Hold Left for gyro drag/text highlight; quick double-tap = Double-click; 2-finger tap = Right click; 2-finger drag = horizontal/vertical smooth pan; 3-finger swipes = Mission Control (`⌃+↑`), App Exposé (`⌃+↓`), Next/Prev Space (`⌃+→`/`⌃+←`); 3-finger tap = Middle click.
- **Optional macOS Native Companion (`mac-helper/LinkpadHelper.swift`, `MacCompanionClient`, `SmoothScrollController`):**
  - Lightweight zero-dependency Swift menu-bar helper (`LinkpadHelper.app`) advertising `_linkpad._tcp` over Bonjour (port `19847`, `TCP_NODELAY`) with automatic Android `NsdManager` discovery (+ USB `adb reverse` fallback).
  - When connected, upgrades scrolling to **100% native 120 Hz MacBook trackpad continuous pixel scrolling** (`CGEvent` pixel units + `began`/`changed`/`ended`/120 Hz momentum phases + macOS rubber-band overscroll) and monitors macOS Accessibility focus to **auto-open/close the phone's inline Quick Keyboard** whenever a Mac text field gains focus.
  - When `LinkpadHelper.app` is NOT running, Linkpad seamlessly stays on standard Bluetooth Classic HID scrolling with zero configuration or UI friction.
- **Portrait-only lock + Inline Quick Keyboard on Air Pad (`AndroidManifest`, `AirMouseScreen`, `AirMouseViewModel`):**
  - Locked `MainActivity` strictly to `portrait` orientation to prevent unwanted rotation on the couch.
  - Added a normal-sized Keyboard icon button in the Air Pad top bar that toggles an inline live-typing bar + Android soft keyboard directly over the Air Pad (pausing gyro pointer while typing and offering one-tap Paste, `⌘ Space`, `Esc`, and `Enter`).
- **Volume-Down macOS App Switcher as default (`AppSwitcherController`, `AppSwitcherLogic`, `AirMouseController`, `MainActivity`, `PreferencesRepository`, `SettingsScreen`):**
  - Set `Vol↑=L / ↓=⌘Tab` (`mac_app_switcher`) as the default physical volume button action and surfaced a quiet 2-line legend at the bottom of the Air Pad showing both pad gestures and active volume button behavior.
  - Volume-Up = press-and-hold Left Click; Volume-Down single press toggles last app (`Cmd+Tab`); holding (≥240 ms) or double-pressing keeps `Cmd` held and switches horizontal gyro yaw (with haptic detents) or Air Pad swipes into `Tab` / `Shift+Tab` app stepping while suppressing pointer drift; releasing hold, tapping the Air Pad, or pressing Volume confirms and releases `Cmd` (with 12 s / pause / focus-loss safety release).
- **macOS TV/Couch Shortcut Presets (`KeyboardScreen`):**
  - Added `MACOS TV SHORTCUTS` row (enabled by default): Spotlight, Mission Control, App Exposé, Play/Pause, Back/Forward, Fullscreen, Zoom +/−/100%, New/Close Tab, Refresh, and `⌘+Tab`.
- **Verification:** Added `AirSurfaceGestureEngineTests` and `AppSwitcherLogicTests`; verified `./gradlew :app:testDebugUnitTest :app:assembleDebug` green.
