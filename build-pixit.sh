#!/data/data/com.termux/files/usr/bin/bash

cd "$(dirname "$0")" || exit 1

echo "Creating pre-build backup..."
./backup-pixit.sh || {
    echo "BACKUP FAILED. Build cancelled."
    exit 1
}

echo "Building PIXIT-SE..."
./gradlew assembleDebug || {
    echo "BUILD FAILED. APK not copied."
    exit 1
}

APK="app/build/outputs/apk/debug/app-debug.apk"
DEST="$HOME/storage/downloads/PIXIT-SE-debug.apk"

if [ ! -f "$APK" ]; then
    echo "APK not found."
    exit 1
fi

cp "$APK" "$DEST" || exit 1

echo "BUILD SUCCESSFUL"
echo "Backup and APK saved to Downloads."
