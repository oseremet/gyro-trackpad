# AGENTS.md — Guide for AI Coding Agents

Concise engineering reference for working on **Gyro Trackpad** (`gyro-trackpad` — Android Bluetooth Classic HID air-mouse/trackpad + optional native macOS `LinkpadHelper.app`).

---

## 1. Repository Layout

- `setup.sh` — One-step build & install script for both macOS `LinkpadHelper.app` and Android debug APK (with optional `--mac-only`, `--android-only`, `--login-item`, `--adhoc`).
- `mac-helper/LinkpadHelper.swift` — Zero-dependency Swift 6 menu-bar app (`LSUIElement = true`, bundle ID `com.btremote.linkpad.helper`). Injects native 120 Hz continuous pixel `CGEvent` trackpad scroll + elastic bounce and monitors `AXUIElement` focused text inputs.
- `mac-helper/build.sh` — Compiles `LinkpadHelper.swift`, auto-signs (prefers local `Developer ID Application` / `Apple Development` cert, falls back to ad-hoc `-`), and optionally installs to `/Applications/LinkpadHelper.app` (`--install`).
- `app/src/main/java/com/btremote/app/`
  - `bluetooth/` — `HidDescriptors.kt`, `HidReportSender.kt` (dedicated 133.3 Hz `LockSupport.parkNanos` loop), `HidService.kt`, `AppSwitcherLogic.kt`, `AppSwitcherController.kt`.
  - `sensor/` — `OneEuroFilter.kt`, `AirMouseProcessor.kt` (3D gravity-compensated gyro projection, auto bias tracking, soft dead zone, click stabilization), `AirMouseSensor.kt`, `AirMouseController.kt`.
  - `network/` — `MacCompanionClient.kt` (dual-path Bonjour/TCP bridge to `LinkpadHelper.app`).
  - `ui/input/` — `AirSurfaceGestureEngine.kt`, `TouchpadKinematics.kt`, `SmoothScrollController.kt`.
  - `ui/screens/airmouse/` — `AirMouseScreen.kt` (eyes-free full-surface Air Pad + inline Quick Keyboard), `AirMouseViewModel.kt`.
- `app/src/test/java/com/btremote/app/` — Pure JVM unit tests (`HidDescriptorTests`, `AirMouseProcessorTests`, `TouchpadKinematicsTests`, `AirSurfaceGestureEngineTests`, `AppSwitcherLogicTests`).

---

## 2. Hard Invariants & Project Constraints

1. **Markdown file cap: MAX 5 `.md` files in the repo.**
   Currently at the exact cap of 5: `README.md`, `AGENTS.md`, `changelog.md`, `ROADMAP.md`, `IMPROVEMENTS.md`. **Do NOT create additional `.md` files.**
2. **Portrait-only lock:** `MainActivity` must remain `android:screenOrientation="portrait"` (auto-landscape keyboard was explicitly rejected).
3. **Never invert default scroll direction:** Keep current scroll sign untouched in both `AirMouseScreen`/`SmoothScrollController` and `LinkpadHelper.swift` (users who want inversion have the toggle in `LinkpadHelper`).
4. **Seamless Bluetooth HID fallback:** Whenever `LinkpadHelper.app` is absent or disconnected, scrolling and all HID features must fall back cleanly to standard Bluetooth Classic HID with zero blocking prompts.
5. **Default physical volume buttons:** `mac_app_switcher` (`Vol↑=L / ↓=⌘Tab`) is the default in `PreferencesRepository.kt` and `MainActivity.kt`.
6. **Inline keyboard dismiss must restore Air Mouse:** Dismissing the Android IME (Back / hide-keyboard arrow) on `AirMouseScreen` must close `InlineAirKeyboardBar` and call `setTemporarilyPaused(false)` so gyro pointer resumes immediately, without re-opening until macOS text focus changes (`false -> true`).
7. **Never bypass OS permissions or TCC:** Do not tamper with macOS TCC databases or run `pm grant` hacks; guide the user cleanly through system settings instead.

---

## 3. First-Time Setup Playbook (For AI Agents Helping a New User)

When a user clones this repo and asks you to build & install Linkpad:
1. Check prerequisites:
   - **macOS Companion (optional, macOS 13+):** `swiftc --version` (if missing, tell the user to run `xcode-select --install`).
   - **Android APK:** JDK 17+ (`java -version`) and Android SDK (`ANDROID_HOME` or `~/Library/Android/sdk` or `local.properties`). `setup.sh` auto-detects Android Studio's JBR, Homebrew JDK, `~/Library/Android/sdk`, and `platform-tools/adb`.
2. Run unit tests & one-step setup:
   ```sh
   ./gradlew :app:testDebugUnitTest
   ./setup.sh
   ```
   - Use `./setup.sh --mac-only` or `./setup.sh --android-only` if installing only one side.
   - Use `./setup.sh --package` to also export shareable `dist/Linkpad-v1.2.0-android.apk` and `dist/LinkpadHelper-v1.2.0-macOS-universal.zip` (arm64 + x86_64, no Apple Developer account required).
3. Guide the user through the **one-time permissions** (never attempt to bypass OS permissions/TCC):
   - **Android:** Open Linkpad → allow Bluetooth (Nearby devices) → **Connect** tab → **Scan** → pair with Mac/PC/TV.
   - **Android (GrapheneOS / privacy ROMs only):** Enable **Network** in Linkpad's App Info (the app surfaces a one-tap banner/button when revoked).
   - **macOS:** Open **System Settings → Privacy & Security → Accessibility** → enable `/Applications/LinkpadHelper.app` (or click the menu bar `⚠` icon → *Step 1: Grant Accessibility Access…*).

## 4. Build, Test & Deploy Commands

```sh
# Android unit tests + Release APK (com.btremote.app, R8 + 120 FPS)
./gradlew :app:testDebugUnitTest :app:assembleRelease

# Build & install Universal macOS companion to /Applications/LinkpadHelper.app
./mac-helper/build.sh --install --universal
open /Applications/LinkpadHelper.app

# Full one-step setup (Release APK + Mac Helper) & shareable dist/ export
./setup.sh --package
```

> **Performance note:** Always test Compose UI smoothness on `release` (`./setup.sh`) or `devRelease` (`isDebuggable = false`, R8 + ART `speed` AOT). Debuggable builds (`--debug`) force ART interpreter (`status=verify`) and drop Settings scrolling to ~15–20 FPS. Local release signing uses gitignored `keystore.properties` + `keystore/linkpad-release.jks` (falls back to debug keystore if absent).

---

## 5. Platform Gotchas (Read Before Debugging)

1. **macOS Classic BT HID ignores Resolution Multiplier (`0x48`):**
   Even with a valid USB-IF HUTRR 32 Feature Report descriptor, macOS does not send `SET_REPORT(Feature)` for `0x48` over generic Bluetooth Classic HID. True pixel-level trackpad scroll + elastic bounce therefore relies on `LinkpadHelper.app`'s `CGEvent` continuous pixel stream (`isContinuous=1`, `scrollPhase`, `momentumPhase`). Never set `CGEventField(rawValue: 137)` (`kCGScrollWheelEventInstantMouser`), which breaks continuous trackpad behavior.
2. **macOS Application Firewall blocks incoming LAN TCP:**
   Do not rely solely on Android connecting to Mac port `19847`. `MacCompanionClient` advertises `_linkpadphone._tcp` via Android NSD and opens an ephemeral `ServerSocket(0)`; `LinkpadHelper.app` browses `_linkpadphone._tcp` via `NWBrowser` and connects **outbound** (which macOS Firewall never blocks). Port `19847` (`_linkpad._tcp`) remains active for USB `adb reverse` and firewall-open LANs.
3. **macOS Accessibility (TCC) invalidation on rebuild:**
   Ad-hoc (`codesign --sign -`) binaries match TCC by CDHash, so every rebuild invalidates the old Accessibility switch (toggling it off/on will NOT work; the user must remove with `-` and re-add `/Applications/LinkpadHelper.app` with `+`). `mac-helper/build.sh` automatically selects a local `Developer ID Application` or `Apple Development` certificate when available so Accessibility persists across rebuilds.
4. **GrapheneOS / Android 16 `INTERNET` permission:**
   On privacy ROMs where `INTERNET` is toggleable, newly added `INTERNET` permission defaults to revoked (`false`) on upgrade installs. `MacCompanionClient.hasNetworkPermission` tracks this and surfaces an in-app shortcut to `ACTION_APPLICATION_DETAILS_SETTINGS`.
5. **Bluetooth HID descriptor caching:**
   macOS/Windows/Linux cache the HID report descriptor at bond time. Any change to `HidDescriptors.kt` requires **Forget & Re-pair** on the host before testing.
6. **Android `WindowInsets.ime` requires `adjustResize`:**
   `MainActivity` declares `android:windowSoftInputMode="adjustResize"` so Compose `WindowInsets.ime` reliably detects soft-keyboard dismissal in `AirMouseScreen`.
