# API Reference

This document describes the key classes, methods, and data models in the ARIA Android app.

## Data Models

### Message

Sealed class representing SMS or MMS messages.

```kotlin
sealed class Message {
    abstract val id: Long
    abstract val address: String
    abstract val body: String
    abstract val timestamp: Long
    abstract val isRead: Boolean
    abstract val isOutgoing: Boolean
    abstract val threadId: Long?

    data class Sms(
        override val id: Long,
        override val address: String,
        override val body: String,
        override val timestamp: Long,
        override val isRead: Boolean,
        override val isOutgoing: Boolean,
        override val threadId: Long? = null
    ) : Message()

    data class Mms(
        override val id: Long,
        override val address: String,
        override val body: String,
        override val timestamp: Long,
        override val isRead: Boolean,
        override val isOutgoing: Boolean,
        override val threadId: Long? = null,
        val attachments: List<Attachment>,
        val recipients: List<String> = emptyList(),
        val subject: String? = null
    ) : Message() {
        val isGroup: Boolean get() = recipients.size > 1
    }
}

data class Attachment(
    val id: Long,
    val mimeType: String,
    val name: String?,
    val size: Long,
    val contentUri: String?
)
```

### ContactRelationship

Enriched contact with relationship metadata.

```kotlin
data class ContactRelationship(
    val contactId: Long,
    val normalizedPhone: String,
    val displayName: String,
    val phoneNumbers: List<String>,
    val relationshipType: RelationshipType = RelationshipType.UNSET,
    val notes: String = "",
    val importantDates: List<ImportantDate> = emptyList(),
    val interactionStats: InteractionStats? = null,
    val emails: List<EmailEntry> = emptyList(),
    val organization: OrganizationInfo? = null
)

enum class RelationshipType(val displayName: String) {
    UNSET("Not Set"),
    FAMILY("Family"),
    FRIEND("Friend"),
    WORK("Work"),
    ACQUAINTANCE("Acquaintance"),
    SERVICE("Service/Business"),
    OTHER("Other")
}

data class InteractionStats(
    val lastMessageTimestamp: Long,
    val totalMessageCount: Int,
    val inboundCount: Int,
    val outboundCount: Int,
    val averageMessagesPerWeek: Float,
    val callCount: Int = 0,
    val incomingCallCount: Int = 0,
    val outgoingCallCount: Int = 0,
    val missedCallCount: Int = 0,
    val totalCallDurationSeconds: Long = 0L,
    val lastCallTimestamp: Long = 0L,
    val lastInteractionTimestamp: Long = 0L
)
```

### AppState

Application state for reactive UI.

```kotlin
data class AppState(
    // Vault
    val vaultUri: Uri? = null,
    val vaultDisplayPath: String = "No folder selected",

    // Permissions
    val hasSmsPermission: Boolean = false,
    val hasReceiveSmsPermission: Boolean = false,
    val hasContactsPermission: Boolean = false,
    val hasWriteContactsPermission: Boolean = false,
    val hasSendSmsPermission: Boolean = false,
    val hasCallLogPermission: Boolean = false,
    val hasBluetoothConnectPermission: Boolean = false,
    val hasBluetoothScanPermission: Boolean = false,
    val hasRecordAudioPermission: Boolean = false,

    // Contacts
    val contactRelationships: List<ContactRelationship> = emptyList(),
    val isContactsLoading: Boolean = false,

    // Sync Status
    val isSyncingMessages: Boolean = false,
    val lastSyncTimestamp: Long = 0L,
    val totalMessagesSynced: Int = 0,
    val logMessages: List<String> = emptyList(),

    // Updates
    val updateAvailable: UpdateInfo? = null,
    val isCheckingForUpdate: Boolean = false,
    val isDownloadingUpdate: Boolean = false,
    val downloadProgress: Float = 0f,
    val cachedApkFile: File? = null,

    // Recording
    val isRecording: Boolean = false,
    val recordingDurationSeconds: Int = 0,
    val lastRecordingFilename: String? = null,
    val recordingError: String? = null,

    // Pendant
    val pendant: PendantState = PendantState()
)
```

### PendantState

Pendant connection and device state.

```kotlin
data class PendantState(
    val connectionState: PendantConnectionState = PendantConnectionState.DISCONNECTED,
    val connectedDeviceAddress: String? = null,
    val firmwareVersion: String? = null,
    val hardwareVersion: String? = null,
    val serialNumber: String? = null,
    val deviceName: String? = null,
    val batteryLevel: Int? = null,
    val isCharging: Boolean = false,
    val recordingState: PendantRecordingState = PendantRecordingState.IDLE,
    val storageUsedPercent: Int = 0,
    val storedPages: Int = 0,
    val wifiConnected: Boolean = false,
    val wifiSsid: String? = null,
    val ledBrightness: Int = 100,
    val vadThreshold: Float = 0.5f,
    val isScanning: Boolean = false,
    val discoveredDevices: List<PendantDevice> = emptyList(),
    val isDownloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val lastDownloadedFilename: String? = null,
    val downloadError: String? = null
) {
    val isConnected: Boolean get() = connectionState == PendantConnectionState.CONNECTED
    val isConnecting: Boolean get() = connectionState in listOf(CONNECTING, BONDING, DISCOVERING_SERVICES)
    val hasStoredAudio: Boolean get() = storageUsedPercent > 0 || storedPages > 0
}

enum class PendantConnectionState {
    DISCONNECTED, SCANNING, CONNECTING, BONDING, DISCOVERING_SERVICES,
    CONNECTED, SYNCING, CONNECTION_FAILED, BLUETOOTH_DISABLED, PERMISSION_DENIED
}

enum class PendantRecordingState {
    IDLE, RECORDING, LISTENING
}
```

## MainViewModel

Central orchestrator for app operations.

### Properties

```kotlin
val state: StateFlow<AppState>
```

### Vault Methods

```kotlin
fun setVaultUri(uri: Uri)
fun syncMessages()
fun syncContacts()
fun syncAll()
```

### Contact Methods

```kotlin
fun saveContactRelationship(relationship: ContactRelationship)
fun refreshContacts()
```

### Update Methods

```kotlin
fun checkForUpdate()
fun downloadAndInstallUpdate()
```

### Recording Methods

```kotlin
fun startRecording()
fun stopRecording()
fun bindRecordingService()
```

### Pendant Methods

```kotlin
fun startPendantScan()
fun stopPendantScan()
fun connectToPendant(address: String)
fun disconnectFromPendant()
fun autoConnectToPendant()
fun downloadPendantAudio()
fun startPendantRecording()
fun stopPendantRecording()
fun clearPendantStorage()
fun setPendantLedBrightness(brightness: Int)
fun setPendantVadThreshold(threshold: Float)
fun addPendantWifiCredentials(ssid: String, password: String)
fun connectPendantToWifi(ssid: String)
fun disconnectPendantWifi()
```

### Utility Methods

```kotlin
fun addLog(message: String)
fun clearLogs()
fun refreshState()
```

## Repositories

### MessageRepository

Query SMS/MMS from ContentProviders.

```kotlin
class MessageRepository(private val contentResolver: ContentResolver) {
    fun getAllMessages(): List<Message>
    fun getMessagesSince(timestamp: Long): List<Message>
    fun getMessagesInBatches(
        batchSize: Int = 25,
        sinceTimestamp: Long? = null
    ): Flow<MessageBatch>
}

data class MessageBatch(
    val messages: List<Message>,
    val batchIndex: Int,
    val hasMore: Boolean
)
```

### VaultRepository

Read/write messages and contacts to vault.

```kotlin
class VaultRepository(private val context: Context) {
    fun writeMessagesToVault(
        vaultUri: Uri,
        messages: List<Message>,
        contactLookup: Map<String, String>
    ): Result<Int>

    fun appendMessagesToVault(
        vaultUri: Uri,
        messages: List<Message>,
        contactLookup: Map<String, String>
    ): Result<Int>

    fun getConversationFromVault(
        vaultUri: Uri,
        normalizedPhone: String,
        contactName: String?
    ): List<ParsedMessage>

    fun getAllConversationsFromVault(vaultUri: Uri): List<VaultConversation>

    fun writeContactsToVault(
        vaultUri: Uri,
        contacts: List<Contact>
    ): Result<Int>
}
```

### ContactRepository

Access Android Contacts.

```kotlin
class ContactRepository(private val contentResolver: ContentResolver) {
    fun getPhoneLookupMap(): Map<String, String>
    fun getAllContacts(): List<Contact>
    fun lookupContactNameDirect(phone: String): String?
    fun getContactWithDetails(contactId: Long): ContactDetails?
    fun updateContactNotes(
        contactId: Long,
        notes: String,
        relationshipType: RelationshipType
    ): Result<Unit>

    companion object {
        fun normalizePhoneNumber(phone: String): String
        fun lookupContactName(phone: String, lookupMap: Map<String, String>): String?
        fun getDevicePhoneNumber(context: Context): String?
    }
}
```

### CallLogRepository

Access call history.

```kotlin
class CallLogRepository(private val contentResolver: ContentResolver) {
    fun getAllCalls(): List<CallLogEntry>
    fun getCallsForContact(normalizedPhone: String): List<CallLogEntry>
    fun getCallsSince(timestamp: Long): List<CallLogEntry>
}

data class CallLogEntry(
    val id: Long,
    val number: String,
    val normalizedNumber: String,
    val type: CallType,
    val timestamp: Long,
    val duration: Long  // seconds
)

enum class CallType { INCOMING, OUTGOING, MISSED }
```

### UpdateRepository

Manage app updates.

```kotlin
class UpdateRepository(private val context: Context) {
    suspend fun checkForUpdate(manifestUrl: String): Result<UpdateInfo?>
    suspend fun downloadApk(
        updateInfo: UpdateInfo,
        onProgress: (Float) -> Unit
    ): Result<File>
    fun getCachedApk(updateInfo: UpdateInfo): File?
}

data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val downloadUrl: String,
    val sha256: String,
    val releaseNotes: String?
)
```

## Broadcast Receivers

### SmsReceiver

```kotlin
class SmsReceiver : BroadcastReceiver {
    // Intent: android.provider.Telephony.SMS_RECEIVED
    override fun onReceive(context: Context, intent: Intent)
}
```

### MmsReceiver

```kotlin
class MmsReceiver : BroadcastReceiver {
    // Intent: android.provider.Telephony.WAP_PUSH_RECEIVED
    // MIME: application/vnd.wap.mms-message
    override fun onReceive(context: Context, intent: Intent)
}
```

### ExternalSmsSendReceiver

```kotlin
class ExternalSmsSendReceiver : BroadcastReceiver {
    // Intent: com.aria.app.SEND_SMS
    // Extras: phone_number (String), message (String)
    override fun onReceive(context: Context, intent: Intent)
}
```

## Services

### AudioRecordingService

```kotlin
class AudioRecordingService : Service() {
    companion object {
        fun startRecording(context: Context)
        fun stopRecording(context: Context, vaultUri: Uri)
    }

    val isRecording: StateFlow<Boolean>
    val recordingDurationSeconds: StateFlow<Int>
    val lastRecordingResult: StateFlow<RecordingResult?>
}
```

### PendantService

```kotlin
class PendantService : Service() {
    companion object {
        fun connect(context: Context, address: String)
        fun disconnect(context: Context)
    }

    val connectionState: StateFlow<PendantConnectionState>
    val deviceInfo: StateFlow<PendantDeviceInfo?>
}
```

### SyncService

```kotlin
class SyncService : Service() {
    companion object {
        fun start(context: Context)
        fun stop(context: Context)
    }
}
```
