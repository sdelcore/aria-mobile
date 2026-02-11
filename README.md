# ARIA Android

Android app for syncing SMS/MMS messages to a sync folder with contact management, audio recording, and Limitless Pendant integration.

## Features

- **SMS/MMS Sync** - Automatically sync messages to organized markdown files
- **Contact Management** - Relationship profiles with notes, important dates, and interaction stats
- **Limitless Pendant** - BLE integration for audio capture and download
- **Audio Recording** - Record from device microphone to vault
- **SMS Gateway** - Receive external intents to send SMS
- **Self-Update** - Download and install updates from hosted server

## Quick Start

```bash
# Enter development environment
direnv allow

# Build debug APK
./gradlew assembleDebug

# Output: app/build/outputs/apk/debug/app-debug.apk
```

## App Setup

1. Install the APK on your Android device
2. Grant permissions when prompted (SMS, Contacts, Bluetooth)
3. Open Settings and select your sync folder
4. The app creates `ARIA/` folder structure automatically

## Vault Structure

```
[Sync Folder]/ARIA/
├── Messages/              # SMS/MMS conversations
├── Contacts/              # Contact relationship files
├── Attachments/           # MMS media files
└── Recordings/
    ├── *.wav              # Device audio recordings
    └── Pendant/           # Limitless Pendant audio
```

## Screens

| Tab | Purpose |
|-----|---------|
| **Record** | Device audio recording controls |
| **Pendant** | Pendant status, scanning, connection, audio download |
| **Contacts** | Contact list with search, relationship editing |

## Documentation

| Document | Description |
|----------|-------------|
| [Architecture](docs/architecture.md) | App structure, data flow, components |
| [Features](docs/features.md) | Feature descriptions and usage |
| [Setup](docs/setup.md) | Build, permissions, configuration |
| [Vault Format](docs/vault-format.md) | File structure and markdown formats |
| [Pendant Integration](docs/pendant-integration.md) | BLE protocol and audio handling |
| [API Reference](docs/api-reference.md) | Classes, methods, data models |

## Project Structure

```
app/src/main/kotlin/com/aria/app/
├── MainActivity.kt
├── data/
│   ├── model/              # Message, Contact, AppState
│   ├── preferences/        # PreferencesManager
│   └── repository/         # Data access layer
├── sms/                    # SMS/MMS receivers
├── pendant/                # BLE integration
├── recording/              # Audio recording service
├── sync/                   # Background sync
├── ui/
│   ├── screens/            # Compose screens
│   └── components/         # Reusable components
└── viewmodel/              # MainViewModel
```

## Permissions

| Permission | Purpose |
|------------|---------|
| `READ_SMS`, `RECEIVE_SMS`, `RECEIVE_MMS` | Message sync |
| `SEND_SMS` | SMS gateway |
| `READ_CONTACTS`, `WRITE_CONTACTS` | Contact management |
| `READ_CALL_LOG` | Interaction statistics |
| `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT` | Pendant integration |
| `RECORD_AUDIO` | Device recording |

## SMS Gateway

External apps can send SMS via broadcast:

```
Action: com.aria.app.SEND_SMS
Extras:
  - phone_number: String
  - message: String
```

## Deploying Updates

```bash
# Update versionCode and versionName in app/build.gradle.kts
bash update-server/push-update.sh
```

## Development

- **Language:** Kotlin
- **UI:** Jetpack Compose
- **Min SDK:** 28 (Android 9)
- **Target SDK:** 34
- **BLE:** Kable library

## Related Components

- **update-server/** - APK hosting and manifest generation
