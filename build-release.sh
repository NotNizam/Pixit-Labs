#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail

cd "$(dirname "$0")"

if [ ! -f "keystore.properties" ]; then
    echo "Release signing is not configured."
    echo "1. Generate pixit-release.jks with keytool."
    echo "2. Copy keystore.properties.example to keystore.properties."
    echo "3. Fill in the keystore password, alias and key password."
    exit 1
fi

./backup-pixit.sh
./gradlew clean assembleRelease

APK="app/build/outputs/apk/release/app-release.apk"
DEST="$HOME/storage/downloads/PIXIT-SE-1.1.0-release.apk"

if [ ! -s "$APK" ]; then
    echo "Release APK not found or empty."
    exit 1
fi

mkdir -p "$(dirname "$DEST")"
cp "$APK" "$DEST"
echo "SIGNED RELEASE BUILD SUCCESSFUL"
echo "APK: $DEST"
