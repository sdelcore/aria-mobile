#!/bin/bash
set -e

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJECT_DIR="$(dirname "$SCRIPT_DIR")"
PUBLIC_DIR="$SCRIPT_DIR/public"

# Load config
ENV_FILE="$PROJECT_DIR/.env"
if [ ! -f "$ENV_FILE" ]; then
    echo "Error: .env file not found at $ENV_FILE"
    echo "Copy .env.example to .env and fill in your values."
    exit 1
fi
source "$ENV_FILE"

HOST="${UPDATE_HOST:?UPDATE_HOST not set in .env}"
VM_HOST_VAL="${VM_HOST:?VM_HOST not set in .env}"
VM_USER_VAL="${VM_USER:-root}"
VM_PATH_VAL="${VM_PATH:?VM_PATH not set in .env}"

# Build the release APK
echo "Building release APK..."
cd "$PROJECT_DIR"
./gradlew assembleRelease 2>/dev/null || ./gradlew assembleDebug

# Find the APK
if [ -f "$PROJECT_DIR/app/build/outputs/apk/release/app-release.apk" ]; then
    APK_PATH="$PROJECT_DIR/app/build/outputs/apk/release/app-release.apk"
elif [ -f "$PROJECT_DIR/app/build/outputs/apk/debug/app-debug.apk" ]; then
    APK_PATH="$PROJECT_DIR/app/build/outputs/apk/debug/app-debug.apk"
else
    echo "Error: No APK found"
    exit 1
fi

echo "Using APK: $APK_PATH"

# Copy APK
cp "$APK_PATH" "$PUBLIC_DIR/aria.apk"

# Calculate SHA256
SHA256=$(sha256sum "$PUBLIC_DIR/aria.apk" | cut -d' ' -f1)
echo "SHA256: $SHA256"

# Get version info from build.gradle.kts
VERSION_CODE=$(grep -oP 'versionCode\s*=\s*\K\d+' "$PROJECT_DIR/app/build.gradle.kts")
VERSION_NAME=$(grep -oP 'versionName\s*=\s*"\K[^"]+' "$PROJECT_DIR/app/build.gradle.kts")

echo "Version: $VERSION_NAME ($VERSION_CODE)"

# Update manifest
cat > "$PUBLIC_DIR/manifest.json" << EOF
{
  "versionCode": $VERSION_CODE,
  "versionName": "$VERSION_NAME",
  "downloadUrl": "http://$HOST/aria.apk",
  "sha256": "$SHA256",
  "releaseNotes": "Update pushed at $(date)"
}
EOF

# Push to VM
echo ""
echo "Pushing to $VM_HOST_VAL:$VM_PATH_VAL..."
scp "$PUBLIC_DIR/aria.apk" "$PUBLIC_DIR/manifest.json" "$VM_USER_VAL@$VM_HOST_VAL:$VM_PATH_VAL/"
ssh "$VM_USER_VAL@$VM_HOST_VAL" "chmod 644 $VM_PATH_VAL/*"

echo ""
echo "Update pushed successfully!"
echo "Manifest URL: http://$HOST/manifest.json"
echo "APK URL: http://$HOST/aria.apk"
