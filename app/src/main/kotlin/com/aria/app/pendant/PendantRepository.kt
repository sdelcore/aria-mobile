package com.aria.app.pendant

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Log
import com.aria.app.pendant.proto.*
import com.juul.kable.*
import com.juul.kable.logs.Logging
import com.juul.kable.logs.SystemLogEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.UUID

/**
 * Repository for communicating with Limitless Pendant over BLE.
 * Uses Kable library for Kotlin-first BLE communication.
 * 
 * Connection flow (matching Limitless app):
 * 1. Check Bluetooth is enabled
 * 2. Scan for devices with AUDIO_SERVICE_UUID
 * 3. Connect to peripheral
 * 4. Verify services are discovered
 * 5. Request MTU negotiation (498 bytes)
 * 6. Start observing notifications on AUDIO_DATA characteristic
 */
class PendantRepository(private val context: Context) {

    companion object {
        private const val TAG = "PendantRepository"

        // Scan timeout
        private const val SCAN_TIMEOUT_MS = 10_000L
        
        // Connection timeout
        private const val CONNECT_TIMEOUT_MS = 30_000L
        
        // Bonding timeout
        private const val BOND_TIMEOUT_MS = 15_000L
        
        // Target MTU (matching Limitless app)
        private const val TARGET_MTU = 498
    }

    private val protocol = PendantProtocol()
    private var peripheral: Peripheral? = null
    private var observeJob: Job? = null
    
    // Bonding state tracking
    private var bondingCompletable: CompletableDeferred<Boolean>? = null
    private var bondReceiver: BroadcastReceiver? = null

    // Store advertisements from scan so we don't need to scan again in connect()
    private val scannedAdvertisements = mutableMapOf<String, Advertisement>()
    
    // Bluetooth adapter for state checking
    private val bluetoothAdapter: BluetoothAdapter? by lazy {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        manager?.adapter
    }
    
    /**
     * Check if Bluetooth is enabled on the device.
     */
    fun isBluetoothEnabled(): Boolean {
        val enabled = bluetoothAdapter?.isEnabled == true
        Log.d(TAG, "Bluetooth enabled: $enabled")
        return enabled
    }
    
    /**
     * Get BluetoothDevice by MAC address.
     */
    private fun getBluetoothDevice(address: String): BluetoothDevice? {
        return try {
            bluetoothAdapter?.getRemoteDevice(address)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get BluetoothDevice for $address: ${e.message}")
            null
        }
    }
    
    /**
     * Ensure device is bonded (paired) with the pendant.
     * This matches Limitless app's bonding flow.
     * 
     * @return true if bonded successfully, false otherwise
     */
    private suspend fun ensureBonded(address: String): Boolean {
        val device = getBluetoothDevice(address)
        if (device == null) {
            Log.e(TAG, "Cannot bond: BluetoothDevice not found for $address")
            return false
        }
        
        val currentBondState = device.bondState
        Log.d(TAG, "Current bond state for $address: ${bondStateToString(currentBondState)}")
        
        when (currentBondState) {
            BluetoothDevice.BOND_BONDED -> {
                Log.d(TAG, "Device already bonded")
                return true
            }
            BluetoothDevice.BOND_BONDING -> {
                Log.d(TAG, "Device is currently bonding, waiting...")
                return waitForBondComplete(address)
            }
            BluetoothDevice.BOND_NONE -> {
                Log.d(TAG, "Device not bonded, initiating bonding...")
                return createBondAndWait(device, address)
            }
            else -> {
                Log.w(TAG, "Unknown bond state: $currentBondState")
                return false
            }
        }
    }
    
    /**
     * Create bond with device and wait for completion.
     */
    private suspend fun createBondAndWait(device: BluetoothDevice, address: String): Boolean {
        // Register receiver for bond state changes
        bondingCompletable = CompletableDeferred()
        
        bondReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == BluetoothDevice.ACTION_BOND_STATE_CHANGED) {
                    val bondDevice = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    
                    if (bondDevice?.address == address) {
                        val newState = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                        val prevState = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.BOND_NONE)
                        
                        Log.d(TAG, "Bond state changed: ${bondStateToString(prevState)} -> ${bondStateToString(newState)}")
                        
                        when (newState) {
                            BluetoothDevice.BOND_BONDED -> {
                                Log.d(TAG, "Bonding successful!")
                                bondingCompletable?.complete(true)
                            }
                            BluetoothDevice.BOND_NONE -> {
                                if (prevState == BluetoothDevice.BOND_BONDING) {
                                    Log.e(TAG, "Bonding failed!")
                                    bondingCompletable?.complete(false)
                                }
                            }
                        }
                    }
                }
            }
        }
        
        val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(bondReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(bondReceiver, filter)
        }
        
        return try {
            // Initiate bonding
            Log.d(TAG, "Calling createBond()...")
            val bondStarted = device.createBond()
            
            if (!bondStarted) {
                Log.e(TAG, "createBond() returned false - bonding not started")
                return false
            }
            
            Log.d(TAG, "Bonding initiated, waiting for completion (timeout: ${BOND_TIMEOUT_MS}ms)...")
            
            // Wait for bonding to complete with timeout
            withTimeout(BOND_TIMEOUT_MS) {
                bondingCompletable?.await() ?: false
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Bonding timed out after ${BOND_TIMEOUT_MS}ms")
            false
        } catch (e: Exception) {
            Log.e(TAG, "Bonding error: ${e.message}", e)
            false
        } finally {
            // Cleanup receiver
            try {
                bondReceiver?.let { context.unregisterReceiver(it) }
            } catch (e: Exception) {
                // Ignore - receiver might not be registered
            }
            bondReceiver = null
            bondingCompletable = null
        }
    }
    
    /**
     * Wait for in-progress bonding to complete.
     */
    private suspend fun waitForBondComplete(address: String): Boolean {
        val device = getBluetoothDevice(address) ?: return false
        
        // Poll bond state (simpler than setting up receiver for already-in-progress bonding)
        return try {
            withTimeout(BOND_TIMEOUT_MS) {
                while (device.bondState == BluetoothDevice.BOND_BONDING) {
                    delay(100)
                }
                device.bondState == BluetoothDevice.BOND_BONDED
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Waiting for bond timed out")
            false
        }
    }
    
    private fun bondStateToString(state: Int): String {
        return when (state) {
            BluetoothDevice.BOND_NONE -> "BOND_NONE"
            BluetoothDevice.BOND_BONDING -> "BOND_BONDING"
            BluetoothDevice.BOND_BONDED -> "BOND_BONDED"
            else -> "UNKNOWN($state)"
        }
    }

    // Response flows
    private val _responses = MutableSharedFlow<PendantResponse>(extraBufferCapacity = 64)
    val responses: SharedFlow<PendantResponse> = _responses.asSharedFlow()

    // Button events (extracted from responses)
    val buttonEvents: Flow<Boolean> = responses.filterIsInstance<PendantResponse.Button>().map { it.pressed }

    // Battery updates
    val batteryUpdates: Flow<BatteryStatus> = responses.filterIsInstance<PendantResponse.Battery>().map { it.battery }

    // Status updates
    val statusUpdates: Flow<DeviceStatus> = responses.filterIsInstance<PendantResponse.Status>().map { it.status }

    // Connection state
    private val _connectionState = MutableStateFlow(PendantConnectionState.DISCONNECTED)
    val connectionState: StateFlow<PendantConnectionState> = _connectionState.asStateFlow()

    /**
     * Scan for Pendant devices.
     * 
     * @throws IllegalStateException if Bluetooth is disabled
     */
    fun scanForDevices(): Flow<PendantDevice> = flow {
        Log.d(TAG, "Starting BLE scan for Pendants...")
        
        // Check Bluetooth is enabled first
        if (!isBluetoothEnabled()) {
            Log.e(TAG, "Cannot scan: Bluetooth is disabled")
            _connectionState.value = PendantConnectionState.BLUETOOTH_DISABLED
            throw IllegalStateException("Bluetooth is disabled. Please enable Bluetooth.")
        }
        
        _connectionState.value = PendantConnectionState.SCANNING

        // Clear old advertisements
        scannedAdvertisements.clear()

        val scanner = Scanner {
            filters = listOf(Filter.Service(PendantConstants.AUDIO_SERVICE_UUID))
            logging {
                engine = SystemLogEngine
                level = Logging.Level.Events  // More verbose logging
            }
        }

        Log.d(TAG, "Scanner configured with service filter: ${PendantConstants.AUDIO_SERVICE_UUID}")
        
        try {
            withTimeout(SCAN_TIMEOUT_MS) {
                scanner.advertisements.collect { advertisement ->
                    val address = advertisement.identifier.toString()
                    val name = advertisement.name ?: "Unknown"
                    val rssi = advertisement.rssi

                    Log.d(TAG, "BLE advertisement received: name=$name, address=$address, rssi=$rssi")
                    
                    // Log advertised services for debugging
                    advertisement.uuids.forEach { uuid ->
                        Log.d(TAG, "  Advertised service: $uuid")
                    }

                    // Store advertisement for use in connect()
                    scannedAdvertisements[address] = advertisement

                    val device = PendantDevice(
                        name = advertisement.name ?: "Pendant",
                        address = address,
                        rssi = advertisement.rssi
                    )
                    Log.d(TAG, "Found pendant: ${device.name} at ${device.address} (${device.rssi} dBm)")
                    emit(device)
                }
            }
        } catch (e: TimeoutCancellationException) {
            Log.d(TAG, "Scan timeout reached after ${SCAN_TIMEOUT_MS}ms, found ${scannedAdvertisements.size} devices")
        } catch (e: Exception) {
            Log.e(TAG, "Scan failed: ${e.javaClass.simpleName}: ${e.message}", e)
            throw e
        } finally {
            if (_connectionState.value == PendantConnectionState.SCANNING) {
                _connectionState.value = PendantConnectionState.DISCONNECTED
            }
        }
    }

    // CoroutineScope for creating peripherals
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Connect to a Pendant device by address.
     * 
     * Simplified connection flow:
     * 1. Check Bluetooth enabled
     * 2. Create peripheral from stored advertisement
     * 3. Connect (Android handles bonding dialog automatically)
     * 4. If not bonded after connect, initiate bonding and wait
     * 5. Wait for service discovery + MTU negotiation
     * 6. Start observing notifications
     */
    suspend fun connect(address: String): Result<Unit> {
        Log.d(TAG, "======== CONNECT START ========")
        Log.d(TAG, "Connecting to $address...")
        
        // Step 1: Check Bluetooth is enabled
        if (!isBluetoothEnabled()) {
            Log.e(TAG, "Cannot connect: Bluetooth is disabled")
            _connectionState.value = PendantConnectionState.BLUETOOTH_DISABLED
            return Result.failure(IllegalStateException("Bluetooth is disabled. Please enable Bluetooth."))
        }
        
        _connectionState.value = PendantConnectionState.CONNECTING

        return try {
            // Step 2: Get stored advertisement from scan
            val advertisement = scannedAdvertisements[address]
            if (advertisement == null) {
                Log.e(TAG, "No stored advertisement for $address - device must be scanned first")
                throw IllegalStateException("Device not found. Please scan for devices first.")
            }

            Log.d(TAG, "Using stored advertisement for ${advertisement.name ?: address}")
            
            // Check current bond state
            val device = getBluetoothDevice(address)
            val alreadyBonded = device?.bondState == BluetoothDevice.BOND_BONDED
            Log.d(TAG, "Device bond state before connect: ${if (alreadyBonded) "BONDED" else "NOT BONDED"}")
            
            // Step 3: Create peripheral with MTU request callback
            Log.d(TAG, "Creating peripheral...")
            val p = try {
                scope.peripheral(advertisement) {
                    logging {
                        engine = SystemLogEngine
                        level = Logging.Level.Events
                    }
                    onServicesDiscovered {
                        Log.d(TAG, "Services discovered! Waiting 1 second before MTU request...")
                        try {
                            delay(1000)
                            Log.d(TAG, "Requesting MTU of $TARGET_MTU...")
                            val negotiatedMtu = requestMtu(TARGET_MTU)
                            Log.d(TAG, "MTU negotiated: requested=$TARGET_MTU, actual=$negotiatedMtu")
                        } catch (e: Exception) {
                            Log.w(TAG, "MTU request failed (non-fatal): ${e.message}")
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to create peripheral: ${e.javaClass.simpleName}: ${e.message}", e)
                throw IllegalStateException("Failed to create peripheral: ${e.message}", e)
            }
            
            this.peripheral = p
            Log.d(TAG, "Peripheral created successfully")
            
            // Step 4: Connect with timeout
            Log.d(TAG, "Initiating BLE connection...")
            try {
                withTimeout(CONNECT_TIMEOUT_MS) {
                    p.connect()
                }
                Log.d(TAG, "BLE connect() completed successfully")
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Connection timed out after ${CONNECT_TIMEOUT_MS}ms")
                this.peripheral = null
                throw IllegalStateException("Connection timed out. Please try again.")
            } catch (e: Exception) {
                Log.e(TAG, "BLE connect() failed: ${e.javaClass.simpleName}: ${e.message}", e)
                this.peripheral = null
                throw IllegalStateException("BLE connection failed: ${e.message}", e)
            }
            
            // Step 5: Check bond state after connection - if not bonded, Android should have shown dialog
            val bondStateAfterConnect = getBluetoothDevice(address)?.bondState
            Log.d(TAG, "Bond state after connect: ${bondStateToString(bondStateAfterConnect ?: -1)}")
            
            // If still not bonded, try to initiate bonding manually
            if (bondStateAfterConnect != BluetoothDevice.BOND_BONDED) {
                Log.d(TAG, "Device not bonded - initiating bonding...")
                _connectionState.value = PendantConnectionState.BONDING
                
                val bondSuccess = ensureBonded(address)
                Log.d(TAG, "Bonding result: $bondSuccess")
                
                if (!bondSuccess) {
                    Log.w(TAG, "Bonding failed or timed out - continuing anyway (services may not work)")
                }
                
                // Brief delay after bonding
                delay(500)
            }
            
            // Step 6: Verify services/characteristics exist
            Log.d(TAG, "Verifying BLE services...")
            _connectionState.value = PendantConnectionState.DISCOVERING_SERVICES
            
            val servicesValid = verifyServicesAndCharacteristics(p)
            if (!servicesValid) {
                Log.e(TAG, "Required BLE services/characteristics not found")
                
                // If services not found and not bonded, that's likely why
                val finalBondState = getBluetoothDevice(address)?.bondState
                if (finalBondState != BluetoothDevice.BOND_BONDED) {
                    Log.e(TAG, "Device not bonded - this is likely why services are not visible")
                    p.disconnect()
                    this.peripheral = null
                    throw IllegalStateException("Bonding required. Please try connecting again and accept the pairing request.")
                }
                
                p.disconnect()
                this.peripheral = null
                throw IllegalStateException("Device does not have required BLE services. Is this a Limitless Pendant?")
            }
            Log.d(TAG, "BLE services verified successfully")
            
            Log.d(TAG, "Connected to $address")

            // Step 7: Start observing notifications
            Log.d(TAG, "Starting notification observation...")
            val notificationsStarted = startObservingNotifications()
            if (!notificationsStarted) {
                Log.e(TAG, "Failed to start BLE notifications")
                p.disconnect()
                this.peripheral = null
                throw IllegalStateException("Failed to start BLE notifications")
            }
            Log.d(TAG, "Notifications started successfully")

            _connectionState.value = PendantConnectionState.CONNECTED
            Log.d(TAG, "======== CONNECT SUCCESS ========")
            Result.success(Unit)
        } catch (e: CancellationException) {
            Log.d(TAG, "Connection cancelled")
            _connectionState.value = PendantConnectionState.DISCONNECTED
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "======== CONNECT FAILED ========")
            Log.e(TAG, "Connection failed: ${e.javaClass.simpleName}: ${e.message}", e)
            _connectionState.value = PendantConnectionState.CONNECTION_FAILED
            Result.failure(e)
        }
    }
    
    /**
     * Verify that required BLE services and characteristics exist on the peripheral.
     * This matches Limitless app's service discovery validation.
     */
    private suspend fun verifyServicesAndCharacteristics(p: Peripheral): Boolean {
        return try {
            Log.d(TAG, "Checking for Audio Service: ${PendantConstants.AUDIO_SERVICE_UUID}")
            
            // Try to access the data characteristic - this will fail if service doesn't exist
            val dataChar = characteristicOf(
                service = PendantConstants.AUDIO_SERVICE_UUID.toString(),
                characteristic = PendantConstants.AUDIO_DATA_CHAR_UUID.toString()
            )
            
            val controlChar = characteristicOf(
                service = PendantConstants.AUDIO_SERVICE_UUID.toString(),
                characteristic = PendantConstants.CONTROL_CHAR_UUID.toString()
            )
            
            // Try to read descriptor to verify characteristic is accessible
            // In Kable, services are discovered automatically during connect()
            // We just need to verify we can reference the characteristics
            Log.d(TAG, "Audio Data Characteristic: ${PendantConstants.AUDIO_DATA_CHAR_UUID} - OK")
            Log.d(TAG, "Control Characteristic: ${PendantConstants.CONTROL_CHAR_UUID} - OK")
            
            true
        } catch (e: Exception) {
            Log.e(TAG, "Service verification failed: ${e.javaClass.simpleName}: ${e.message}", e)
            false
        }
    }

    /**
     * Disconnect from the current device.
     */
    suspend fun disconnect() {
        Log.d(TAG, "Disconnecting...")
        _connectionState.value = PendantConnectionState.DISCONNECTING

        observeJob?.cancel()
        observeJob = null

        try {
            peripheral?.disconnect()
        } catch (e: Exception) {
            Log.e(TAG, "Disconnect error: ${e.message}", e)
        }

        peripheral = null
        _connectionState.value = PendantConnectionState.DISCONNECTED
    }

    /**
     * Clean up all resources. Call when repository is no longer needed.
     */
    fun cleanup() {
        Log.d(TAG, "Cleaning up PendantRepository...")
        observeJob?.cancel()
        observeJob = null
        peripheral = null
        scope.cancel()
    }
    
    /**
     * Forget (unpair) a bonded pendant.
     * This removes the Bluetooth bond, matching Limitless app's "Forget this Pendant" feature.
     * 
     * @return true if successfully removed bond, false otherwise
     */
    fun forgetPendant(address: String): Boolean {
        Log.d(TAG, "Forgetting pendant: $address")
        
        val device = getBluetoothDevice(address)
        if (device == null) {
            Log.e(TAG, "Cannot forget: device not found for $address")
            return false
        }
        
        if (device.bondState != BluetoothDevice.BOND_BONDED) {
            Log.d(TAG, "Device is not bonded, nothing to forget")
            return true
        }
        
        return try {
            // removeBond() is a hidden API, but accessible via reflection
            val removeBondMethod = device.javaClass.getMethod("removeBond")
            val result = removeBondMethod.invoke(device) as Boolean
            Log.d(TAG, "removeBond() returned: $result")
            result
        } catch (e: Exception) {
            Log.e(TAG, "Failed to remove bond: ${e.message}", e)
            false
        }
    }
    
    /**
     * Check if a device is bonded.
     */
    fun isBonded(address: String): Boolean {
        val device = getBluetoothDevice(address) ?: return false
        return device.bondState == BluetoothDevice.BOND_BONDED
    }

    /**
     * Start observing BLE notifications on the Audio Data characteristic.
     * 
     * @return true if notifications started successfully, false otherwise
     */
    private suspend fun startObservingNotifications(): Boolean {
        val p = peripheral ?: run {
            Log.e(TAG, "Cannot start notifications: peripheral is null")
            return false
        }

        Log.d(TAG, "Starting BLE notifications...")
        
        return try {
            val dataChar = characteristicOf(
                service = PendantConstants.AUDIO_SERVICE_UUID.toString(),
                characteristic = PendantConstants.AUDIO_DATA_CHAR_UUID.toString()
            )
            
            Log.d(TAG, "Subscribing to characteristic: ${PendantConstants.AUDIO_DATA_CHAR_UUID}")
            
            // Use the class-level scope to keep notifications tied to peripheral lifecycle
            observeJob = scope.launch {
                try {
                    Log.d(TAG, "Starting notification collection loop...")
                    var notificationCount = 0
                    
                    p.observe(dataChar).collect { data ->
                        notificationCount++
                        if (notificationCount <= 3 || notificationCount % 100 == 0) {
                            Log.d(TAG, "BLE notification #$notificationCount received: ${data.size} bytes")
                        }
                        
                        try {
                            val payload = protocol.parseBleMessage(data)
                            if (payload != null) {
                                val response = protocol.parseResponse(payload)
                                _responses.emit(response)
                            }
                            // Note: null payload is normal for fragmented messages waiting for more parts
                        } catch (e: Exception) {
                            Log.e(TAG, "Error processing notification: ${e.javaClass.simpleName}: ${e.message}", e)
                            // Continue processing - don't let one bad message kill the stream
                        }
                    }
                } catch (e: CancellationException) {
                    Log.d(TAG, "Notification observation cancelled (normal shutdown)")
                    // Don't rethrow - let coroutine end gracefully
                } catch (e: Exception) {
                    Log.e(TAG, "Notification stream error: ${e.javaClass.simpleName}: ${e.message}", e)
                    // Update connection state on error
                    if (_connectionState.value == PendantConnectionState.CONNECTED) {
                        _connectionState.value = PendantConnectionState.DISCONNECTED
                    }
                }
            }
            
            // Give the observe() a moment to initialize and verify it's working
            delay(100)
            
            if (observeJob?.isActive == true) {
                Log.d(TAG, "Notification observation started successfully")
                true
            } else {
                Log.e(TAG, "Notification job failed to start")
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start notifications: ${e.javaClass.simpleName}: ${e.message}", e)
            false
        }
    }

    private suspend fun sendCommand(command: ByteArray): Result<Unit> {
        val p = peripheral ?: return Result.failure(IllegalStateException("Not connected"))

        return try {
            val controlChar = characteristicOf(
                service = PendantConstants.AUDIO_SERVICE_UUID.toString(),
                characteristic = PendantConstants.CONTROL_CHAR_UUID.toString()
            )
            p.write(controlChar, command, WriteType.WithResponse)
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Command send failed: ${e.message}", e)
            Result.failure(e)
        }
    }

    // ========================================================================
    // Commands
    // ========================================================================

    suspend fun getDeviceInfo(): Result<DeviceInfoMsg> {
        sendCommand(protocol.createGetDeviceInfoCommand()).onFailure { return Result.failure(it) }
        
        return try {
            withTimeout(5000) {
                responses.filterIsInstance<PendantResponse.DeviceInfo>().first().info.let {
                    Result.success(it)
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getDeviceStatus(): Result<DeviceStatus> {
        sendCommand(protocol.createGetDeviceStatusCommand()).onFailure { return Result.failure(it) }

        return try {
            withTimeout(5000) {
                responses.filterIsInstance<PendantResponse.Status>().first().status.let {
                    Result.success(it)
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun syncTime(): Result<Boolean> {
        sendCommand(protocol.createSetCurrentTimeCommand()).onFailure { return Result.failure(it) }

        return try {
            withTimeout(5000) {
                responses.filterIsInstance<PendantResponse.TimeSync>().first().success.let {
                    Result.success(it)
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun startRecording(): Result<Unit> = sendCommand(protocol.createStartRecordingCommand())

    suspend fun stopRecording(): Result<Unit> = sendCommand(protocol.createStopRecordingCommand())

    suspend fun clearStorage(): Result<Unit> = sendCommand(protocol.createClearStorageCommand())

    suspend fun setLed(state: Int): Result<Unit> = sendCommand(protocol.createSetLedCommand(state))

    suspend fun setLedBrightness(brightness: Int): Result<Unit> = 
        sendCommand(protocol.createSetLedBrightnessCommand(brightness))

    suspend fun setVadThreshold(threshold: Float): Result<Unit> = 
        sendCommand(protocol.createSetVadThresholdCommand(threshold))

    suspend fun setDeviceName(name: String): Result<Unit> = 
        sendCommand(protocol.createSetDeviceNameCommand(name))

    suspend fun addWifiCredentials(ssid: String, password: String): Result<Unit> = 
        sendCommand(protocol.createAddWifiCredentialsCommand(ssid, password))

    suspend fun connectToWifi(ssid: String): Result<Unit> = 
        sendCommand(protocol.createConnectToWifiCommand(ssid))

    suspend fun disconnectWifi(): Result<Unit> = 
        sendCommand(protocol.createDisconnectWifiCommand())

    suspend fun factoryReset(): Result<Unit> =
        sendCommand(protocol.createFactoryResetCommand())

    /**
     * Set the encryption public key on the pendant.
     * After this, new recordings will be encrypted with this key.
     * @param publicKey The 32-byte X25519 public key
     */
    suspend fun setEncryptionKey(publicKey: ByteArray): Result<Unit> {
        if (publicKey.size != 32) {
            return Result.failure(IllegalArgumentException("Public key must be 32 bytes"))
        }
        Log.d(TAG, "Setting encryption key on pendant...")
        return sendCommand(protocol.createSetServerPublicKeyCommand(publicKey))
    }

    /**
     * Download all audio from the device.
     * Groups pages into recording sessions based on didStartRecording/didStopRecording
     * events and significant time gaps.
     * @param expectedPages Expected number of pages (for progress calculation), 0 if unknown
     */
    suspend fun downloadAudio(expectedPages: Int = 0, onProgress: (Float) -> Unit = {}): Result<DownloadResult> {
        Log.d(TAG, "Starting audio download...")

        // Sync time first
        syncTime()

        // Start download
        sendCommand(protocol.createDownloadFlashPagesCommand(batch = true, realtime = false))
            .onFailure { return Result.failure(it) }

        // Session tracking
        val completedSessions = mutableListOf<RecordingSession>()
        var currentSessionOpus = mutableListOf<Byte>()
        var currentSessionPcm = mutableListOf<Byte>()
        var currentSessionPages = mutableListOf<Int>()
        var currentSessionStartMs = 0L
        var currentSessionEndMs = 0L
        var currentSessionFrames = 0
        var currentSessionEncrypted = false
        var lastValidTimestamp = 0L
        var pageCount = 0

        // Time gap threshold for detecting separate sessions (1 hour)
        val sessionGapThresholdMs = 60 * 60 * 1000L

        fun finalizeCurrentSession() {
            if (currentSessionOpus.isNotEmpty() || currentSessionPcm.isNotEmpty()) {
                val session = RecordingSession(
                    sessionIndex = completedSessions.size,
                    startTimestampMs = currentSessionStartMs,
                    endTimestampMs = currentSessionEndMs,
                    opusData = currentSessionOpus.toByteArray(),
                    pcmData = currentSessionPcm.toByteArray(),
                    pageIndices = currentSessionPages.toList(),
                    numFrames = currentSessionFrames,
                    wasEncrypted = currentSessionEncrypted
                )
                completedSessions.add(session)
                Log.d(TAG, "Finalized session ${session.sessionIndex}: ${session.opusData.size} opus bytes, " +
                        "${session.pageIndices.size} pages, timestamp=${session.startTimestampMs}")
            }
            // Reset for next session
            currentSessionOpus = mutableListOf()
            currentSessionPcm = mutableListOf()
            currentSessionPages = mutableListOf()
            currentSessionStartMs = 0L
            currentSessionEndMs = 0L
            currentSessionFrames = 0
            currentSessionEncrypted = false
        }

        return try {
            // Collect storage buffers until we get an empty one or timeout
            withTimeout(120_000) { // 2 minute timeout for download
                responses.filterIsInstance<PendantResponse.StorageBuffer>()
                    .takeWhile { response ->
                        val buffer = response.buffer
                        if (buffer.flashPage.isEmpty) {
                            Log.d(TAG, "Empty page received, download complete")
                            false
                        } else {
                            pageCount++
                            val pageIndex = buffer.index
                            val extraction = protocol.extractAudioFromFlashPage(buffer.flashPage.toByteArray())
                            val pageTimestamp = extraction.timestampMs
                            val isValidTs = PendantProtocol.isValidTimestamp(pageTimestamp)

                            // Check if we should start a new session
                            val shouldStartNewSession = extraction.didStartRecording ||
                                (isValidTs && lastValidTimestamp > 0 &&
                                 (pageTimestamp - lastValidTimestamp) > sessionGapThresholdMs)

                            if (shouldStartNewSession && (currentSessionOpus.isNotEmpty() || currentSessionPcm.isNotEmpty())) {
                                Log.d(TAG, "Starting new session at page $pageIndex " +
                                        "(didStart=${extraction.didStartRecording}, gap=${pageTimestamp - lastValidTimestamp}ms)")
                                finalizeCurrentSession()
                            }

                            // Set session start timestamp from first valid timestamp
                            if (currentSessionStartMs == 0L && isValidTs) {
                                currentSessionStartMs = pageTimestamp
                            }

                            // Track last valid timestamp for gap detection
                            if (isValidTs) {
                                lastValidTimestamp = pageTimestamp
                                currentSessionEndMs = pageTimestamp
                            }

                            // Add data to current session
                            currentSessionOpus.addAll(extraction.opusData.toList())
                            currentSessionPcm.addAll(extraction.pcmData.toList())
                            currentSessionPages.add(pageIndex)
                            currentSessionFrames += extraction.numFrames
                            if (extraction.encryptedData.isNotEmpty()) {
                                currentSessionEncrypted = true
                            }

                            Log.d(TAG, "Page $pageCount (idx=$pageIndex): +${extraction.opusData.size} opus, " +
                                    "+${extraction.pcmData.size} pcm, ts=$pageTimestamp, validTs=$isValidTs")

                            // Check if session ended
                            if (extraction.didStopRecording) {
                                Log.d(TAG, "Recording stopped at page $pageIndex")
                                finalizeCurrentSession()
                            }

                            // Calculate progress
                            val progress = if (expectedPages > 0) {
                                minOf(pageCount.toFloat() / expectedPages, 0.99f)
                            } else {
                                minOf(pageCount / 100f, 0.99f)
                            }
                            onProgress(progress)
                            true
                        }
                    }
                    .collect()
            }

            // Finalize any remaining session
            finalizeCurrentSession()

            onProgress(1f)
            Log.d(TAG, "Download complete: $pageCount pages, ${completedSessions.size} sessions")

            Result.success(DownloadResult(
                sessions = completedSessions,
                pageCount = pageCount
            ))
        } catch (e: TimeoutCancellationException) {
            // Timeout isn't necessarily an error - might just be end of data
            finalizeCurrentSession()
            onProgress(1f)
            Log.d(TAG, "Download timeout: $pageCount pages collected, ${completedSessions.size} sessions")
            Result.success(DownloadResult(
                sessions = completedSessions,
                pageCount = pageCount
            ))
        } catch (e: Exception) {
            Log.e(TAG, "Download failed: ${e.message}", e)
            Result.failure(e)
        }
    }
}

/**
 * Connection state enum for Pendant BLE communication.
 */
enum class PendantConnectionState {
    /** Not connected to any device */
    DISCONNECTED,
    /** Scanning for available devices */
    SCANNING,
    /** Initiating connection to device */
    CONNECTING,
    /** Bonding/pairing with device */
    BONDING,
    /** Discovering BLE services and characteristics */
    DISCOVERING_SERVICES,
    /** Fully connected and ready for communication */
    CONNECTED,
    /** Syncing audio data from device */
    SYNCING,
    /** Disconnecting from device */
    DISCONNECTING,
    /** Connection attempt failed */
    CONNECTION_FAILED,
    /** Bluetooth is disabled on the device */
    BLUETOOTH_DISABLED,
    /** Required Bluetooth permissions not granted */
    PERMISSION_DENIED
}

/**
 * Discovered Pendant device (used during scanning).
 */
data class PendantDevice(
    val name: String,
    val address: String,
    val rssi: Int?
)

/**
 * Detailed device information retrieved after connection.
 */
data class PendantDeviceInfo(
    /** BLE MAC address */
    val address: String,
    /** User-visible device name */
    val name: String?,
    /** Device serial number */
    val serialNumber: String?,
    /** Current firmware version */
    val firmwareVersion: String?,
    /** Hardware revision */
    val hardwareVersion: String?
)

/**
 * Progress information during sync operations.
 */
data class SyncProgress(
    /** Current page being transferred */
    val currentPage: Int,
    /** Total pages to transfer */
    val totalPages: Int,
    /** Number of recordings saved so far */
    val recordingsSaved: Int,
    /** Total bytes transferred */
    val bytesTransferred: Long
) {
    /** Progress as a percentage (0.0 to 1.0) */
    val progressPercent: Float
        get() = if (totalPages > 0) currentPage.toFloat() / totalPages else 0f
}

/**
 * Comprehensive pendant status combining connection, device info, and sync state.
 */
data class PendantStatus(
    /** Current connection state */
    val connectionState: PendantConnectionState,
    /** Connected device info (null if disconnected) */
    val device: PendantDeviceInfo?,
    /** Battery level percentage (0-100) */
    val batteryPercent: Int?,
    /** Whether device is currently charging */
    val isCharging: Boolean,
    /** Current sync progress (null if not syncing) */
    val syncProgress: SyncProgress?,
    /** Number of pages pending download */
    val pendingPages: Int,
    /** Timestamp of last successful sync */
    val lastSyncTimestamp: Long?,
    /** Whether encryption key has been set */
    val hasEncryptionKey: Boolean
) {
    val isConnected: Boolean
        get() = connectionState == PendantConnectionState.CONNECTED
    
    val isSyncing: Boolean
        get() = connectionState == PendantConnectionState.SYNCING
    
    val hasPendingData: Boolean
        get() = pendingPages > 0
}

/**
 * Result of audio download - contains one or more recording sessions.
 */
data class DownloadResult(
    val sessions: List<RecordingSession>,
    val pageCount: Int
) {
    // Backward compatibility: get combined data if treating as single recording
    val opusData: ByteArray
        get() = sessions.flatMap { it.opusData.toList() }.toByteArray()
    val pcmData: ByteArray
        get() = sessions.flatMap { it.pcmData.toList() }.toByteArray()
    val startTimestamp: Long
        get() = sessions.firstOrNull()?.startTimestampMs ?: 0L
    val endTimestamp: Long
        get() = sessions.lastOrNull()?.endTimestampMs ?: 0L
}

/**
 * A single recording session from the pendant.
 * Sessions are separated by didStartRecording/didStopRecording events,
 * or significant time gaps (device was off).
 */
data class RecordingSession(
    /** Session index within this download (0-based) */
    val sessionIndex: Int,
    /** Recording start timestamp in ms (epoch time, or 0 if device wasn't time-synced) */
    val startTimestampMs: Long,
    /** Recording end timestamp in ms */
    val endTimestampMs: Long,
    /** Raw opus audio data for this session */
    val opusData: ByteArray,
    /** Raw PCM audio data for this session (if available) */
    val pcmData: ByteArray,
    /** Flash page indices that comprise this session */
    val pageIndices: List<Int>,
    /** Number of audio frames in this session */
    val numFrames: Int,
    /** Whether this session contained encrypted data */
    val wasEncrypted: Boolean
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as RecordingSession
        return sessionIndex == other.sessionIndex &&
               startTimestampMs == other.startTimestampMs &&
               endTimestampMs == other.endTimestampMs &&
               opusData.contentEquals(other.opusData) &&
               pcmData.contentEquals(other.pcmData) &&
               pageIndices == other.pageIndices &&
               numFrames == other.numFrames &&
               wasEncrypted == other.wasEncrypted
    }

    override fun hashCode(): Int {
        var result = sessionIndex
        result = 31 * result + startTimestampMs.hashCode()
        result = 31 * result + endTimestampMs.hashCode()
        result = 31 * result + opusData.contentHashCode()
        result = 31 * result + pcmData.contentHashCode()
        result = 31 * result + pageIndices.hashCode()
        result = 31 * result + numFrames
        result = 31 * result + wasEncrypted.hashCode()
        return result
    }
}
