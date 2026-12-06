#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
APP_DIR="$SCRIPT_DIR/LinkpadHelper.app"
BIN_DIR="$APP_DIR/Contents/MacOS"
INSTALL_PATH="/Applications/LinkpadHelper.app"

INSTALL_TO_APPS=false
FORCE_ADHOC=false
UNIVERSAL=false

for arg in "$@"; do
    case "$arg" in
        --install)   INSTALL_TO_APPS=true ;;
        --adhoc)     FORCE_ADHOC=true ;;
        --universal) UNIVERSAL=true ;;
        -h|--help)
            echo "Usage: $0 [--install] [--universal] [--adhoc]"
            echo "  --install    Copy built bundle to /Applications/LinkpadHelper.app"
            echo "  --universal  Build a Universal Binary (arm64 + x86_64) for sharing across all Macs"
            echo "  --adhoc      Force ad-hoc code signing ('-') instead of auto-detecting a dev cert"
            echo "  Env: LINKPAD_SIGN_IDENTITY='<cert name or SHA-1>' to pick a specific signing identity"
            exit 0
            ;;
        *)
            echo "Unknown option: $arg" >&2
            exit 1
            ;;
    esac
done

rm -rf "$APP_DIR"
mkdir -p "$BIN_DIR"

cat > "$APP_DIR/Contents/Info.plist" << 'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleName</key>
    <string>Linkpad Helper</string>
    <key>CFBundleDisplayName</key>
    <string>Linkpad Helper</string>
    <key>CFBundleIdentifier</key>
    <string>com.btremote.linkpad.helper</string>
    <key>CFBundleVersion</key>
    <string>3</string>
    <key>CFBundleShortVersionString</key>
    <string>1.2.0</string>
    <key>CFBundleExecutable</key>
    <string>LinkpadHelper</string>
    <key>CFBundleInfoDictionaryVersion</key>
    <string>6.0</string>
    <key>CFBundlePackageType</key>
    <string>APPL</string>
    <key>CFBundleSignature</key>
    <string>????</string>
    <key>LSMinimumSystemVersion</key>
    <string>13.0</string>
    <key>LSUIElement</key>
    <true/>
    <key>NSLocalNetworkUsageDescription</key>
    <string>Linkpad Helper receives low-latency trackpad scroll gestures from your Android phone on the local network.</string>
    <key>NSBonjourServices</key>
    <array>
        <string>_linkpad._tcp</string>
        <string>_linkpadphone._tcp</string>
    </array>
</dict>
</plist>
EOF

printf 'APPL????' > "$APP_DIR/Contents/PkgInfo"

SWIFT_FLAGS=(
    -O
    -parse-as-library
    -framework AppKit
    -framework ApplicationServices
    -framework CoreGraphics
    -framework Network
)

if [ "$UNIVERSAL" = true ]; then
    echo "Compiling LinkpadHelper.swift (Universal: arm64 + x86_64)..."
    TMP_ARM="$BIN_DIR/LinkpadHelper-arm64"
    TMP_X64="$BIN_DIR/LinkpadHelper-x86_64"
    swiftc "${SWIFT_FLAGS[@]}" -target arm64-apple-macos13.0 "$SCRIPT_DIR/LinkpadHelper.swift" -o "$TMP_ARM"
    swiftc "${SWIFT_FLAGS[@]}" -target x86_64-apple-macos13.0 "$SCRIPT_DIR/LinkpadHelper.swift" -o "$TMP_X64"
    lipo -create -output "$BIN_DIR/LinkpadHelper" "$TMP_ARM" "$TMP_X64"
    rm -f "$TMP_ARM" "$TMP_X64"
else
    echo "Compiling LinkpadHelper.swift..."
    swiftc "${SWIFT_FLAGS[@]}" "$SCRIPT_DIR/LinkpadHelper.swift" -o "$BIN_DIR/LinkpadHelper"
fi

chmod +x "$BIN_DIR/LinkpadHelper"
# Strip local macOS extended attributes (provenance/macl/quarantine) before signing & zipping
xattr -cr "$APP_DIR" 2>/dev/null || true

# Pick a real signing identity when available so macOS Accessibility (TCC) persists across rebuilds.
SIGN_ID="${LINKPAD_SIGN_IDENTITY:-}"
SIGN_MODE="custom"

if [ "$FORCE_ADHOC" = true ]; then
    SIGN_ID="-"
    SIGN_MODE="ad-hoc"
elif [ -z "$SIGN_ID" ]; then
    DETECTED="$(security find-identity -v -p codesigning 2>/dev/null \
        | grep -E '"(Developer ID Application|Apple Development):' \
        | head -n 1 \
        | awk '{print $2}' || true)"
    if [ -n "$DETECTED" ]; then
        SIGN_ID="$DETECTED"
        SIGN_MODE="certificate ($DETECTED)"
    else
        SIGN_ID="-"
        SIGN_MODE="ad-hoc"
    fi
fi

echo "Signing LinkpadHelper.app ($SIGN_MODE)..."
if [ "$SIGN_ID" = "-" ]; then
    codesign --force --deep --sign - --identifier "com.btremote.linkpad.helper" "$APP_DIR"
else
    codesign --force --deep --sign "$SIGN_ID" --identifier "com.btremote.linkpad.helper" "$APP_DIR"
fi

echo "Built: $APP_DIR"
if [ "$SIGN_ID" = "-" ]; then
    echo "Note: Ad-hoc signed. After future updates, if macOS Accessibility stops working,"
    echo "      remove the old entry with '-' and re-add /Applications/LinkpadHelper.app with '+'."
fi

if [ "$INSTALL_TO_APPS" = true ]; then
    pkill -x LinkpadHelper 2>/dev/null || true
    sleep 0.3
    rm -rf "$INSTALL_PATH"
    cp -R "$APP_DIR" "$INSTALL_PATH"
    echo "Installed: $INSTALL_PATH"
fi
