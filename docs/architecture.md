# Architecture

This document describes the internal architecture of the ARIA Android app.

## Package Structure

```
com.aria.app
├── data/
│   ├── model/                    # Data models
│   ├── preferences/              # SharedPreferences management
│   └── repository/               # Data access layer
├── ui/
│   ├── screens/                  # Composable screens
│   ├── components/               # Reusable UI components
│   └── theme/                    # Material Design theme
├── viewmodel/                    # MainViewModel
├── sms/                          # SMS/MMS broadcast receivers
├── pendant/                      # Limitless Pendant BLE integration
├── recording/                    # Audio recording service
├── sync/                         # Background sync service (15-min interval)
├── MainActivity.kt               # Main entry point
└── AriaApplication.kt            # App initialization
```

## Data Flow

### SMS/MMS Sync Flow

```
Android ContentProvider (SMS/MMS)
    ↓
MessageRepository (queries content://sms, content://mms)
    ↓
SmsReceiver/MmsReceiver (broadcast receivers)
    ↓
VaultRepository (SAF writes via DocumentFile)
    ↓
Sync Folder (ARIA/Messages/*.md)
```

### Contact Relationship Flow

```
Google Contacts (source of truth)
    ↓
ContactRepository (reads names, events, emails, org)
    ↓
ContactRelationshipRepository (builds unified view with stats)
    ↓
Cached in SharedPreferences
    ↓
VaultRepository (syncs to ARIA/Contacts/)
```

## Key Components

### MainViewModel

Central orchestrator located at `viewmodel/MainViewModel.kt`. Manages:

- `StateFlow<AppState>` for reactive UI updates
- Coordinates vault sync, contacts, updates, and pendant
- Repository initialization and lifecycle

### Repositories

| Repository | Purpose | Location |
|------------|---------|----------|
| `MessageRepository` | Query SMS/MMS from ContentProviders | `data/repository/` |
| `VaultRepository` | SAF-based vault writes | `data/repository/` |
| `ContactRepository` | Phone normalization and lookup | `data/repository/` |
| `ContactRelationshipRepository` | Unified contact view with interaction stats | `data/repository/` |
| `CallLogRepository` | Call history queries | `data/repository/` |
| `UpdateRepository` | App update checking | `data/repository/` |
| `AudioRecordingRepository` | Audio recording to WAV | `data/repository/` |

### Broadcast Receivers

| Receiver | Intent Action | Purpose |
|----------|---------------|---------|
| `SmsReceiver` | `SMS_RECEIVED` | Sync incoming SMS to vault |
| `MmsReceiver` | `WAP_PUSH_RECEIVED` | Sync incoming MMS to vault |
| `ExternalSmsSendReceiver` | `com.aria.app.SEND_SMS` | SMS gateway for external apps |

### Services

| Service | Foreground Type | Purpose |
|---------|-----------------|---------|
| `AudioRecordingService` | `microphone` | Background audio recording |
| `PendantService` | `connectedDevice` | BLE connection to Pendant |
| `SyncService` | `dataSync` | Background vault sync |

### Sync Strategy

`SyncService` uses incremental sync with timestamp tracking:

- **First sync**: Full rewrite of messages from the last 30 days via `writeMessagesToVault()`
- **Subsequent syncs**: Append-only via `appendMessagesToVault()` using the last check timestamp
- **Startup**: Sync is deferred (not immediate) to avoid blocking app launch
- **Contacts**: Cached in SharedPreferences for instant startup, synced incrementally

## State Management

The app uses a single `AppState` data class with `StateFlow` for reactive UI updates:

```kotlin
data class AppState(
    // Vault
    val vaultUri: Uri? = null,
    val vaultDisplayPath: String = "No folder selected",

    // Permissions
    val hasSmsPermission: Boolean = false,
    val hasContactsPermission: Boolean = false,
    // ... other permissions

    // Contacts
    val contactRelationships: List<ContactRelationship> = emptyList(),

    // Sync Status
    val isSyncingMessages: Boolean = false,
    val lastSyncTimestamp: Long = 0L,

    // Updates
    val updateAvailable: UpdateInfo? = null,

    // Recording
    val isRecording: Boolean = false,

    // Pendant
    val pendant: PendantState = PendantState()
)
```

## Coroutine Patterns

### ViewModel Operations

```kotlin
viewModelScope.launch(Dispatchers.IO) {
    // Background work
    withContext(Dispatchers.Main) {
        // UI updates
    }
}
```

### Broadcast Receivers

```kotlin
override fun onReceive(context: Context, intent: Intent) {
    val pendingResult = goAsync()
    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
        try {
            // Process message
        } finally {
            pendingResult.finish()
        }
    }
}
```

## Content Provider Queries

### SMS

- Inbox: `content://sms/inbox`
- Sent: `content://sms/sent`

### MMS

- Main record: `content://mms/{id}` (DATE in seconds)
- Text/attachments: `content://mms/{id}/part`
- Addresses: `content://mms/{id}/addr`

Address types:
- FROM = 137
- TO = 151
- CC = 129
- BCC = 130

## Storage Access Framework

Vault access uses `DocumentFile` API for compatibility with scoped storage:

```kotlin
val vaultDir = DocumentFile.fromTreeUri(context, vaultUri)
val messagesDir = vaultDir?.findFile("ARIA")?.findFile("Messages")
    ?: vaultDir?.createDirectory("ARIA")?.createDirectory("Messages")
```

URI permissions are persisted via `takePersistableUriPermission()`.
