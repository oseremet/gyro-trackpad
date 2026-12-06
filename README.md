<h1 align="center">Gyro Trackpad</h1>

<p align="center">
  <em>Turn your Android phone into a 6-DOF gyroscope Air Mouse, eyes-free trackpad, and customizable macOS remote over Bluetooth HID — with an optional zero-dependency macOS companion for native 120 Hz trackpad scrolling, auto-keyboard, and TV cursor finder.</em>
</p>

<p align="center">
  <a href="https://www.android.com/"><img alt="Platform" src="https://img.shields.io/badge/platform-Android-3DDC84?logo=android&logoColor=white" /></a>
  <a href="https://developer.android.com/"><img alt="Min SDK" src="https://img.shields.io/badge/minSdk-28-1976D2" /></a>
  <a href="https://developer.android.com/"><img alt="Target SDK" src="https://img.shields.io/badge/targetSdk-35-1976D2" /></a>
  <a href="https://kotlinlang.org/"><img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-Compose-7F52FF?logo=kotlin&logoColor=white" /></a>
  <a href="LICENSE"><img alt="License" src="https://img.shields.io/badge/license-MIT-lightgrey" /></a>
</p>

---

## Quick Start (First-Time Setup)

### Prerequisites
- **Android build:** JDK 17+ and Android SDK (`ANDROID_HOME` or `local.properties`), plus `adb` for automatic USB install. (`setup.sh` auto-detects Android Studio's JBR, Homebrew JDK, `~/Library/Android/sdk`, and `platform-tools/adb`.)
- **Optional macOS Helper (native 120 Hz trackpad scroll, Auto-Keyboard & TV Cursor Finder):** macOS 13+ with Xcode Command Line Tools (`xcode-select --install`).

### 1. One-Command Build & Install (or Hand to Your AI Coding Agent)

> **Using an AI coding agent (Claude Code, Cursor, Codex, Antigravity)?**
> Share this repo URL and ask: *"Clone `https://github.com/oseremet/gyro-trackpad`, read `AGENTS.md`, and run `./setup.sh` to build and install Gyro Trackpad on my Mac and Android phone."*

```sh
git clone https://github.com/oseremet/gyro-trackpad.git
cd gyro-trackpad
./setup.sh
```

What `./setup.sh` does:
1. **macOS:** Compiles `mac-helper/LinkpadHelper.swift`, code-signs it (auto-using a local dev cert if available, or ad-hoc fallback — no Apple account required), installs `/Applications/LinkpadHelper.app`, and launches it in the menu bar.
2. **Android:** Builds the optimized Release APK (`com.btremote.app`, R8 + 120 FPS), installs it on a connected ADB device (if attached), compiles native ARM64 AOT (`status=speed`), and configures `adb reverse tcp:19847 tcp:19847`.

Useful flags:
- `./setup.sh --package` — also exports friend-ready release files into `./dist/`:
  - `dist/GyroTrackpad-v1.2.0-android.apk` (release APK, signed with your local `keystore.properties` if present)
  - `dist/LinkpadHelper-v1.2.0-macOS-universal.zip` (Universal Binary: Apple Silicon + Intel, no Xcode required)
- `./setup.sh --login-item` — start `LinkpadHelper.app` automatically when you log in to macOS.
- `./setup.sh --mac-only` / `./setup.sh --android-only` — build & install only one platform.
- `./setup.sh --debug` — build debuggable `com.btremote.app.debug` instead of Release.

### Install Without Building (Sharing Prebuilt Files — No Apple Account Required)

1. **Android:** Install `GyroTrackpad-v1.2.0-android.apk` on your phone → allow **Bluetooth (Nearby devices)** → open **Connect** → tap **Scan** → pair with your Mac/PC/TV. *(Works standalone over Bluetooth HID even without the Mac helper.)*
2. **macOS (Optional):**
   - Unzip `LinkpadHelper-v1.2.0-macOS-universal.zip` and move `LinkpadHelper.app` to `/Applications`.
   - Because it is shared without a paid Apple Developer ID, macOS adds a quarantine flag on chat/browser downloads. If macOS says *"can't be opened"*, run once in Terminal:
     ```sh
     xattr -cr /Applications/LinkpadHelper.app && open /Applications/LinkpadHelper.app
     ```
     *(Or approve via **System Settings → Privacy & Security → Open Anyway**.)*
   - Click the menu bar icon (`⚠`) → **Step 1: Grant Accessibility Access…** and enable `Linkpad Helper`.
   - Keep Mac & phone on the same Wi-Fi (no firewall changes needed). On GrapheneOS / privacy ROMs, enable **Network** in App Info.

### 2. One-Time Permissions Checklist

| Platform | Step | Why |
| --- | --- | --- |
| **Android** | Open Gyro Trackpad → allow **Bluetooth (Nearby devices)** | Required for Bluetooth Classic HID mouse/keyboard control |
| **Android** | Go to **Connect** → tap **Scan** → pair with your Mac/PC/TV | Pairs your phone as a Bluetooth HID keyboard + mouse |
| **Android (GrapheneOS / privacy ROMs only)** | **App Info → Permissions → enable Network** | Needed for Wi-Fi discovery of `LinkpadHelper.app` (stock Android grants this automatically) |
| **macOS (optional)** | **System Settings → Privacy & Security → Accessibility → enable `Linkpad Helper`** | Required for native 120 Hz continuous pixel trackpad scroll, Auto-Keyboard, and TV Cursor Finder |

> **Seamless Fallback:** When `LinkpadHelper.app` is not running (or on Windows/Linux/TV), Gyro Trackpad automatically falls back to standard Bluetooth Classic HID scrolling with zero prompts.

---

## Air Pad Controls & Gestures

The app opens directly onto the **Air** tab (portrait-locked). Gyroscope aiming activates automatically while you are on the **Air** tab and shuts off the moment you switch to **Connect**, **Settings**, or background the app.

### Touch Surface
| Gesture | Action |
| --- | --- |
| **Move phone (gyro)** | 6-DOF orientation-invariant pointer (same feel upright, flat, or tilted) with smooth S-curve Pointer Acceleration + 1€ tremor filter |
| **1-finger drag up / down** | Smooth vertical scroll (120 Hz native trackpad with `LinkpadHelper.app`, or BT HID fallback) |
| **1-finger swipe left / right** | Browser Forward (`⌘]`) / Back (`⌘[`) |
| **1-finger tap / 2× tap** | Left Click / Double Click |
| **2× tap & hold** (instant) or **hold still (380 ms)** | Hold Left button — move phone to drag windows or highlight text (won't misfire during slow scrolling) |
| **2-finger tap** | Right Click |
| **2-finger drag** | Smooth horizontal / vertical pan |
| **3-finger swipe ↑ / ↓** | Mission Control (`⌃↑`) / App Exposé (`⌃↓`) |
| **3-finger swipe ← / →** | Previous / Next Space (`⌃←` / `⌃→`) |
| **3-finger tap** | Middle Click (open link in new tab) |
| **Recenter (↻) button** | Recalibrates gyro and warps the macOS cursor to the center of your largest display (TV / main monitor) with a glowing finder ring |

### Customizable Physical Volume Buttons (30+ Developer & Daily Shortcuts)
Configure **Volume Up (1× / Hold)**, **Volume Up (2× Double-Press)**, and **Volume Down** in **Settings → Volume Button Shortcuts** (or pass them through for normal phone volume):
- **Default Volume Up (1× / Hold):** Left Click / Hold Drag (hold ≥ 170 ms to drag immediately).
- **Default Volume Up (2× Double-Press):** **Screenshot Area → Clipboard (`⌘⇧⌃4`)**.
- **Default Volume Down:** Velocity-adaptive **`⌘+Tab` App Switcher** — 1× toggles last app; hold or 2× + gentle wrist turn steps through apps (~5° slow / ~2° fast flick) with haptic detents.
- Includes 30+ assignable macOS shortcuts: Screenshot (`⌘⇧⌃4`, `⌘⇧4`, `⌘⇧5`), Spotlight (`⌘Space`), Command Palette (`⌘⇧P`), Quick Open (`⌘P`), Toggle Terminal (``⌃` ``), Copy/Paste/Undo/Redo/Find/Save/Comment, Spaces, Browser Tabs, Fullscreen, Media, Find Cursor, Lock Mac.

### Quick Keyboard, Auto-Keyboard & Dual-Display TV Mode
- Tap the **Keyboard icon** in the Air Pad top bar to type live to your Mac (gyro pointer automatically pauses while typing).
- With `LinkpadHelper.app` running, focusing a text box on macOS automatically pops the inline keyboard on your phone.
- **Dismissing the phone keyboard** (Android Back / hide-keyboard button) immediately closes the typing bar and **restores Air Mouse gyro control**.
- **Dual-Display / TV Tip:** Enable **Keep Cursor on TV / Largest Display** in `LinkpadHelper`'s menu bar so the pointer never wanders onto your laptop screen.

---

## Build & Test Commands

| Command | Purpose |
| --- | --- |
| `./setup.sh` | Full one-step setup (Mac Helper + Android Release APK + ADB install) |
| `./setup.sh --package` | Build + export shareable APK & macOS Universal zip into `./dist/` |
| `./gradlew :app:testDebugUnitTest` | Run Android JVM unit tests |
| `./gradlew :app:assembleRelease` | Build R8-shrunk Release APK (`com.btremote.app`, 120 FPS) |
| `./mac-helper/build.sh --install --universal` | Build & install Universal `/Applications/LinkpadHelper.app` |

---

## Architecture

```
gyro-trackpad/
├── setup.sh                  One-step setup & release packager (macOS Helper + Android APK)
├── AGENTS.md                 Guide & invariants for AI coding agents
├── mac-helper/
│   ├── LinkpadHelper.swift   Zero-dependency Swift menu-bar app (120Hz CGEvent scroll + AX focus + Cursor Finder + Bonjour)
│   └── build.sh              Compiler (arm64 / Universal), auto-signer, and /Applications installer
└── app/src/main/java/com/btremote/app/
    ├── bluetooth/            HID descriptor, 133Hz LockSupport report sender, HidService, AppSwitcher, VolumeShortcutCatalog
    ├── network/              MacCompanionClient (dual-path Bonjour _linkpadphone._tcp & USB/LAN fallback)
    ├── sensor/               OneEuroFilter, AirMouseProcessor (6-DOF projection + S-curve accel), AirMouseController
    ├── data/                 DataStore preferences, paired devices, host profiles
    └── ui/
        ├── input/            AirSurfaceGestureEngine, TouchpadKinematics, SmoothScrollController
        └── screens/          AirMouse, Connect, Settings, Onboarding
```

---

## Privacy

Gyro Trackpad never connects to the internet. Bluetooth HID traffic stays directly between your phone and host, and optional `LinkpadHelper.app` communication stays strictly on your local Wi-Fi / USB loopback. Nothing leaves your local devices.

---

## License

MIT — see [LICENSE](LICENSE).
