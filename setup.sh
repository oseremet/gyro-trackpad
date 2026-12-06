#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")" && pwd)"
APP_DEST="/Applications/LinkpadHelper.app"
LAUNCH_AGENT_PLIST="$HOME/Library/LaunchAgents/com.btremote.linkpad.helper.plist"
DIST_DIR="$REPO_ROOT/dist"
VERSION_NAME="1.2.0"

DO_MAC=true
DO_ANDROID=true
INSTALL_LOGIN_ITEM=false
LAUNCH_MAC_APP=true
FORCE_ADHOC=false
BUILD_MODE="release"   # release (com.btremote.app, R8+AOT) | debug (com.btremote.app.debug)
CREATE_PACKAGE=false

usage() {
    cat << 'EOF'
Gyro Trackpad — One-Step Setup & Shareable Release Packager

Usage: ./setup.sh [options]
  (default)        Build & install Release APK (com.btremote.app, 120 FPS R8+AOT)
                   and /Applications/LinkpadHelper.app
  --package        Also export shareable friend-ready files into ./dist/:
                     • dist/GyroTrackpad-v1.2.0-android.apk
                     • dist/LinkpadHelper-v1.2.0-macOS-universal.zip (arm64 + x86_64)
  --mac-only       Build & install /Applications/LinkpadHelper.app only (macOS)
  --android-only   Build & install Android APK to connected ADB device only
  --debug          Build debuggable APK (com.btremote.app.debug) instead of release
  --login-item     Also enable Launch at Login for LinkpadHelper.app (LaunchAgent)
  --no-launch      Do not automatically launch LinkpadHelper.app after installing
  --adhoc          Force ad-hoc signing for LinkpadHelper.app (skip local dev cert)
  -h, --help       Show this help message
EOF
}

for arg in "$@"; do
    case "$arg" in
        --mac-only)     DO_ANDROID=false ;;
        --android-only) DO_MAC=false ;;
        --package)      CREATE_PACKAGE=true ;;
        --debug)        BUILD_MODE="debug" ;;
        --login-item)   INSTALL_LOGIN_ITEM=true ;;
        --no-launch)    LAUNCH_MAC_APP=false ;;
        --adhoc)        FORCE_ADHOC=true ;;
        -h|--help)      usage; exit 0 ;;
        *)
            echo "Unknown option: $arg" >&2
            usage >&2
            exit 1
            ;;
    esac
done

IS_MAC=false
if [ "$(uname -s)" = "Darwin" ]; then
    IS_MAC=true
fi

if [ "$CREATE_PACKAGE" = true ]; then
    mkdir -p "$DIST_DIR"
fi

echo "============================================================"
echo " Gyro Trackpad Setup (mode: $BUILD_MODE)"
echo "============================================================"

# ── 1. macOS Companion App (LinkpadHelper.app) ───────────────────────────────
if [ "$DO_MAC" = true ]; then
    if [ "$IS_MAC" = true ]; then
        echo ""
        echo "[1/2] Building & installing LinkpadHelper.app..."
        if ! command -v swiftc >/dev/null 2>&1; then
            echo "Error: swiftc not found. Install Xcode Command Line Tools:" >&2
            echo "       xcode-select --install" >&2
            exit 1
        fi
        BUILD_ARGS=(--install)
        if [ "$CREATE_PACKAGE" = true ]; then
            BUILD_ARGS+=(--universal)
        fi
        if [ "$FORCE_ADHOC" = true ]; then
            BUILD_ARGS+=(--adhoc)
        fi
        "$REPO_ROOT/mac-helper/build.sh" "${BUILD_ARGS[@]}"

        if [ "$CREATE_PACKAGE" = true ]; then
            MAC_ZIP="$DIST_DIR/LinkpadHelper-v${VERSION_NAME}-macOS-universal.zip"
            MAC_DMG="$DIST_DIR/LinkpadHelper-v${VERSION_NAME}-macOS-universal.dmg"
            rm -f "$MAC_ZIP" "$MAC_DMG"
            # Strip host-specific xattrs and omit __MACOSX AppleDouble files so shared zips open cleanly
            xattr -cr "$REPO_ROOT/mac-helper/LinkpadHelper.app" 2>/dev/null || true
            ditto -c -k --norsrc --keepParent "$REPO_ROOT/mac-helper/LinkpadHelper.app" "$MAC_ZIP"
            echo "Packaged macOS zip: $MAC_ZIP"

            # Also build a friend-friendly .dmg (preserves permissions across WhatsApp/Drive/etc.
            # and includes a one-click Install script that clears macOS download quarantine)
            DMG_STAGE="$(mktemp -d)"
            cp -R "$REPO_ROOT/mac-helper/LinkpadHelper.app" "$DMG_STAGE/"
            ln -s /Applications "$DMG_STAGE/Applications"
            cat > "$DMG_STAGE/Install LinkpadHelper.command" << 'INST'
#!/usr/bin/env bash
set -euo pipefail
SRC_DIR="$(cd "$(dirname "$0")" && pwd)"
DEST="/Applications/LinkpadHelper.app"
echo "Installing LinkpadHelper to $DEST..."
pkill -x LinkpadHelper 2>/dev/null || true
sleep 0.3
rm -rf "$DEST"
cp -R "$SRC_DIR/LinkpadHelper.app" "$DEST"
chmod +x "$DEST/Contents/MacOS/LinkpadHelper"
xattr -cr "$DEST" 2>/dev/null || true
codesign --force --deep --sign - --identifier "com.btremote.linkpad.helper" "$DEST" 2>/dev/null || true
echo "Launching LinkpadHelper..."
open "$DEST"
echo "Done! Check the menu bar icon (⚠) to grant Accessibility access."
INST
            chmod +x "$DMG_STAGE/Install LinkpadHelper.command"
            xattr -cr "$DMG_STAGE" 2>/dev/null || true
            hdiutil create -volname "LinkpadHelper" -srcfolder "$DMG_STAGE" -ov -format UDZO "$MAC_DMG" >/dev/null
            rm -rf "$DMG_STAGE"
            echo "Packaged macOS dmg: $MAC_DMG"
        fi

        if [ "$INSTALL_LOGIN_ITEM" = true ]; then
            mkdir -p "$(dirname "$LAUNCH_AGENT_PLIST")"
            cat > "$LAUNCH_AGENT_PLIST" << PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>Label</key>
    <string>com.btremote.linkpad.helper</string>
    <key>ProgramArguments</key>
    <array>
        <string>$APP_DEST/Contents/MacOS/LinkpadHelper</string>
    </array>
    <key>RunAtLoad</key>
    <true/>
    <key>KeepAlive</key>
    <false/>
</dict>
</plist>
PLIST
            echo "Enabled Launch at Login: $LAUNCH_AGENT_PLIST"
        fi

        if [ "$LAUNCH_MAC_APP" = true ]; then
            echo "Launching $APP_DEST..."
            open "$APP_DEST"
        fi
    else
        echo ""
        echo "[1/2] Skipping LinkpadHelper.app (non-macOS host; Bluetooth HID works standalone)."
    fi
fi

# ── 2. Android App (Build + ADB Install) ─────────────────────────────────────
ANDROID_INSTALLED=false
ANDROID_SKIPPED=false
ANDROID_SKIP_REASON=""
ANDROID_PKG="com.btremote.app"
APK_PATH=""
if [ "$DO_ANDROID" = true ]; then
    echo ""
    # Auto-detect JDK 17+ (helps fresh machines where Android Studio's JBR or Homebrew JDK isn't in PATH)
    if [ -z "${JAVA_HOME:-}" ]; then
        if [ "$IS_MAC" = true ] && [ -d "/Applications/Android Studio.app/Contents/jbr/Contents/Home" ]; then
            export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
        elif [ "$IS_MAC" = true ] && /usr/libexec/java_home -v 17+ >/dev/null 2>&1; then
            export JAVA_HOME="$(/usr/libexec/java_home -v 17+)"
        fi
    fi
    if ! command -v java >/dev/null 2>&1 && [ -n "${JAVA_HOME:-}" ]; then
        export PATH="$JAVA_HOME/bin:$PATH"
    fi

    # Auto-detect Android SDK when ANDROID_HOME / local.properties aren't configured yet
    if [ -z "${ANDROID_HOME:-}" ] && [ -z "${ANDROID_SDK_ROOT:-}" ]; then
        if [ -d "$HOME/Library/Android/sdk" ]; then
            export ANDROID_HOME="$HOME/Library/Android/sdk"
        elif [ -d "$HOME/Android/Sdk" ]; then
            export ANDROID_HOME="$HOME/Android/Sdk"
        fi
    fi
    SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"

    if ! command -v java >/dev/null 2>&1; then
        ANDROID_SKIPPED=true
        ANDROID_SKIP_REASON="JDK 17+ not found (install via 'brew install openjdk@17' or Android Studio)"
    elif [ -z "$SDK_DIR" ] && [ ! -f "$REPO_ROOT/local.properties" ]; then
        ANDROID_SKIPPED=true
        ANDROID_SKIP_REASON="Android SDK not found (set ANDROID_HOME or install Android Studio / 'brew install --cask android-commandlinetools')"
    fi

    if [ "$ANDROID_SKIPPED" = true ]; then
        if [ "$DO_MAC" = false ]; then
            echo "Error: $ANDROID_SKIP_REASON" >&2
            exit 1
        fi
        echo "[2/2] Skipping Android APK build: $ANDROID_SKIP_REASON"
        echo "      macOS LinkpadHelper.app is ready. Install the prebuilt APK on your phone, or install Android SDK and re-run './setup.sh --android-only'."
    else
        ADB_BIN="$(command -v adb 2>/dev/null || true)"
        if [ -z "$ADB_BIN" ] && [ -n "$SDK_DIR" ] && [ -x "$SDK_DIR/platform-tools/adb" ]; then
            ADB_BIN="$SDK_DIR/platform-tools/adb"
        fi

        if [ "$BUILD_MODE" = "debug" ]; then
            ANDROID_PKG="com.btremote.app.debug"
            echo "[2/2] Building Android debug APK ($ANDROID_PKG)..."
            (cd "$REPO_ROOT" && ./gradlew :app:assembleDebug)
            APK_PATH="$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk"
        else
            echo "[2/2] Building Android Release APK ($ANDROID_PKG · R8 + 120 FPS)..."
            (cd "$REPO_ROOT" && ./gradlew :app:assembleRelease)
            APK_PATH="$REPO_ROOT/app/build/outputs/apk/release/app-release.apk"
        fi
        echo "APK ready: $APK_PATH"

        if [ "$CREATE_PACKAGE" = true ]; then
            OUT_APK="$DIST_DIR/GyroTrackpad-v${VERSION_NAME}-android.apk"
            cp "$APK_PATH" "$OUT_APK"
            echo "Packaged Android APK: $OUT_APK"
        fi

        if [ -n "$ADB_BIN" ]; then
            DEVICE_SERIAL="$("$ADB_BIN" devices 2>/dev/null | awk 'NR>1 && $2=="device" {print $1; exit}')"
            if [ -n "$DEVICE_SERIAL" ]; then
                echo "Installing APK to ADB device $DEVICE_SERIAL..."
                "$ADB_BIN" -s "$DEVICE_SERIAL" install -r "$APK_PATH"
                if [ "$BUILD_MODE" = "release" ]; then
                    echo "Compiling native ARM64 AOT profile on device..."
                    "$ADB_BIN" -s "$DEVICE_SERIAL" shell cmd package compile -m speed -f "$ANDROID_PKG" >/dev/null 2>&1 || true
                fi
                # Optional USB bridge fallback while cable is plugged in
                "$ADB_BIN" -s "$DEVICE_SERIAL" reverse tcp:19847 tcp:19847 >/dev/null 2>&1 || true
                ANDROID_INSTALLED=true
                echo "Installed $ANDROID_PKG on $DEVICE_SERIAL (USB reverse port 19847 configured)."
            else
                echo "No authorized ADB device detected — skipping automatic install."
                echo "Connect phone with USB debugging and run: adb install -r \"$APK_PATH\""
            fi
        else
            echo "adb not found in PATH — install manually: $APK_PATH"
        fi
    fi
fi

# ── Summary & One-Time Permissions Checklist ─────────────────────────────────
echo ""
echo "============================================================"
echo " Setup Complete — One-Time Permissions Checklist"
echo "============================================================"
if [ "$CREATE_PACKAGE" = true ]; then
    echo " [Shareable Package Ready in ./dist/]"
    ls -lh "$DIST_DIR" 2>/dev/null || true
    echo ""
fi
if [ "$DO_ANDROID" = true ]; then
    if [ "$ANDROID_SKIPPED" = true ]; then
        echo " [Android] Build skipped ($ANDROID_SKIP_REASON)."
        echo "           Use the prebuilt GyroTrackpad APK on your phone, or install Android SDK and run './setup.sh --android-only'."
    elif [ "$ANDROID_INSTALLED" = true ]; then
        echo " [Android] Installed: $ANDROID_PKG"
    else
        echo " [Android] Install $APK_PATH on your phone."
    fi
    echo "   1. Open Gyro Trackpad and allow Bluetooth permissions (Nearby devices)."
    echo "   2. Go to Connect -> Scan -> pair with your Mac/PC/TV."
    echo "   3. GrapheneOS / privacy ROMs only: App Info -> Permissions -> enable Network"
    echo "      (required for Wi-Fi Mac Helper native 120Hz scroll & Auto-Keyboard)."
fi
if [ "$DO_MAC" = true ] && [ "$IS_MAC" = true ]; then
    echo ""
    echo " [macOS] LinkpadHelper.app installed at $APP_DEST (menu bar icon)."
    echo "   1. Open System Settings -> Privacy & Security -> Accessibility."
    echo "   2. Enable 'Linkpad Helper' (or click the menu bar icon -> Step 1: Grant Accessibility)."
    echo "      Tip: If updating an ad-hoc build and toggling doesn't stick,"
    echo "           select the old entry, click '-', then '+' and add $APP_DEST."
    echo "   3. Keep Mac & phone on the same Wi-Fi (no firewall changes needed)."
    echo "      (Tip: Linkpad works over Bluetooth HID alone even when LinkpadHelper is closed.)"
fi
echo "============================================================"
