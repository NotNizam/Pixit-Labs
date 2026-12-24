#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail

cd "$(dirname "$0")"
DATE=$(date +%Y%m%d-%H%M%S)
DEST="$HOME/storage/downloads/PIXIT-SE-Backup-$DATE.zip"
mkdir -p "$HOME/storage/downloads"

zip -r "$DEST" . \
  -x "./.gradle/*" \
     "./.kotlin/*" \
     "./local.properties" \
     "./keystore.properties" \
     "./*.jks" \
     "./*.keystore" \
     "*/build/*" \
     "./.git/*" \
     "*/.git/*" \
     "./pixit-build.log" \
     "./auditor/reports/*"

test -s "$DEST"
echo "BACKUP SUCCESSFUL"
echo "$DEST"
