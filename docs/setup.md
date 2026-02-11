# Setup

This document covers building, configuring, and deploying the ARIA Android app.

## Build Requirements

- **JDK 17** - Required for Android Gradle Plugin
- **Android SDK** - API level 28-34
- **direnv** - Environment setup (optional but recommended)

The project uses Nix flakes for reproducible development environments.

## Development Environment

```bash
# Enter development shell (sets up Android SDK, JDK17)
direnv allow

# Or manually with Nix
nix develop
```

## Build Commands

```bash
# Build debug APK
./gradlew assembleDebug

# Build release APK
./gradlew assembleRelease

# Run tests
./gradlew test

# Clean build
./gradlew clean
```

### Output Locations

- Debug: `app/build/outputs/apk/debug/app-debug.apk`
- Release: `app/build/outputs/apk/release/app-release.apk`

## Permissions

The app requires the following permissions:

### Messaging

| Permission | Purpose |
|------------|---------|
| `READ_SMS` | Read SMS messages from ContentProvider |
| `RECEIVE_SMS` | Receive incoming SMS broadcasts |
| `RECEIVE_MMS` | Receive incoming MMS broadcasts |
| `SEND_SMS` | Send SMS via gateway feature |

### Contacts

| Permission | Purpose |
|------------|---------|
| `READ_CONTACTS` | Read contact names and details |
| `WRITE_CONTACTS` | Update contact notes and events |
| `READ_CALL_LOG` | Read call history for statistics |
| `READ_PHONE_STATE` | Detect device phone number |

### Bluetooth (Pendant)

| Permission | Purpose |
|------------|---------|
| `BLUETOOTH` | Legacy Bluetooth (SDK ≤ 30) |
| `BLUETOOTH_ADMIN` | Legacy Bluetooth admin (SDK ≤ 30) |
| `BLUETOOTH_SCAN` | Scan for BLE devices |
| `BLUETOOTH_CONNECT` | Connect to BLE devices |

### Audio

| Permission | Purpose |
|------------|---------|
| `RECORD_AUDIO` | Record from device microphone |
| `FOREGROUND_SERVICE` | Run recording service |
| `FOREGROUND_SERVICE_MICROPHONE` | Foreground service type |

### Other

| Permission | Purpose |
|------------|---------|
| `INTERNET` | Download updates, network features |
| `POST_NOTIFICATIONS` | Show service notifications (Android 13+) |
| `REQUEST_INSTALL_PACKAGES` | Install APK updates |

## Sync Folder Setup

1. Open the app and go to **Settings**
2. Tap **Select Folder**
3. Choose your sync folder directory
4. Grant persistent access when prompted

The app creates the following structure:

```
[Sync Folder]/ARIA/
├── Messages/              # SMS/MMS conversations
├── Contacts/              # Contact relationship files
├── Attachments/           # MMS media
└── Recordings/
    ├── *.wav              # Device audio recordings
    └── Pendant/           # Pendant audio downloads
```

## Update Server

### Default Configuration

Updates are served from `http://apk.aria.tap/manifest.json`

### Manifest Format

```json
{
    "versionCode": 87,
    "versionName": "1.37.0",
    "downloadUrl": "http://apk.aria.tap/aria-1.37.0.apk",
    "sha256": "abc123...",
    "releaseNotes": "Bug fixes and improvements"
}
```

### Deploying Updates

```bash
# Update versionCode and versionName in app/build.gradle.kts
# Then deploy:
bash update-server/push-update.sh
```

The script:
1. Builds the APK
2. Calculates SHA256 hash
3. Updates `manifest.json`
4. Uploads to the update server

## Version Management

Versions are defined in `app/build.gradle.kts`:

```kotlin
android {
    defaultConfig {
        versionCode = 87          // Integer, increment each release
        versionName = "1.37.0"    // Semantic version string
    }
}
```

Both must be incremented when deploying updates.

## Network Security

The app allows cleartext traffic to local servers via `network_security_config.xml`:

```xml
<domain-config cleartextTrafficPermitted="true">
    <domain includeSubdomains="true">aria.tap</domain>
</domain-config>
```

This enables communication with the local update server and Aria services.

## Environment Variables

For development and testing:

| Variable | Purpose |
|----------|---------|
| `PENDANT_ADDRESS` | Override default Pendant BLE MAC address |
