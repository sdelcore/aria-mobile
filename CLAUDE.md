# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Build Commands

```bash
# Development environment (required - sets up Android SDK, JDK17)
direnv allow

# Build debug APK
./gradlew assembleDebug

# Build and deploy to update server
bash update-server/push-update.sh

# Output location
app/build/outputs/apk/debug/app-debug.apk
```

## Architecture Overview

ARIA is an Android app for SMS/MMS sync, contact management, audio recording, and Limitless Pendant integration.

### Data Flow

```
Android ContentProvider (SMS/MMS)
    ↓
MessageRepository (queries content://sms, content://mms)
    ↓
SmsReceiver/MmsReceiver (broadcast receivers)
    ↓
VaultRepository (SAF writes to ARIA/Messages/)
    ↓
Sync Folder (markdown files)
```

### Key Components

**MainViewModel** (`viewmodel/MainViewModel.kt`)
- Central orchestrator
- Manages `StateFlow<AppState>` for reactive UI
- Coordinates vault sync, contacts, and updates

**Repositories** (`data/repository/`)
- `MessageRepository`: Queries SMS/MMS from content providers
- `VaultRepository`: SAF-based writes using `DocumentFile`
- `ContactRepository`: Phone normalization and name lookup
- `ContactRelationshipRepository`: Unified contact view with interaction stats
- `CallLogRepository`: Call history queries
- `AudioRecordingRepository`: Audio recording to WAV
- `UpdateRepository`: App update checking and installation

**Broadcast Receivers** (`sms/`)
- `SmsReceiver`: Handles `SMS_RECEIVED_ACTION`, syncs to vault
- `MmsReceiver`: Handles `WAP_PUSH_RECEIVED_ACTION`, syncs to vault
- `ExternalSmsSendReceiver`: SMS gateway for external intents

**Services**
- `SyncService` (`sync/`): Background vault sync via foreground service (15-min interval)
- `AudioRecordingService` (`recording/`): Device microphone recording
- `PendantService` (`pendant/`): BLE connection to Limitless Pendant

**PreferencesManager** (`data/preferences/PreferencesManager.kt`)
- Vault URI and sync timestamps
- Contact cache
- Read message ID tracking

### Message Model

```kotlin
sealed class Message {
    data class Sms(...) : Message()
    data class Mms(..., val attachments: List<Attachment>) : Message()
}
```

MMS timestamps are in seconds (not milliseconds) - MessageRepository converts them.

### Coroutine Patterns

- ViewModel operations: `viewModelScope.launch(Dispatchers.IO)`
- Broadcast receivers: `CoroutineScope(SupervisorJob() + Dispatchers.IO)` with `goAsync()`

## Android-Specific Notes

**Permissions** (AndroidManifest.xml):
- `READ_SMS`, `RECEIVE_SMS`, `RECEIVE_MMS`, `SEND_SMS` for messaging
- `READ_CONTACTS`, `WRITE_CONTACTS` for contacts
- `READ_CALL_LOG` for contact statistics
- `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT` for pendant BLE
- `RECORD_AUDIO` for device recording
- `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `FOREGROUND_SERVICE_DATA_SYNC` for background services

**Storage Access Framework**:
- Vault access uses `DocumentFile` API
- URI permissions persisted via `takePersistableUriPermission`

**MMS Content Provider Structure**:
```
content://mms/{id}        → Main record (DATE in seconds)
content://mms/{id}/part   → Text/attachments
content://mms/{id}/addr   → Addresses (type 137=FROM, 151=TO)
```

## UI Structure

**MainScreen** - Three tabs:
1. **Record Tab** - Device audio recording controls
2. **Pendant Tab** - Pendant status, scanning, connection, audio download
3. **Contacts Tab** - Contact list with search

**SettingsScreen** - Permissions, sync folder selection, sync status, updates

**ContactDetailScreen** - Edit contact relationships

## Version Management

Version defined in `app/build.gradle.kts`:
- `versionCode` - Integer, increment for each release
- `versionName` - Semantic version string (e.g., "1.37.0")

Both must be incremented when deploying via `update-server/push-update.sh`.
