package com.aria.app.viewmodel

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.aria.app.data.model.AppState
import com.aria.app.data.model.ContactRelationship
import com.aria.app.data.model.PendantRecordingState
import com.aria.app.data.model.PendantState
import com.aria.app.data.model.UpdateInfo
import com.aria.app.data.preferences.PreferencesManager
import com.aria.app.data.repository.CallLogRepository
import com.aria.app.data.repository.ContactRelationshipRepository
import com.aria.app.data.repository.ContactRepository
import com.aria.app.data.repository.MessageRepository
import com.aria.app.data.repository.UpdateRepository
import com.aria.app.data.repository.VaultRepository
import com.aria.app.pendant.PendantConnectionState
import com.aria.app.pendant.PendantConstants
import com.aria.app.pendant.PendantCrypto
import com.aria.app.pendant.PendantRepository
import com.aria.app.pendant.PendantResponse
import com.aria.app.pendant.proto.RecordingState
import com.aria.app.recording.AudioRecordingService
import com.aria.app.recording.RecordingResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val context = application.applicationContext
    private val prefsManager = PreferencesManager(context)
    private val messageRepository = MessageRepository(context.contentResolver)
    private val contactRepository = ContactRepository(context.contentResolver)
    private val contactRelationshipRepository = ContactRelationshipRepository(context)
    private val callLogRepository = CallLogRepository(context.contentResolver)
    private val vaultRepository = VaultRepository(context)
    private val updateRepository = UpdateRepository(context)

    private val _state = MutableStateFlow(AppState())
    val state: StateFlow<AppState> = _state.asStateFlow()

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    // Pendant
    private val pendantRepository = PendantRepository(context)
    private val pendantCrypto = PendantCrypto(context)
    private var pendantObserveJob: Job? = null
    private var pendantScanJob: Job? = null
    private var pendantStatusRefreshJob: Job? = null

    // Recording service connection
    private var recordingService: AudioRecordingService? = null
    private var recordingServiceBound = false
    private var recordingStateJob: Job? = null

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as AudioRecordingService.RecordingBinder
            recordingService = binder.getService()
            recordingServiceBound = true
            observeRecordingState()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            recordingService = null
            recordingServiceBound = false
            recordingStateJob?.cancel()
        }
    }

    init {
        refreshState()

        // Load update server URL
        _state.update { it.copy(updateServerUrl = prefsManager.updateServerUrl) }

        // Load persisted logs from previous session
        val savedLogs = prefsManager.persistedLogs
        if (savedLogs.isNotEmpty()) {
            _state.update { it.copy(logMessages = savedLogs.sorted()) }
        }

        addLog("ARIA initialized")

        // Load cached contacts immediately for instant display
        val cachedContacts = prefsManager.getCachedContacts()
        if (cachedContacts != null && cachedContacts.isNotEmpty()) {
            _state.update { it.copy(contactRelationships = cachedContacts) }
            addLog("Loaded ${cachedContacts.size} contacts from cache")
        }

        // Sync messages and contacts on startup if permissions granted
        // Defer to avoid CPU/IO contention with first-frame rendering
        viewModelScope.launch(Dispatchers.IO) {
            delay(3000)
            val vaultUri = prefsManager.vaultUri
            if (vaultUri != null) {
                if (_state.value.hasSmsPermission) {
                    syncMessagesInternal(vaultUri)
                }
                if (_state.value.hasContactsPermission) {
                    syncContactsInternal(vaultUri)
                }
            }
        }

        // Bind to recording service to observe state
        bindRecordingService()

        // Auto-connect to last known pendant after a brief delay
        prefsManager.lastPendantAddress?.let { savedAddress ->
            viewModelScope.launch(Dispatchers.IO) {
                delay(1500)  // Let app and Bluetooth stack initialize
                tryAutoConnectToPendant(savedAddress)
            }
        }
    }

    /**
     * Attempt to auto-connect to a saved pendant address.
     * Handles scanning first if needed, then connecting.
     */
    private suspend fun tryAutoConnectToPendant(address: String) {
        // Check preconditions
        if (!_state.value.hasBluetoothPermission) {
            addLog("Auto-connect skipped: no Bluetooth permission")
            return
        }
        if (!pendantRepository.isBluetoothEnabled()) {
            addLog("Auto-connect skipped: Bluetooth disabled")
            return
        }
        if (_state.value.pendant.isConnected || _state.value.pendant.isConnecting) {
            return  // Already connected or connecting
        }

        addLog("Auto-connecting to saved pendant: $address")

        // Need to scan first to populate BLE advertisement cache
        _state.update { it.copy(
            pendant = it.pendant.copy(
                connectionState = PendantConnectionState.SCANNING
            )
        ) }

        try {
            // Brief scan to find the device
            var deviceFound = false
            kotlinx.coroutines.withTimeout(8000) {
                pendantRepository.scanForDevices()
                    .catch { e ->
                        if (e !is CancellationException) {
                            android.util.Log.w("MainViewModel", "Auto-connect scan error: ${e.message}")
                        }
                    }
                    .collect { device ->
                        if (device.address == address) {
                            deviceFound = true
                            // Found our device, cancel scan by throwing
                            throw CancellationException("Device found")
                        }
                    }
            }
        } catch (e: CancellationException) {
            // Expected when device found or timeout
        } catch (e: Exception) {
            android.util.Log.w("MainViewModel", "Auto-connect scan failed: ${e.message}")
        }

        // Small delay to let BLE stack settle after scan
        delay(500)

        // Now try to connect
        _state.update { it.copy(
            pendant = it.pendant.copy(
                connectionState = PendantConnectionState.CONNECTING
            )
        ) }

        pendantRepository.connect(address)
            .onSuccess {
                addLog("Auto-connect successful")
                observePendantEvents()
                refreshPendantInfo()
                setEncryptionKeyOnPendant()
                startPendantStatusRefresh()

                _state.update { it.copy(
                    pendant = it.pendant.copy(
                        connectionState = PendantConnectionState.CONNECTED,
                        connectedDeviceAddress = address
                    )
                ) }
            }
            .onFailure { e ->
                addLog("Auto-connect failed: ${e.message}")
                _state.update { it.copy(
                    pendant = it.pendant.copy(
                        connectionState = PendantConnectionState.DISCONNECTED
                    )
                ) }
            }
    }

    private fun bindRecordingService() {
        val intent = Intent(context, AudioRecordingService::class.java)
        context.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    private fun observeRecordingState() {
        recordingStateJob?.cancel()
        recordingStateJob = viewModelScope.launch {
            launch {
                recordingService?.isRecording?.collect { isRecording ->
                    _state.update { it.copy(isRecording = isRecording) }
                }
            }
            launch {
                recordingService?.recordingDurationSeconds?.collect { duration ->
                    _state.update { it.copy(recordingDurationSeconds = duration) }
                }
            }
            launch {
                recordingService?.lastRecordingResult?.collect { result ->
                    when (result) {
                        is RecordingResult.Success -> {
                            _state.update { it.copy(
                                lastRecordingFilename = result.filename,
                                recordingError = null
                            ) }
                            addLog("Recording saved: ${result.filename}")
                        }
                        is RecordingResult.Error -> {
                            _state.update { it.copy(
                                recordingError = result.message,
                                lastRecordingFilename = null
                            ) }
                            addLog("Recording error: ${result.message}")
                        }
                        null -> { /* No result yet */ }
                    }
                }
            }
        }
    }

    fun refreshState() {
        val readSms = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_SMS
        ) == PackageManager.PERMISSION_GRANTED

        val receiveSms = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECEIVE_SMS
        ) == PackageManager.PERMISSION_GRANTED

        val readContacts = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

        val writeContacts = ContextCompat.checkSelfPermission(
            context, Manifest.permission.WRITE_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

        val readCallLog = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_CALL_LOG
        ) == PackageManager.PERMISSION_GRANTED

        val sendSms = ContextCompat.checkSelfPermission(
            context, Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED

        val recordAudio = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        // Bluetooth permissions (Android 12+)
        val bluetoothConnect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true // Not needed on older Android
        }

        val bluetoothScan = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.BLUETOOTH_SCAN
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true // Not needed on older Android
        }

        val vaultUri = prefsManager.vaultUri
        val vaultPath = vaultUri?.let { vaultRepository.getVaultDisplayPath(it) } ?: "No vault selected"

        _state.update { current ->
            current.copy(
                vaultUri = vaultUri,
                vaultDisplayPath = vaultPath,
                hasSmsPermission = readSms,
                hasReceiveSmsPermission = receiveSms,
                hasContactsPermission = readContacts,
                hasWriteContactsPermission = writeContacts,
                hasCallLogPermission = readCallLog,
                hasSendSmsPermission = sendSms,
                hasRecordAudioPermission = recordAudio,
                hasBluetoothConnectPermission = bluetoothConnect,
                hasBluetoothScanPermission = bluetoothScan
            )
        }
    }

    fun setVaultUri(uri: Uri) {
        // Persist permission
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(uri, flags)

        prefsManager.vaultUri = uri

        val displayPath = vaultRepository.getVaultDisplayPath(uri)
        _state.update { it.copy(vaultUri = uri, vaultDisplayPath = displayPath) }
        addLog("Sync folder selected: $displayPath")
    }

    fun syncAll() {
        viewModelScope.launch(Dispatchers.IO) {
            val vaultUri = _state.value.vaultUri
            if (vaultUri == null) {
                addLog("Error: No vault selected")
                return@launch
            }

            // Sync Messages if permission granted
            if (_state.value.hasSmsPermission) {
                syncMessagesInternal(vaultUri)
            } else {
                addLog("Skipping Messages sync - no SMS permission")
            }

            // Sync Contacts if permission granted
            if (_state.value.hasContactsPermission) {
                syncContactsInternal(vaultUri)
            } else {
                addLog("Skipping Contacts sync - no permission")
            }
        }
    }

    private suspend fun syncMessagesInternal(vaultUri: android.net.Uri) {
        addLog("Syncing messages...")

        val syncStartTime = System.currentTimeMillis()
        val lastCheckTimestamp = prefsManager.getLastMessageCheckTimestamp()
        val isFullSync = lastCheckTimestamp == 0L

        // First sync: 30-day window; subsequent: since last successful sync
        val sinceTimestamp = if (isFullSync) {
            syncStartTime - (30L * 24 * 60 * 60 * 1000)
        } else {
            lastCheckTimestamp
        }

        val messages = messageRepository.getMessagesSince(sinceTimestamp)

        if (messages.isEmpty()) {
            addLog("No messages to sync")
            prefsManager.setLastMessageCheckTimestamp(syncStartTime)
            return
        }

        addLog("Found ${messages.size} messages" + if (isFullSync) " (full sync)" else " (incremental)")

        // Build contact lookup map
        val contactLookup = if (_state.value.hasContactsPermission) {
            contactRepository.getAllContacts()
                .flatMap { contact ->
                    contact.phoneNumbers.map { phone ->
                        ContactRepository.normalizePhoneNumber(phone) to contact.displayName
                    }
                }
                .toMap()
        } else {
            emptyMap()
        }

        // Full sync rewrites vault files; incremental appends to existing files
        val result = if (isFullSync) {
            vaultRepository.writeMessagesToVault(vaultUri, messages, contactLookup)
        } else {
            vaultRepository.appendMessagesToVault(vaultUri, messages, contactLookup)
        }

        result
            .onSuccess { count ->
                prefsManager.setLastMessageCheckTimestamp(syncStartTime)
                addLog("Synced $count messages to vault")
            }
            .onFailure { error ->
                addLog("Message sync failed: ${error.message}")
            }
    }

    private suspend fun syncContactsInternal(vaultUri: android.net.Uri) {
        addLog("Syncing contacts...")
        _state.update { it.copy(isContactsLoading = true) }

        val syncStartTime = System.currentTimeMillis()
        val contacts = contactRepository.getAllContacts()

        if (contacts.isEmpty()) {
            addLog("No contacts to sync")
            _state.update { it.copy(isContactsLoading = false) }
            return
        }

        addLog("Found ${contacts.size} contacts")

        var syncedCount = 0
        var skippedCount = 0
        val thirtyDaysAgo = System.currentTimeMillis() - (30L * 24 * 60 * 60 * 1000)
        val allMessages = messageRepository.getMessagesSince(thirtyDaysAgo)

        // Get call logs if permission granted
        val allCalls = if (_state.value.hasCallLogPermission) {
            addLog("Loading call logs...")
            callLogRepository.getAllCalls()
        } else {
            emptyList()
        }
        val callsByPhone = allCalls.groupBy { it.normalizedNumber }

        // Build sets of phones with new activity for incremental contact sync
        val contactSyncTimestamps = prefsManager.getAllContactSyncTimestamps()
        val phonesWithNewMessages = allMessages.map { msg ->
            ContactRepository.normalizePhoneNumber(msg.address)
        }.toSet()
        val phonesWithNewCalls = allCalls.map { it.normalizedNumber }.toSet()

        val existingRelationships = _state.value.contactRelationships
        val relationships = mutableListOf<ContactRelationship>()

        contacts.forEach { contact ->
            // Get normalized phone for message/call lookup
            val normalizedPhone = contact.phoneNumbers.firstOrNull()?.let {
                ContactRepository.normalizePhoneNumber(it)
            } ?: ""

            // Skip contacts with no new activity since last sync — reuse cached relationship
            val lastContactSync = contactSyncTimestamps[normalizedPhone] ?: 0L
            if (lastContactSync > 0L &&
                normalizedPhone !in phonesWithNewMessages &&
                normalizedPhone !in phonesWithNewCalls) {
                val existing = existingRelationships.find { it.contactId == contact.id }
                if (existing != null) {
                    relationships.add(existing)
                    skippedCount++
                    return@forEach
                }
            }

            // Get messages for this contact
            val contactMessages = allMessages.filter { msg ->
                ContactRepository.normalizePhoneNumber(msg.address) == normalizedPhone
            }

            // Get calls for this contact
            val contactCalls = callsByPhone[normalizedPhone] ?: emptyList()

            // Build full relationship with interaction stats (messages + calls)
            val relationship = contactRelationshipRepository.getRelationship(
                contact,
                vaultUri,
                contactMessages,
                contactCalls
            )
            relationships.add(relationship)

            // Save enriched contact to vault
            contactRelationshipRepository.saveRelationship(vaultUri, relationship)
                .onSuccess {
                    syncedCount++
                    prefsManager.setContactSyncTimestamp(normalizedPhone, syncStartTime)
                }
                .onFailure { error ->
                    addLog("Failed to sync ${contact.displayName}: ${error.message}")
                }
        }

        val sortedRelationships = relationships.sortedBy { r -> r.displayName.lowercase() }
        _state.update { it.copy(
            contactRelationships = sortedRelationships,
            isContactsLoading = false
        ) }

        // Save to cache for instant loading on next startup
        prefsManager.saveCachedContacts(sortedRelationships)
        addLog("Synced $syncedCount contacts to vault, $skippedCount unchanged (with ${allCalls.size} calls)")
    }

    fun saveContactRelationship(relationship: ContactRelationship) {
        viewModelScope.launch(Dispatchers.IO) {
            val vaultUri = _state.value.vaultUri ?: return@launch

            // Warn if WRITE_CONTACTS permission not granted
            if (!_state.value.hasWriteContactsPermission) {
                addLog("Note: WRITE_CONTACTS permission not granted - changes will only sync to vault")
            }

            contactRelationshipRepository.saveRelationship(vaultUri, relationship)
                .onSuccess {
                    // Update the relationship in the state
                    _state.update { state ->
                        state.copy(
                            contactRelationships = state.contactRelationships.map {
                                if (it.contactId == relationship.contactId) relationship else it
                            }
                        )
                    }
                    addLog("Saved contact: ${relationship.displayName}")
                }
                .onFailure { error ->
                    addLog("Failed to save contact: ${error.message}")
                }
        }
    }

    fun setUpdateServerUrl(url: String) {
        prefsManager.updateServerUrl = url
        _state.update { it.copy(updateServerUrl = url) }
    }

    fun checkForUpdate() {
        viewModelScope.launch {
            _state.update { it.copy(isCheckingForUpdate = true) }
            addLog("Checking for updates...")

            val manifestUrl = prefsManager.updateServerUrl
            updateRepository.checkForUpdate(manifestUrl)
                .onSuccess { updateInfo ->
                    if (updateInfo != null) {
                        // Check if APK is already cached
                        val cachedApk = updateRepository.getCachedApk(updateInfo)
                        _state.update {
                            it.copy(
                                updateAvailable = updateInfo,
                                cachedApkFile = cachedApk
                            )
                        }

                        if (cachedApk != null) {
                            addLog("Update v${updateInfo.versionName} ready to install (cached)")
                        } else {
                            addLog("Update v${updateInfo.versionName} available, downloading...")
                            // Start background download
                            downloadUpdateInBackground(updateInfo)
                        }
                    } else {
                        addLog("App is up to date")
                    }
                }
                .onFailure { error ->
                    addLog("Update check failed: ${error.message}")
                }

            _state.update { it.copy(isCheckingForUpdate = false) }
        }
    }

    /**
     * Downloads update APK in background without blocking UI.
     */
    private fun downloadUpdateInBackground(updateInfo: UpdateInfo) {
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(isDownloadingUpdate = true, downloadProgress = 0f) }

            updateRepository.downloadApk(updateInfo) { progress ->
                _state.update { it.copy(downloadProgress = progress) }
            }
                .onSuccess { apkFile ->
                    _state.update {
                        it.copy(
                            isDownloadingUpdate = false,
                            downloadProgress = 1f,
                            cachedApkFile = apkFile
                        )
                    }
                    addLog("Update downloaded and ready to install")
                }
                .onFailure { error ->
                    _state.update { it.copy(isDownloadingUpdate = false, downloadProgress = 0f) }
                    addLog("Background download failed: ${error.message}")
                }
        }
    }

    fun downloadAndInstallUpdate() {
        val updateInfo = _state.value.updateAvailable ?: return
        val cachedApk = _state.value.cachedApkFile

        // If already cached, install directly
        if (cachedApk != null && cachedApk.exists()) {
            addLog("Installing cached update...")
            installApk(cachedApk)
            return
        }

        // Otherwise download first
        viewModelScope.launch {
            _state.update { it.copy(isDownloadingUpdate = true, downloadProgress = 0f) }
            addLog("Downloading update...")

            updateRepository.downloadApk(updateInfo) { progress ->
                _state.update { it.copy(downloadProgress = progress) }
            }
                .onSuccess { apkFile ->
                    _state.update {
                        it.copy(
                            isDownloadingUpdate = false,
                            downloadProgress = 0f,
                            cachedApkFile = apkFile
                        )
                    }
                    addLog("Download complete, starting install...")
                    installApk(apkFile)
                }
                .onFailure { error ->
                    _state.update { it.copy(isDownloadingUpdate = false, downloadProgress = 0f) }
                    addLog("Download failed: ${error.message}")
                }
        }
    }

    private fun installApk(apkFile: File) {
        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        context.startActivity(intent)
    }

    private fun addLog(message: String) {
        val timestamp = timeFormat.format(Date())
        _state.update { current ->
            val newLogs = current.logMessages + "[$timestamp] $message"
            // Keep only last 100 log entries
            val trimmedLogs = newLogs.takeLast(100)
            // Persist to survive reboot
            prefsManager.persistedLogs = trimmedLogs
            current.copy(logMessages = trimmedLogs)
        }
    }

    fun clearLogs() {
        prefsManager.persistedLogs = emptyList()
        _state.update { it.copy(logMessages = emptyList()) }
    }

    // Recording functions

    fun startRecording() {
        if (!_state.value.hasRecordAudioPermission) {
            addLog("Cannot record: microphone permission not granted")
            return
        }
        if (_state.value.vaultUri == null) {
            addLog("Cannot record: no vault selected")
            return
        }

        addLog("Starting recording...")
        AudioRecordingService.startRecording(context)
    }

    fun stopRecording() {
        val vaultUri = _state.value.vaultUri
        if (vaultUri == null) {
            addLog("Cannot save recording: no vault selected")
            return
        }

        addLog("Stopping recording...")
        AudioRecordingService.stopRecording(context, vaultUri)
    }

    fun clearRecordingResult() {
        _state.update { it.copy(lastRecordingFilename = null, recordingError = null) }
        recordingService?.clearLastResult()
    }

    // ==================== PENDANT FUNCTIONS ====================

    fun startPendantScan() {
        if (!_state.value.hasBluetoothPermission) {
            addLog("Cannot scan: Bluetooth permission not granted")
            return
        }
        
        // Check Bluetooth is enabled
        if (!pendantRepository.isBluetoothEnabled()) {
            addLog("Cannot scan: Bluetooth is disabled. Please enable Bluetooth.")
            _state.update { it.copy(
                pendant = it.pendant.copy(
                    connectionState = PendantConnectionState.BLUETOOTH_DISABLED
                )
            ) }
            return
        }

        pendantScanJob?.cancel()
        pendantScanJob = viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(
                pendant = it.pendant.copy(
                    isScanning = true,
                    discoveredDevices = emptyList(),
                    connectionState = PendantConnectionState.SCANNING
                )
            ) }

            addLog("Scanning for Pendant devices...")
            android.util.Log.d("MainViewModel", "Starting pendant scan...")

            try {
                pendantRepository.scanForDevices()
                    .catch { e ->
                        // Re-throw cancellation - it's expected when stopping scan
                        if (e is CancellationException) throw e
                        android.util.Log.e("MainViewModel", "Scan error: ${e.message}", e)
                        addLog("Scan error: ${e.message}")
                    }
                    .collect { device ->
                        android.util.Log.d("MainViewModel", "Found device: ${device.name} at ${device.address}")
                        _state.update { state ->
                            val devices = state.pendant.discoveredDevices + device
                            state.copy(pendant = state.pendant.copy(
                                discoveredDevices = devices.distinctBy { it.address }
                            ))
                        }
                    }
            } catch (e: CancellationException) {
                // Expected when scan is cancelled for connection - not an error
                android.util.Log.d("MainViewModel", "Scan cancelled (expected)")
            } catch (e: Exception) {
                android.util.Log.e("MainViewModel", "Scan failed: ${e.message}", e)
                addLog("Scan failed: ${e.message}")
            }

            _state.update { it.copy(
                pendant = it.pendant.copy(
                    isScanning = false,
                    connectionState = PendantConnectionState.DISCONNECTED
                )
            ) }
            addLog("Scan complete: ${_state.value.pendant.discoveredDevices.size} devices found")
        }
    }

    fun connectToPendant(address: String) {
        if (!_state.value.hasBluetoothPermission) {
            addLog("Cannot connect: Bluetooth permission not granted")
            return
        }
        
        // Check Bluetooth is enabled
        if (!pendantRepository.isBluetoothEnabled()) {
            addLog("Cannot connect: Bluetooth is disabled. Please enable Bluetooth.")
            _state.update { it.copy(
                pendant = it.pendant.copy(
                    connectionState = PendantConnectionState.BLUETOOTH_DISABLED
                )
            ) }
            return
        }

        // Stop scanning before connecting - BLE adapter can't do both
        android.util.Log.d("MainViewModel", "Stopping scan before connect to $address...")
        addLog("Stopping scan before connect...")
        
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // Wait for scan to fully stop (not just cancel)
                pendantScanJob?.let { job ->
                    android.util.Log.d("MainViewModel", "Waiting for scan job to complete...")
                    job.cancel()
                    job.join()  // Wait for cancellation to complete
                    android.util.Log.d("MainViewModel", "Scan job completed")
                }
                pendantScanJob = null
                _state.update { it.copy(
                    pendant = it.pendant.copy(isScanning = false)
                ) }
                
                // Brief delay to let BLE stack settle
                kotlinx.coroutines.delay(500)

                _state.update { it.copy(
                    pendant = it.pendant.copy(
                        connectionState = PendantConnectionState.CONNECTING
                    )
                ) }

                addLog("Connecting to $address...")

                pendantRepository.connect(address)
                    .onSuccess {
                        // Save address for auto-reconnect
                        prefsManager.lastPendantAddress = address

                        // Start observing pendant events
                        observePendantEvents()

                        // Get initial device info and status
                        refreshPendantInfo()

                        _state.update { it.copy(
                            pendant = it.pendant.copy(
                                connectionState = PendantConnectionState.CONNECTED,
                                connectedDeviceAddress = address
                            )
                        ) }
                        addLog("Connected to Pendant")

                        // Set encryption key on pendant
                        setEncryptionKeyOnPendant()

                        // Start periodic status refresh
                        startPendantStatusRefresh()
                    }
                    .onFailure { e ->
                        _state.update { it.copy(
                            pendant = it.pendant.copy(
                                connectionState = PendantConnectionState.DISCONNECTED
                            )
                        ) }
                        addLog("Connection failed: ${e.message}")
                    }
            } catch (e: Exception) {
                android.util.Log.e("MainViewModel", "Connect crashed: ${e.message}", e)
                _state.update { it.copy(
                    pendant = it.pendant.copy(
                        connectionState = PendantConnectionState.DISCONNECTED
                    )
                ) }
                addLog("Connection error: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private suspend fun setEncryptionKeyOnPendant() {
        try {
            if (pendantCrypto.hasKeyPair()) {
                pendantCrypto.getPublicKey()?.let { publicKey ->
                    android.util.Log.d("MainViewModel", "Setting encryption key on pendant...")
                    val keyResult = pendantRepository.setEncryptionKey(publicKey)
                    if (keyResult.isSuccess) {
                        android.util.Log.d("MainViewModel", "Encryption key set successfully")
                        addLog("Encryption key set on pendant")
                    } else {
                        android.util.Log.w("MainViewModel", "Failed to set encryption key: ${keyResult.exceptionOrNull()?.message}")
                        addLog("Failed to set encryption key: ${keyResult.exceptionOrNull()?.message}")
                    }
                }
            } else {
                android.util.Log.d("MainViewModel", "No encryption keypair, generating...")
                val publicKey = pendantCrypto.generateKeyPair()
                android.util.Log.d("MainViewModel", "Setting new encryption key on pendant...")
                val keyResult = pendantRepository.setEncryptionKey(publicKey)
                if (keyResult.isSuccess) {
                    android.util.Log.d("MainViewModel", "New encryption key set successfully")
                    addLog("New encryption key set on pendant")
                } else {
                    android.util.Log.w("MainViewModel", "Failed to set encryption key: ${keyResult.exceptionOrNull()?.message}")
                    addLog("Failed to set encryption key: ${keyResult.exceptionOrNull()?.message}")
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("MainViewModel", "Error setting encryption key", e)
            addLog("Error setting encryption key: ${e.message}")
        }
    }

    fun disconnectFromPendant() {
        viewModelScope.launch(Dispatchers.IO) {
            stopPendantStatusRefresh()
            pendantObserveJob?.cancel()
            pendantObserveJob = null

            pendantRepository.disconnect()

            _state.update { it.copy(
                pendant = PendantState() // Reset to default state
            ) }
            addLog("Disconnected from Pendant")
        }
    }

    private fun observePendantEvents() {
        pendantObserveJob?.cancel()
        pendantObserveJob = viewModelScope.launch(Dispatchers.IO) {
            // Observe connection state
            launch {
                pendantRepository.connectionState.collect { state ->
                    _state.update { it.copy(
                        pendant = it.pendant.copy(connectionState = state)
                    ) }
                    // Stop status refresh if disconnected
                    if (state == PendantConnectionState.DISCONNECTED ||
                        state == PendantConnectionState.CONNECTION_FAILED) {
                        stopPendantStatusRefresh()
                    }
                }
            }

            // Observe battery updates
            launch {
                pendantRepository.batteryUpdates.collect { battery ->
                    _state.update { it.copy(
                        pendant = it.pendant.copy(
                            batteryLevel = battery.soc,
                            isCharging = battery.state == com.aria.app.pendant.proto.BatteryState.BATTERY_STATE_CHARGING
                        )
                    ) }
                }
            }

            // Observe status updates
            launch {
                pendantRepository.statusUpdates.collect { status ->
                    val recordingState = when (status.recordingStatus?.recordingState) {
                        RecordingState.RECORDING_STATE_RECORDING -> PendantRecordingState.RECORDING
                        RecordingState.RECORDING_STATE_LISTENING -> PendantRecordingState.LISTENING
                        else -> PendantRecordingState.IDLE
                    }

                    // Calculate storage - prefer totalCapturePages if available, otherwise use page range
                    val storageState = status.storageState
                    val storedPages = if (storageState != null) {
                        val oldest = storageState.oldestFlashPage
                        val newest = storageState.newestFlashPage
                        if (newest >= oldest) newest - oldest + 1 else 0
                    } else 0

                    val storagePercent = if (storageState != null && storageState.totalCapturePages > 0) {
                        ((storageState.totalCapturePages - storageState.freeCapturePages) * 100 /
                            storageState.totalCapturePages)
                    } else 0

                    _state.update { current ->
                        current.copy(
                            pendant = current.pendant.copy(
                                recordingState = recordingState,
                                storageUsedPercent = storagePercent,
                                storedPages = storedPages,
                                // Preserve existing settings if status doesn't include them (proto3 default is 0)
                                ledBrightness = if (status.ledBrightness > 0) status.ledBrightness else current.pendant.ledBrightness,
                                vadThreshold = status.vadThreshold?.threshold?.takeIf { it > 0f } ?: current.pendant.vadThreshold,
                                wifiConnected = status.wifiStatus?.connected ?: false,
                                wifiSsid = status.wifiStatus?.ssid
                            )
                        )
                    }
                }
            }

            // Observe button events
            launch {
                pendantRepository.buttonEvents.collect { pressed ->
                    if (pressed) {
                        _state.update { it.copy(
                            pendant = it.pendant.copy(
                                lastButtonPressTime = System.currentTimeMillis()
                            )
                        ) }
                        addLog("Pendant button pressed")
                    }
                }
            }
        }
    }

    private fun refreshPendantInfo() {
        viewModelScope.launch(Dispatchers.IO) {
            // Get device info
            pendantRepository.getDeviceInfo()
                .onSuccess { info ->
                    prefsManager.lastPendantName = info.deviceName
                    _state.update { it.copy(
                        pendant = it.pendant.copy(
                            deviceName = info.deviceName,
                            firmwareVersion = info.firmwareVersion,
                            hardwareVersion = info.hardwareVersion,
                            serialNumber = info.serialNumber
                        )
                    ) }
                }
                .onFailure { e ->
                    addLog("Failed to get device info: ${e.message}")
                }

            // Get device status
            pendantRepository.getDeviceStatus()
                .onSuccess { status ->
                    val recordingState = when (status.recordingStatus?.recordingState) {
                        RecordingState.RECORDING_STATE_RECORDING -> PendantRecordingState.RECORDING
                        RecordingState.RECORDING_STATE_LISTENING -> PendantRecordingState.LISTENING
                        else -> PendantRecordingState.IDLE
                    }

                    // Calculate storage - prefer totalCapturePages if available, otherwise use page range
                    val storageState = status.storageState
                    val storedPages = if (storageState != null) {
                        val oldest = storageState.oldestFlashPage
                        val newest = storageState.newestFlashPage
                        if (newest >= oldest) newest - oldest + 1 else 0
                    } else 0

                    val storagePercent = if (storageState != null && storageState.totalCapturePages > 0) {
                        ((storageState.totalCapturePages - storageState.freeCapturePages) * 100 /
                            storageState.totalCapturePages)
                    } else 0

                    _state.update { current ->
                        current.copy(
                            pendant = current.pendant.copy(
                                recordingState = recordingState,
                                storageUsedPercent = storagePercent,
                                storedPages = storedPages,
                                // Preserve existing settings if status doesn't include them (proto3 default is 0)
                                ledBrightness = if (status.ledBrightness > 0) status.ledBrightness else current.pendant.ledBrightness,
                                vadThreshold = status.vadThreshold?.threshold?.takeIf { it > 0f } ?: current.pendant.vadThreshold,
                                wifiConnected = status.wifiStatus?.connected ?: false,
                                wifiSsid = status.wifiStatus?.ssid,
                                batteryLevel = status.batteryStatus?.soc
                            )
                        )
                    }
                }
                .onFailure { e ->
                    addLog("Failed to get device status: ${e.message}")
                }
        }
    }

    fun downloadPendantAudio() {
        val vaultUri = _state.value.vaultUri
        if (vaultUri == null) {
            addLog("Cannot download: No vault selected")
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(
                pendant = it.pendant.copy(
                    isDownloading = true,
                    downloadProgress = 0f,
                    downloadError = null
                )
            ) }

            addLog("Downloading audio from Pendant...")

            val expectedPages = _state.value.pendant.storedPages
            pendantRepository.downloadAudio(expectedPages = expectedPages) { progress ->
                _state.update { it.copy(
                    pendant = it.pendant.copy(downloadProgress = progress)
                ) }
            }
                .onSuccess { result ->
                    if (result.opusData.isEmpty() && result.pcmData.isEmpty()) {
                        _state.update { it.copy(
                            pendant = it.pendant.copy(
                                isDownloading = false,
                                downloadError = "No audio data on device"
                            )
                        ) }
                        addLog("No audio data on device")
                        return@onSuccess
                    }

                    // Save to vault
                    val timestamp = if (result.startTimestamp > 1577836800000L) {
                        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(result.startTimestamp))
                    } else {
                        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    }
                    val filename = "pendant_$timestamp.opus"

                    try {
                        // Create ARIA/Recordings/Pendant folder hierarchy
                        val vaultDoc = DocumentFile.fromTreeUri(context, vaultUri)
                        val ariaDir = vaultDoc?.findFile("ARIA")
                            ?: vaultDoc?.createDirectory("ARIA")
                            ?: throw Exception("Cannot create ARIA directory")
                        val recordingsDir = ariaDir.findFile("Recordings")
                            ?: ariaDir.createDirectory("Recordings")
                            ?: throw Exception("Cannot create Recordings directory")
                        val pendantFolder = recordingsDir.findFile("Pendant")
                            ?: recordingsDir.createDirectory("Pendant")
                            ?: throw Exception("Cannot create Pendant directory")

                        // Save opus file
                        val opusFile = pendantFolder.createFile("audio/opus", filename)
                        if (opusFile != null) {
                            context.contentResolver.openOutputStream(opusFile.uri)?.use { out ->
                                out.write(result.opusData)
                            }

                            _state.update { it.copy(
                                pendant = it.pendant.copy(
                                    isDownloading = false,
                                    downloadProgress = 1f,
                                    lastDownloadedFilename = filename
                                )
                            ) }
                            addLog("Saved: ARIA/Recordings/Pendant/$filename (${result.opusData.size} bytes, ${result.pageCount} pages)")
                        } else {
                            throw Exception("Failed to create file")
                        }
                    } catch (e: Exception) {
                        _state.update { it.copy(
                            pendant = it.pendant.copy(
                                isDownloading = false,
                                downloadError = e.message
                            )
                        ) }
                        addLog("Save failed: ${e.message}")
                    }
                }
                .onFailure { e ->
                    _state.update { it.copy(
                        pendant = it.pendant.copy(
                            isDownloading = false,
                            downloadError = e.message
                        )
                    ) }
                    addLog("Download failed: ${e.message}")
                }
        }
    }

    fun startPendantRecording() {
        viewModelScope.launch(Dispatchers.IO) {
            pendantRepository.startRecording()
                .onSuccess {
                    addLog("Pendant recording started")
                    // Refresh status to update recording state
                    refreshPendantInfo()
                }
                .onFailure { e ->
                    addLog("Failed to start recording: ${e.message}")
                }
        }
    }

    fun stopPendantRecording() {
        viewModelScope.launch(Dispatchers.IO) {
            pendantRepository.stopRecording()
                .onSuccess {
                    addLog("Pendant recording stopped")
                    // Refresh status to update recording state
                    refreshPendantInfo()
                }
                .onFailure { e ->
                    addLog("Failed to stop recording: ${e.message}")
                }
        }
    }

    fun clearPendantStorage() {
        viewModelScope.launch(Dispatchers.IO) {
            pendantRepository.clearStorage()
                .onSuccess {
                    addLog("Pendant storage cleared")
                    refreshPendantInfo()
                }
                .onFailure { e ->
                    addLog("Failed to clear storage: ${e.message}")
                }
        }
    }

    fun setPendantLedBrightness(brightness: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            pendantRepository.setLedBrightness(brightness)
                .onSuccess {
                    _state.update { it.copy(
                        pendant = it.pendant.copy(ledBrightness = brightness)
                    ) }
                    addLog("LED brightness set to $brightness%")
                }
                .onFailure { e ->
                    addLog("Failed to set brightness: ${e.message}")
                }
        }
    }

    fun setPendantVadThreshold(threshold: Float) {
        viewModelScope.launch(Dispatchers.IO) {
            pendantRepository.setVadThreshold(threshold)
                .onSuccess {
                    _state.update { it.copy(
                        pendant = it.pendant.copy(vadThreshold = threshold)
                    ) }
                    addLog("VAD threshold set to $threshold")
                }
                .onFailure { e ->
                    addLog("Failed to set VAD threshold: ${e.message}")
                }
        }
    }

    fun addPendantWifiCredentials(ssid: String, password: String) {
        viewModelScope.launch(Dispatchers.IO) {
            pendantRepository.addWifiCredentials(ssid, password)
                .onSuccess {
                    addLog("WiFi credentials added for '$ssid'")
                }
                .onFailure { e ->
                    addLog("Failed to add WiFi: ${e.message}")
                }
        }
    }

    fun connectPendantToWifi(ssid: String) {
        viewModelScope.launch(Dispatchers.IO) {
            pendantRepository.connectToWifi(ssid)
                .onSuccess {
                    addLog("Connecting to WiFi '$ssid'...")
                    refreshPendantInfo()
                }
                .onFailure { e ->
                    addLog("Failed to connect to WiFi: ${e.message}")
                }
        }
    }

    fun disconnectPendantWifi() {
        viewModelScope.launch(Dispatchers.IO) {
            pendantRepository.disconnectWifi()
                .onSuccess {
                    addLog("Disconnected from WiFi")
                    refreshPendantInfo()
                }
                .onFailure { e ->
                    addLog("Failed to disconnect WiFi: ${e.message}")
                }
        }
    }

    fun clearPendantDownloadResult() {
        _state.update { it.copy(
            pendant = it.pendant.copy(
                lastDownloadedFilename = null,
                downloadError = null
            )
        ) }
    }

    /**
     * Auto-connect to last known Pendant if available.
     */
    fun autoConnectToPendant() {
        val lastAddress = prefsManager.lastPendantAddress ?: return
        if (!_state.value.hasBluetoothPermission) return
        if (!pendantRepository.isBluetoothEnabled()) return
        if (_state.value.pendant.isConnected || _state.value.pendant.isConnecting) return

        addLog("Auto-connecting to Pendant...")
        connectToPendant(lastAddress)
    }

    /**
     * Start periodic status refresh while connected.
     * Polls device status every STATUS_REFRESH_INTERVAL_MS (1 minute).
     */
    private fun startPendantStatusRefresh() {
        pendantStatusRefreshJob?.cancel()
        pendantStatusRefreshJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(PendantConstants.STATUS_REFRESH_INTERVAL_MS)
                if (pendantRepository.connectionState.value == PendantConnectionState.CONNECTED) {
                    refreshPendantStatusOnly()
                } else {
                    // No longer connected, stop refresh
                    break
                }
            }
        }
        android.util.Log.d("MainViewModel", "Started pendant status refresh (every ${PendantConstants.STATUS_REFRESH_INTERVAL_MS / 1000}s)")
    }

    /**
     * Stop periodic status refresh.
     */
    private fun stopPendantStatusRefresh() {
        pendantStatusRefreshJob?.cancel()
        pendantStatusRefreshJob = null
        android.util.Log.d("MainViewModel", "Stopped pendant status refresh")
    }

    /**
     * Refresh only status data (battery, recording state, storage) without device info.
     * Used for periodic updates to minimize BLE traffic.
     */
    private suspend fun refreshPendantStatusOnly() {
        pendantRepository.getDeviceStatus()
            .onSuccess { status ->
                val recordingState = when (status.recordingStatus?.recordingState) {
                    RecordingState.RECORDING_STATE_RECORDING -> PendantRecordingState.RECORDING
                    RecordingState.RECORDING_STATE_LISTENING -> PendantRecordingState.LISTENING
                    else -> PendantRecordingState.IDLE
                }

                val storageState = status.storageState
                val storedPages = if (storageState != null) {
                    val oldest = storageState.oldestFlashPage
                    val newest = storageState.newestFlashPage
                    if (newest >= oldest) newest - oldest + 1 else 0
                } else 0

                val storagePercent = if (storageState != null && storageState.totalCapturePages > 0) {
                    ((storageState.totalCapturePages - storageState.freeCapturePages) * 100 /
                        storageState.totalCapturePages)
                } else 0

                _state.update { current ->
                    current.copy(
                        pendant = current.pendant.copy(
                            recordingState = recordingState,
                            storageUsedPercent = storagePercent,
                            storedPages = storedPages,
                            batteryLevel = status.batteryStatus?.soc ?: current.pendant.batteryLevel,
                            isCharging = status.batteryStatus?.state == com.aria.app.pendant.proto.BatteryState.BATTERY_STATE_CHARGING,
                            wifiConnected = status.wifiStatus?.connected ?: false,
                            wifiSsid = status.wifiStatus?.ssid
                        )
                    )
                }
                android.util.Log.v("MainViewModel", "Pendant status refreshed: battery=${status.batteryStatus?.soc}%, pages=$storedPages")
            }
            .onFailure { e ->
                android.util.Log.w("MainViewModel", "Status refresh failed: ${e.message}")
            }
    }

    override fun onCleared() {
        super.onCleared()
        if (recordingServiceBound) {
            context.unbindService(serviceConnection)
            recordingServiceBound = false
        }
        recordingStateJob?.cancel()
        pendantObserveJob?.cancel()
        pendantStatusRefreshJob?.cancel()
    }
}
