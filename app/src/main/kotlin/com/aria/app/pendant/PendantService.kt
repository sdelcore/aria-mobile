package com.aria.app.pendant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.aria.app.MainActivity
import com.aria.app.data.preferences.PreferencesManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/**
 * Foreground service for Limitless Pendant BLE communication.
 * 
 * Responsibilities:
 * 1. Maintains BLE connection in background
 * 2. Auto-reconnects to saved pendant
 * 3. Syncs on connect, every 60 min, and on demand
 * 4. Shows notification with connection status
 */
class PendantService : Service() {

    companion object {
        private const val TAG = "PendantService"

        const val ACTION_CONNECT = "com.aria.app.pendant.CONNECT"
        const val ACTION_DISCONNECT = "com.aria.app.pendant.DISCONNECT"
        const val ACTION_SYNC = "com.aria.app.pendant.SYNC"
        const val ACTION_SCAN = "com.aria.app.pendant.SCAN"
        const val ACTION_STOP = "com.aria.app.pendant.STOP"
        const val EXTRA_ADDRESS = "address"

        /**
         * Start service and connect to a specific pendant.
         */
        fun connect(context: Context, address: String) {
            val intent = Intent(context, PendantService::class.java).apply {
                action = ACTION_CONNECT
                putExtra(EXTRA_ADDRESS, address)
            }
            startServiceCompat(context, intent)
        }

        /**
         * Disconnect from current pendant.
         */
        fun disconnect(context: Context) {
            val intent = Intent(context, PendantService::class.java).apply {
                action = ACTION_DISCONNECT
            }
            context.startService(intent)
        }

        /**
         * Trigger manual sync with connected pendant.
         */
        fun sync(context: Context) {
            val intent = Intent(context, PendantService::class.java).apply {
                action = ACTION_SYNC
            }
            context.startService(intent)
        }

        /**
         * Start scanning for pendants.
         */
        fun scan(context: Context) {
            val intent = Intent(context, PendantService::class.java).apply {
                action = ACTION_SCAN
            }
            startServiceCompat(context, intent)
        }

        /**
         * Stop the service entirely.
         */
        fun stop(context: Context) {
            val intent = Intent(context, PendantService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        private fun startServiceCompat(context: Context, intent: Intent) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private val binder = PendantBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var prefsManager: PreferencesManager
    private lateinit var protocol: PendantProtocol
    private lateinit var crypto: PendantCrypto
    private lateinit var repository: PendantRepository
    private lateinit var syncManager: PendantSyncManager

    private var syncJob: Job? = null
    private var autoSyncJob: Job? = null
    private var statusObserveJob: Job? = null

    // Exposed state
    private val _status = MutableStateFlow(createInitialStatus())
    val status: StateFlow<PendantStatus> = _status.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<PendantDeviceInfo>>(emptyList())
    val discoveredDevices: StateFlow<List<PendantDeviceInfo>> = _discoveredDevices.asStateFlow()

    // Sync progress passthrough
    val syncProgress: StateFlow<SyncProgress?> get() = syncManager.syncProgress

    // Last sync result passthrough
    val lastSyncResult: StateFlow<SyncResult?> get() = syncManager.lastSyncResult

    inner class PendantBinder : Binder() {
        fun getService(): PendantService = this@PendantService
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Service created")

        prefsManager = PreferencesManager(applicationContext)
        protocol = PendantProtocol()
        crypto = PendantCrypto(applicationContext)
        repository = PendantRepository(applicationContext)
        syncManager = PendantSyncManager(applicationContext, repository, protocol, crypto)

        createNotificationChannel()
        observeConnectionState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand: action=${intent?.action}")

        // Start foreground immediately for any action that requires it
        when (intent?.action) {
            ACTION_CONNECT, ACTION_SCAN -> {
                startForegroundWithNotification()
            }
        }

        when (intent?.action) {
            ACTION_CONNECT -> {
                val address = intent.getStringExtra(EXTRA_ADDRESS)
                if (address != null) {
                    handleConnect(address)
                } else {
                    // Try to reconnect to saved pendant
                    val savedAddress = prefsManager.lastPendantAddress
                    if (savedAddress != null) {
                        handleConnect(savedAddress)
                    } else {
                        Log.w(TAG, "No address provided and no saved pendant")
                    }
                }
            }
            ACTION_DISCONNECT -> handleDisconnect()
            ACTION_SYNC -> handleSync()
            ACTION_SCAN -> handleScan()
            ACTION_STOP -> {
                handleDisconnect()
                stopSelf()
                return START_NOT_STICKY
            }
            null -> {
                // Service restarted by system - try to reconnect to saved pendant
                val savedAddress = prefsManager.lastPendantAddress
                if (savedAddress != null) {
                    startForegroundWithNotification()
                    handleConnect(savedAddress)
                } else {
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        Log.d(TAG, "Service destroyed")
        stopAutoSync()
        syncJob?.cancel()
        statusObserveJob?.cancel()
        serviceScope.launch {
            repository.disconnect()
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startForegroundWithNotification() {
        val notification = createNotification(_status.value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                PendantConstants.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(PendantConstants.NOTIFICATION_ID, notification)
        }
    }

    private fun handleConnect(address: String) {
        Log.d(TAG, "Connecting to pendant: $address")

        serviceScope.launch {
            _status.value = _status.value.copy(
                connectionState = PendantConnectionState.CONNECTING
            )
            updateNotification(_status.value)

            val result = repository.connect(address)

            if (result.isSuccess) {
                Log.d(TAG, "Connected to pendant")

                // Save address for auto-reconnect
                prefsManager.lastPendantAddress = address

                // Get device info
                val deviceInfo = repository.getDeviceInfo().getOrNull()
                val pendantInfo = deviceInfo?.let { info ->
                    prefsManager.lastPendantName = info.deviceName
                    PendantDeviceInfo(
                        address = address,
                        name = info.deviceName,
                        serialNumber = info.serialNumber,
                        firmwareVersion = info.firmwareVersion,
                        hardwareVersion = info.hardwareVersion
                    )
                }

                // Get initial status
                val deviceStatus = repository.getDeviceStatus().getOrNull()

                _status.value = _status.value.copy(
                    connectionState = PendantConnectionState.CONNECTED,
                    device = pendantInfo,
                    batteryPercent = deviceStatus?.batteryStatus?.soc,
                    isCharging = deviceStatus?.batteryStatus?.state == 
                        com.aria.app.pendant.proto.BatteryState.BATTERY_STATE_CHARGING,
                    pendingPages = calculatePendingPages(deviceStatus?.storageState),
                    hasEncryptionKey = crypto.hasKeyPair()
                )
                updateNotification(_status.value)

                // Sync time
                repository.syncTime()

                // Set encryption key on pendant so recordings are encrypted with our key
                if (crypto.hasKeyPair()) {
                    crypto.getPublicKey()?.let { publicKey ->
                        Log.d(TAG, "Setting encryption key on pendant...")
                        val keyResult = repository.setEncryptionKey(publicKey)
                        if (keyResult.isSuccess) {
                            Log.d(TAG, "Encryption key set successfully")
                        } else {
                            Log.w(TAG, "Failed to set encryption key: ${keyResult.exceptionOrNull()?.message}")
                        }
                    }
                } else {
                    // Generate keypair if we don't have one
                    Log.d(TAG, "No encryption keypair, generating...")
                    val publicKey = crypto.generateKeyPair()
                    Log.d(TAG, "Setting new encryption key on pendant...")
                    val keyResult = repository.setEncryptionKey(publicKey)
                    if (keyResult.isSuccess) {
                        Log.d(TAG, "New encryption key set successfully")
                    } else {
                        Log.w(TAG, "Failed to set encryption key: ${keyResult.exceptionOrNull()?.message}")
                    }
                }

                // Start auto-sync
                startAutoSync()

                // Do initial sync if there's pending data
                if (_status.value.pendingPages > 0) {
                    handleSync()
                }
            } else {
                Log.e(TAG, "Connection failed: ${result.exceptionOrNull()?.message}")
                _status.value = _status.value.copy(
                    connectionState = PendantConnectionState.CONNECTION_FAILED
                )
                updateNotification(_status.value)

                // Schedule reconnect attempt
                scheduleReconnect(address)
            }
        }
    }

    private fun handleDisconnect() {
        Log.d(TAG, "Disconnecting from pendant")
        stopAutoSync()
        syncJob?.cancel()

        serviceScope.launch {
            repository.disconnect()
            _status.value = createInitialStatus()
            updateNotification(_status.value)
        }
    }

    private fun handleSync() {
        if (syncJob?.isActive == true) {
            Log.d(TAG, "Sync already in progress")
            return
        }

        if (_status.value.connectionState != PendantConnectionState.CONNECTED) {
            Log.w(TAG, "Cannot sync: not connected")
            return
        }

        val vaultUri = prefsManager.vaultUri
        if (vaultUri == null) {
            Log.w(TAG, "Cannot sync: no vault configured")
            return
        }

        Log.d(TAG, "Starting pendant sync...")

        _status.value = _status.value.copy(
            connectionState = PendantConnectionState.SYNCING
        )
        updateNotification(_status.value)

        syncJob = serviceScope.launch {
            try {
                val result = syncManager.sync(vaultUri)

                result.onSuccess { syncResult ->
                    Log.d(TAG, "Sync complete: ${syncResult.recordingsSaved} recordings saved")
                    _status.value = _status.value.copy(
                        connectionState = PendantConnectionState.CONNECTED,
                        pendingPages = 0,
                        lastSyncTimestamp = System.currentTimeMillis()
                    )
                }.onFailure { error ->
                    Log.e(TAG, "Sync failed: ${error.message}")
                    _status.value = _status.value.copy(
                        connectionState = PendantConnectionState.CONNECTED
                    )
                }

                updateNotification(_status.value)
            } catch (e: CancellationException) {
                Log.d(TAG, "Sync cancelled")
                _status.value = _status.value.copy(
                    connectionState = PendantConnectionState.CONNECTED
                )
                updateNotification(_status.value)
            }
        }
    }

    private fun handleScan() {
        Log.d(TAG, "Starting pendant scan...")
        _discoveredDevices.value = emptyList()

        serviceScope.launch {
            try {
                repository.scanForDevices().collect { device ->
                    val deviceInfo = PendantDeviceInfo(
                        address = device.address,
                        name = device.name,
                        serialNumber = null,
                        firmwareVersion = null,
                        hardwareVersion = null
                    )
                    _discoveredDevices.value = _discoveredDevices.value + deviceInfo
                }
            } catch (e: Exception) {
                Log.e(TAG, "Scan failed: ${e.message}")
            }
        }
    }

    private fun startAutoSync() {
        stopAutoSync()

        autoSyncJob = serviceScope.launch {
            while (isActive) {
                delay(PendantConstants.SYNC_INTERVAL_MS)

                if (_status.value.isConnected && syncJob?.isActive != true) {
                    // Check if there's pending data
                    val status = repository.getDeviceStatus().getOrNull()
                    val pendingPages = calculatePendingPages(status?.storageState)

                    if (pendingPages > 0) {
                        Log.d(TAG, "Auto-sync: $pendingPages pages pending")
                        handleSync()
                    }
                }
            }
        }
    }

    private fun stopAutoSync() {
        autoSyncJob?.cancel()
        autoSyncJob = null
    }

    private fun scheduleReconnect(address: String) {
        serviceScope.launch {
            delay(PendantConstants.RECONNECT_DELAY_MS)

            if (_status.value.connectionState == PendantConnectionState.CONNECTION_FAILED ||
                _status.value.connectionState == PendantConnectionState.DISCONNECTED
            ) {
                Log.d(TAG, "Attempting reconnect...")
                handleConnect(address)
            }
        }
    }

    private fun observeConnectionState() {
        statusObserveJob = serviceScope.launch {
            repository.connectionState.collect { state ->
                val currentStatus = _status.value
                if (currentStatus.connectionState != state) {
                    _status.value = currentStatus.copy(connectionState = state)
                    updateNotification(_status.value)

                    // Handle disconnection
                    if (state == PendantConnectionState.DISCONNECTED && 
                        currentStatus.connectionState == PendantConnectionState.CONNECTED
                    ) {
                        Log.d(TAG, "Lost connection, will attempt reconnect")
                        stopAutoSync()
                        prefsManager.lastPendantAddress?.let { address ->
                            scheduleReconnect(address)
                        }
                    }
                }
            }
        }

        // Also observe battery updates
        serviceScope.launch {
            repository.batteryUpdates.collect { battery ->
                _status.value = _status.value.copy(
                    batteryPercent = battery.soc,
                    isCharging = battery.state == 
                        com.aria.app.pendant.proto.BatteryState.BATTERY_STATE_CHARGING
                )
                updateNotification(_status.value)
            }
        }
    }

    private fun calculatePendingPages(storageState: com.aria.app.pendant.proto.StorageState?): Int {
        if (storageState == null) return 0
        val oldest = storageState.oldestFlashPage
        val newest = storageState.newestFlashPage
        return if (newest >= oldest) newest - oldest + 1 else 0
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                PendantConstants.NOTIFICATION_CHANNEL_ID,
                "Pendant Connection",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows Limitless Pendant connection status"
                setShowBadge(false)
            }
            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun createNotification(status: PendantStatus): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val (title, text) = when (status.connectionState) {
            PendantConnectionState.DISCONNECTED -> "Pendant" to "Disconnected"
            PendantConnectionState.SCANNING -> "Pendant" to "Scanning..."
            PendantConnectionState.CONNECTING -> "Pendant" to "Connecting..."
            PendantConnectionState.BONDING -> "Pendant" to "Pairing..."
            PendantConnectionState.DISCOVERING_SERVICES -> "Pendant" to "Discovering..."
            PendantConnectionState.CONNECTED -> {
                val deviceName = status.device?.name ?: "Pendant"
                val batteryText = status.batteryPercent?.let { " - ${it}%" } ?: ""
                val chargingText = if (status.isCharging) " (charging)" else ""
                deviceName to "Connected$batteryText$chargingText"
            }
            PendantConnectionState.SYNCING -> {
                val deviceName = status.device?.name ?: "Pendant"
                val progress = status.syncProgress
                val progressText = if (progress != null) {
                    " ${progress.currentPage}/${progress.totalPages}"
                } else ""
                deviceName to "Syncing$progressText..."
            }
            PendantConnectionState.DISCONNECTING -> "Pendant" to "Disconnecting..."
            PendantConnectionState.CONNECTION_FAILED -> "Pendant" to "Connection failed"
            PendantConnectionState.BLUETOOTH_DISABLED -> "Pendant" to "Bluetooth disabled"
            PendantConnectionState.PERMISSION_DENIED -> "Pendant" to "Permission denied"
        }

        val builder = NotificationCompat.Builder(this, PendantConstants.NOTIFICATION_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .setContentIntent(pendingIntent)

        // Add disconnect action if connected
        if (status.isConnected || status.isSyncing) {
            val disconnectIntent = Intent(this, PendantService::class.java).apply {
                action = ACTION_DISCONNECT
            }
            val disconnectPendingIntent = PendingIntent.getService(
                this,
                1,
                disconnectIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Disconnect",
                disconnectPendingIntent
            )

            // Add sync action if connected (not syncing)
            if (status.isConnected && !status.isSyncing) {
                val syncIntent = Intent(this, PendantService::class.java).apply {
                    action = ACTION_SYNC
                }
                val syncPendingIntent = PendingIntent.getService(
                    this,
                    2,
                    syncIntent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.addAction(
                    android.R.drawable.stat_notify_sync,
                    "Sync",
                    syncPendingIntent
                )
            }
        }

        return builder.build()
    }

    private fun updateNotification(status: PendantStatus) {
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(PendantConstants.NOTIFICATION_ID, createNotification(status))
    }

    private fun createInitialStatus(): PendantStatus {
        return PendantStatus(
            connectionState = PendantConnectionState.DISCONNECTED,
            device = null,
            batteryPercent = null,
            isCharging = false,
            syncProgress = null,
            pendingPages = 0,
            lastSyncTimestamp = null,
            hasEncryptionKey = false
        )
    }
}
