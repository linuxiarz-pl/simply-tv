#!/usr/bin/env bash
# Sets up and launches an Android TV emulator
# and installs simply-tv on it.
#
# Prerequisites on CachyOS / Arch:
#   sudo pacman -S android-tools jdk17-openjdk
#
set -euo pipefail

cd "$(dirname "$0")/.."

echo "==> Sprawdzanie wymaganych składników systemowych..."

MISSING_PKGS=()
if ! command -v adb >/dev/null 2>&1; then
    MISSING_PKGS+=("android-tools")
fi

JDK17_DIR="/usr/lib/jvm/java-17-openjdk"
if [ ! -d "$JDK17_DIR" ]; then
    MISSING_PKGS+=("jdk17-openjdk")
fi

if [ ${#MISSING_PKGS[@]} -gt 0 ]; then
    echo ""
    echo "   Brakuje wymaganych pakietów w systemie:"
    echo "    sudo pacman -S ${MISSING_PKGS[*]}"
    echo ""
    echo "Zainstaluj je powyższym poleceniem i uruchom ten skrypt ponownie."
    exit 1
fi

export JAVA_HOME="$JDK17_DIR"
export PATH="$JAVA_HOME/bin:$PATH"

SDK_ROOT="${ANDROID_HOME:-$HOME/Android/Sdk}"
mkdir -p "$SDK_ROOT"
export ANDROID_HOME="$SDK_ROOT"
export ANDROID_SDK_ROOT="$SDK_ROOT"
export PATH="$SDK_ROOT/cmdline-tools/latest/bin:$SDK_ROOT/emulator:$SDK_ROOT/platform-tools:$PATH"

# 1. Download Android command-line tools if missing
if [ ! -x "$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager" ]; then
    echo "==> Pobieranie Android SDK Command Line Tools..."
    CLT_VERSION="11076708"
    TMP_ZIP="/tmp/cmdline-tools-$CLT_VERSION.zip"
    curl -fL -o "$TMP_ZIP" "https://dl.google.com/android/repository/commandlinetools-linux-${CLT_VERSION}_latest.zip"
    mkdir -p "$SDK_ROOT/cmdline-tools"
    unzip -q -o "$TMP_ZIP" -d "$SDK_ROOT/cmdline-tools"
    rm -rf "$SDK_ROOT/cmdline-tools/latest"
    mv "$SDK_ROOT/cmdline-tools/cmdline-tools" "$SDK_ROOT/cmdline-tools/latest"
    rm -f "$TMP_ZIP"
fi

# 2. Accept licenses
echo "==> Akceptowanie licencji Android SDK..."
yes | sdkmanager --licenses >/dev/null 2>&1 || true

# 3. Detect and download Android TV system image
echo "==> Wyszukiwanie dostępnych obrazów Android TV w repozytorium Google..."

# Try finding available x86_64 or x86 TV images from remote manifest
SYS_IMG="$(sdkmanager --list 2>/dev/null | grep -E 'system-images;android-[0-9]+;android-tv;x86_64' | awk '{print $1}' | sort -V -r | head -n 1 || true)"

if [ -z "$SYS_IMG" ]; then
    SYS_IMG="$(sdkmanager --list 2>/dev/null | grep -E 'system-images;android-[0-9]+;.*tv.*;x86(_64)?' | awk '{print $1}' | sort -V -r | head -n 1 || true)"
fi

# Fallback default
if [ -z "$SYS_IMG" ]; then
    SYS_IMG="system-images;android-33;android-tv;x86_64"
fi

echo "    Wybrany obraz: $SYS_IMG"

IMG_DIR="$SDK_ROOT/$(echo "$SYS_IMG" | tr ';' '/')"
if [ ! -d "$IMG_DIR" ] || [ ! -x "$SDK_ROOT/emulator/emulator" ]; then
    echo "==> Pobieranie emulatora i obrazu $SYS_IMG (~1.2 GB)... Może to chwilę potrwać."
    sdkmanager "emulator" "platform-tools" "$SYS_IMG"
fi

# 4. Create AVD if it doesn't exist
AVD_NAME="simply_tv_atv"
AVD_DIR="$HOME/.android/avd/${AVD_NAME}.avd"
if ! avdmanager list avd 2>/dev/null | grep -q "$AVD_NAME"; then
    echo "==> Tworzenie urządzenia wirtualnego Android TV (1080p)..."
    echo "no" | avdmanager create avd -n "$AVD_NAME" -k "$SYS_IMG" --device "tv_1080p" --force
fi

# Ensure D-Pad and Keyboard are explicitly enabled in config.ini (avdmanager leaves them out by default)
CONFIG_INI="$AVD_DIR/config.ini"
if [ -f "$CONFIG_INI" ]; then
    echo "==> Włączanie D-Pad i klawiatury w config.ini..."
    sed -i '/^hw.dPad/d' "$CONFIG_INI"
    sed -i '/^hw.keyboard/d' "$CONFIG_INI"
    sed -i '/^hw.mainKeys/d' "$CONFIG_INI"
    echo "hw.dPad = yes" >> "$CONFIG_INI"
    echo "hw.keyboard = yes" >> "$CONFIG_INI"
    echo "hw.mainKeys = yes" >> "$CONFIG_INI"
fi

# 5. Check latest APK
APK="$(ls -t dist/simply-tv-*.apk 2>/dev/null | head -1 || true)"
if [ -z "$APK" ] || [ ! -f "$APK" ]; then
    echo "==> Budowanie najnowszego APK..."
    ./scripts/build-apk.sh
    APK="$(ls -t dist/simply-tv-*.apk 2>/dev/null | head -1)"
fi

echo "==> Uruchamianie emulatora Android TV ($AVD_NAME)..."
echo "    (Okno emulatora otworzy się na Twoim pulpicie)"

export QT_QPA_PLATFORM=xcb

emulator -avd "$AVD_NAME" -gpu host -accel on -no-boot-anim &
EMU_PID=$!

echo "==> Oczekiwanie na uruchomienie systemu Android TV..."
adb wait-for-device

while true; do
    BOOTED="$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r\n' || true)"
    if [ "$BOOTED" = "1" ]; then
        break
    fi
    sleep 2
done

echo "==> Android TV gotowy! Konfiguracja klawiatury..."
adb shell settings put secure show_ime_with_hard_keyboard 1 2>/dev/null || true

echo "==> Instalacja aplikacji $APK..."
adb install -r "$APK"

echo "==> Uruchamianie simply-tv na emulatorze..."
adb shell am start -n io.simplytv/.ui.MainActivity

echo ""
echo " simply-tv działa w emulatorze!"
echo "Sterowanie: użyj myszy lub klawiatury (strzałki, Enter, Esc, cyfry) albo wirtualnego pilota w oknie emulatora."

wait $EMU_PID
