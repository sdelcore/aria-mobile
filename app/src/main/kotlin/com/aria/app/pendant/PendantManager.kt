package com.aria.app.pendant

import android.content.Context
import android.util.Log
import com.juul.kable.*
import com.juul.kable.logs.Logging
import com.juul.kable.logs.SystemLogEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/**
 * BLE manager for the Limitless Pendant using the Kable library.
 * Handles scanning, connecting, GATT subscriptions, and command/response communication.
 */
class PendantManager(
    private val context: Context,
    private val protocol: PendantProtocol,
    private val crypto: PendantCrypto
) {
    companion object {
        private const val TAG = "PendantManager"
        private const val SCAN_TIMEOUT_MS = 15_000L
        private const val COMMAND_TIMEOUT_MS = 5_000L
        private const val CONNECT_TIMEOUT_MS = 30_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var peripheral: Peripheral? = null
    private var scanJob: Job? = null
    private var notificationJob: Job? = null

    // Cache of discovered advertisements by address
    private val discoveredAdvertisements = mutableMapOf<String, Advertisement>()

    // Connection state
    private val _connectionState = MutableStateFlow(PendantConnectionState.DISCONNECTED)
    val connectionState: StateFlow<PendantConnectionState> = _connectionState.asStateFlow()

    // Device info (populated after connection)
    private val _deviceInfo = MutableStateFlow<PendantDeviceInfo?>(null)
    val deviceInfo: StateFlow<PendantDeviceInfo?> = _deviceInfo.asStateFlow()

    // Battery level (0-100)
    private val _batteryLevel = MutableStateFlow<Int?>(null)
    val batteryLevel: StateFlow<Int?> = _batteryLevel.asStateFlow()

    // Response flow for all incoming messages
    private val _responses = MutableSharedFlow<PendantResponse>(extraBufferCapacity = 64)
    val responses: SharedFlow<PendantResponse> = _responses.asSharedFlow()

    // Control characteristic for writing commands
    private val controlCharacteristic = characteristicOf(
        service = PendantConstants.AUDIO_SERVICE_UUID.toString(),
        characteristic = PendantConstants.CONTROL_CHAR_UUID.toString()
    )

    // Data characteristic for receiving notifications
    private val dataCharacteristic = characteristicOf(
        service = PendantConstants.AUDIO_SERVICE_UUID.toString(),
        characteristic = PendantConstants.AUDIO_DATA_CHAR_UUID.toString()
    )

    // Battery characteristic
    private val batteryCharacteristic = characteristicOf(
        service = PendantConstants.BATTERY_SERVICE_UUID.toString(),
        characteristic = PendantConstants.BATTERY_CHAR_UUID.toString()
    )

    /**
     * Scan for pendant devices advertising the audio service UUID.
     * Emits discovered devices as they are found.
     */
    fun scanForDevices(): Flow<PendantDeviceInfo> = flow {
        Log.d(TAG, "Starting BLE scan for pendant devices...")
        _connectionState.value = PendantConnectionState.SCANNING
        discoveredAdvertisements.clear()

        val scanner = Scanner {
            filters = listOf(Filter.Service(PendantConstants.AUDIO_SERVICE_UUID))
            logging {
                engine = SystemLogEngine
                level = Logging.Level.Events
            }
        }

        try {
            withTimeout(SCAN_TIMEOUT_MS) {
                scanner.advertisements.collect { advertisement ->
                    val address = advertisement.identifier.toString()

                    // Avoid duplicate emissions for the same device
                    if (!discoveredAdvertisements.containsKey(address)) {
                        discoveredAdvertisements[address] = advertisement

                        val deviceInfo = PendantDeviceInfo(
                            address = address,
                            name = advertisement.name,
                            serialNumber = null,
                            firmwareVersion = null,
                            hardwareVersion = null
                        )

                        Log.d(TAG, "Found device: ${deviceInfo.name ?: "Unknown"} at $address (RSSI: ${advertisement.rssi})")
                        emit(deviceInfo)
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            Log.d(TAG, "Scan timeout reached after ${SCAN_TIMEOUT_MS}ms")
        } catch (e: CancellationException) {
            Log.d(TAG, "Scan cancelled")
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Scan error: ${e.message}", e)
        } finally {
            if (_connectionState.value == PendantConnectionState.SCANNING) {
                _connectionState.value = PendantConnectionState.DISCONNECTED
            }
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Stop any active scanning operation.
     */
    fun stopScan() {
        Log.d(TAG, "Stopping scan...")
        scanJob?.cancel()
        scanJob = null
        if (_connectionState.value == PendantConnectionState.SCANNING) {
            _connectionState.value = PendantConnectionState.DISCONNECTED
        }
    }

    /**
     * Connect to a pendant at the given Bluetooth address.
     * @param address The Bluetooth MAC address of the device to connect to.
     * @return Result indicating success or failure with error details.
     */
    suspend fun connect(address: String): Result<Unit> {
        Log.d(TAG, "Connecting to device at $address...")

        // Don't connect if already connected
        if (_connectionState.value == PendantConnectionState.CONNECTED && peripheral != null) {
            Log.w(TAG, "Already connected to a device")
            return Result.failure(IllegalStateException("Already connected"))
        }

        _connectionState.value = PendantConnectionState.CONNECTING

        return try {
            // Get advertisement from cache or scan for it
            val advertisement = discoveredAdvertisements[address] ?: run {
                Log.d(TAG, "No cached advertisement for $address, scanning...")
                findDeviceByAddress(address)
            } ?: return Result.failure(IllegalStateException("Device not found: $address"))

            // Create peripheral from advertisement
            val p = scope.peripheral(advertisement) {
                logging {
                    engine = SystemLogEngine
                    level = Logging.Level.Warnings
                }
            }
            peripheral = p

            // Monitor connection state
            scope.launch {
                p.state.collect { state ->
                    handlePeripheralState(state)
                }
            }

            // Connect with timeout
            withTimeout(CONNECT_TIMEOUT_MS) {
                p.connect()
            }

            Log.d(TAG, "Connected to $address")

            // Setup notifications after connection
            setupNotifications()

            _connectionState.value = PendantConnectionState.CONNECTED
            Result.success(Unit)

        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Connection timeout for $address")
            _connectionState.value = PendantConnectionState.CONNECTION_FAILED
            peripheral = null
            Result.failure(Exception("Connection timeout"))
        } catch (e: CancellationException) {
            Log.d(TAG, "Connection cancelled")
            _connectionState.value = PendantConnectionState.DISCONNECTED
            peripheral = null
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Connection failed: ${e.message}", e)
            _connectionState.value = PendantConnectionState.CONNECTION_FAILED
            peripheral = null
            Result.failure(e)
        }
    }

    /**
     * Disconnect from the currently connected pendant.
     */
    suspend fun disconnect() {
        Log.d(TAG, "Disconnecting...")
        _connectionState.value = PendantConnectionState.DISCONNECTING

        notificationJob?.cancel()
        notificationJob = null

        try {
            peripheral?.disconnect()
        } catch (e: Exception) {
            Log.e(TAG, "Error during disconnect: ${e.message}", e)
        }

        peripheral = null
        _deviceInfo.value = null
        _batteryLevel.value = null
        _connectionState.value = PendantConnectionState.DISCONNECTED
        Log.d(TAG, "Disconnected")
    }

    /**
     * Send a raw command to the pendant.
     * @param command The raw command bytes to send.
     * @return Result indicating success or failure.
     */
    suspend fun sendCommand(command: ByteArray): Result<Unit> {
        val p = peripheral ?: return Result.failure(IllegalStateException("Not connected"))

        return try {
            p.write(controlCharacteristic, command, WriteType.WithResponse)
            Log.d(TAG, "Command sent: ${command.size} bytes")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send command: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * Get device information from the pendant.
     * @return Result containing device info or error.
     */
    suspend fun getDeviceInfo(): Result<PendantResponse.DeviceInfo> {
        sendCommand(protocol.createGetDeviceInfoCommand())
            .onFailure { return Result.failure(it) }

        return try {
            withTimeout(COMMAND_TIMEOUT_MS) {
                val response = responses
                    .filterIsInstance<PendantResponse.DeviceInfo>()
                    .first()

                // Update cached device info
                val info = response.info
                _deviceInfo.value = PendantDeviceInfo(
                    address = peripheral?.identifier?.toString() ?: "",
                    name = info.deviceName.ifEmpty { null },
                    serialNumber = info.serialNumber.ifEmpty { null },
                    firmwareVersion = info.firmwareVersion.ifEmpty { null },
                    hardwareVersion = info.hardwareVersion.ifEmpty { null }
                )

                Result.success(response)
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Timeout waiting for device info")
            Result.failure(Exception("Timeout waiting for device info"))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get device info: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * Get device status including flash page range.
     * @return Result containing device status or error.
     */
    suspend fun getDeviceStatus(): Result<PendantResponse.Status> {
        sendCommand(protocol.createGetDeviceStatusCommand())
            .onFailure { return Result.failure(it) }

        return try {
            withTimeout(COMMAND_TIMEOUT_MS) {
                val response = responses
                    .filterIsInstance<PendantResponse.Status>()
                    .first()
                Result.success(response)
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Timeout waiting for device status")
            Result.failure(Exception("Timeout waiting for device status"))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get device status: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * Set the encryption public key on the pendant.
     * This sends the SetServerPublicKey command to the device so future recordings
     * will be encrypted with our key and can be decrypted locally.
     * @param publicKey The 32-byte X25519 public key to set on the device.
     * @return Result indicating success or failure.
     */
    suspend fun setEncryptionKey(publicKey: ByteArray): Result<Unit> {
        if (publicKey.size != PendantCrypto.PUBLIC_KEY_SIZE) {
            return Result.failure(IllegalArgumentException("Public key must be ${PendantCrypto.PUBLIC_KEY_SIZE} bytes"))
        }

        Log.d(TAG, "Setting encryption key on pendant (${publicKey.size} bytes)")

        val command = protocol.createSetServerPublicKeyCommand(publicKey)
        return sendCommand(command)
    }

    /**
     * Start batch download of flash pages from the pendant.
     * Audio data will be emitted via the responses flow as StorageBuffer messages.
     * @return Result indicating success or failure.
     */
    suspend fun startFlashPageDownload(): Result<Unit> {
        Log.d(TAG, "Starting flash page download...")

        sendCommand(protocol.createDownloadFlashPagesCommand(batch = true, realtime = false))
            .onFailure { return Result.failure(it) }

        return Result.success(Unit)
    }

    /**
     * Clear all stored audio data on the pendant.
     * @return Result indicating success or failure.
     */
    suspend fun clearStorage(): Result<Unit> {
        Log.d(TAG, "Clearing pendant storage...")

        return sendCommand(protocol.createClearStorageCommand())
    }

    /**
     * Synchronize the pendant's clock with the current system time.
     * @return Result indicating success or failure.
     */
    suspend fun syncTime(): Result<Unit> {
        Log.d(TAG, "Syncing time...")

        sendCommand(protocol.createSetCurrentTimeCommand())
            .onFailure { return Result.failure(it) }

        return try {
            withTimeout(COMMAND_TIMEOUT_MS) {
                val response = responses
                    .filterIsInstance<PendantResponse.TimeSync>()
                    .first()

                if (response.success) {
                    Log.d(TAG, "Time sync successful")
                    Result.success(Unit)
                } else {
                    Log.w(TAG, "Time sync failed")
                    Result.failure(Exception("Time sync failed"))
                }
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Timeout waiting for time sync response")
            Result.failure(Exception("Timeout waiting for time sync response"))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to sync time: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * Clean up all resources. Should be called when the manager is no longer needed.
     */
    fun close() {
        Log.d(TAG, "Closing PendantManager...")

        scanJob?.cancel()
        scanJob = null

        notificationJob?.cancel()
        notificationJob = null

        scope.launch {
            try {
                peripheral?.disconnect()
            } catch (e: Exception) {
                Log.e(TAG, "Error disconnecting during close: ${e.message}", e)
            }
        }

        peripheral = null
        _connectionState.value = PendantConnectionState.DISCONNECTED
        _deviceInfo.value = null
        _batteryLevel.value = null

        scope.cancel()
    }

    // ========================================================================
    // Private Methods
    // ========================================================================

    /**
     * Find a device by its Bluetooth address via scanning.
     */
    private suspend fun findDeviceByAddress(address: String): Advertisement? {
        val scanner = Scanner {
            filters = listOf(Filter.Service(PendantConstants.AUDIO_SERVICE_UUID))
        }

        return try {
            withTimeout(SCAN_TIMEOUT_MS) {
                scanner.advertisements.firstOrNull { advertisement ->
                    advertisement.identifier.toString() == address
                }
            }
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "Timeout scanning for device $address")
            null
        }
    }

    /**
     * Setup notification subscriptions for data and battery characteristics.
     */
    private suspend fun setupNotifications() {
        val p = peripheral ?: return

        Log.d(TAG, "Setting up notifications...")

        // Cancel any existing notification job
        notificationJob?.cancel()

        notificationJob = scope.launch {
            // Launch parallel collectors for data and battery notifications
            launch {
                observeDataNotifications(p)
            }
            launch {
                observeBatteryNotifications(p)
            }
        }
    }

    /**
     * Observe data characteristic notifications.
     */
    private suspend fun observeDataNotifications(peripheral: Peripheral) {
        try {
            peripheral.observe(dataCharacteristic).collect { data ->
                handleIncomingData(data)
            }
        } catch (e: CancellationException) {
            Log.d(TAG, "Data notification observation cancelled")
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error observing data notifications: ${e.message}", e)
            // Connection may have been lost
            if (_connectionState.value == PendantConnectionState.CONNECTED) {
                _connectionState.value = PendantConnectionState.DISCONNECTED
            }
        }
    }

    /**
     * Observe battery characteristic notifications.
     */
    private suspend fun observeBatteryNotifications(peripheral: Peripheral) {
        try {
            // First, try to read the initial battery level
            try {
                val batteryData = peripheral.read(batteryCharacteristic)
                if (batteryData.isNotEmpty()) {
                    _batteryLevel.value = batteryData[0].toInt() and 0xFF
                    Log.d(TAG, "Initial battery level: ${_batteryLevel.value}%")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not read initial battery level: ${e.message}")
            }

            // Then observe for updates
            peripheral.observe(batteryCharacteristic).collect { data ->
                if (data.isNotEmpty()) {
                    _batteryLevel.value = data[0].toInt() and 0xFF
                    Log.d(TAG, "Battery level updated: ${_batteryLevel.value}%")
                }
            }
        } catch (e: CancellationException) {
            Log.d(TAG, "Battery notification observation cancelled")
            throw e
        } catch (e: Exception) {
            // Battery service might not be available on all devices
            Log.w(TAG, "Error observing battery notifications: ${e.message}")
        }
    }

    /**
     * Handle incoming BLE data from the data characteristic.
     */
    private fun handleIncomingData(data: ByteArray) {
        Log.v(TAG, "Received ${data.size} bytes")

        // Parse the BLE message (handles fragmentation)
        val payload = protocol.parseBleMessage(data) ?: return

        // Parse the response payload
        val response = protocol.parseResponse(payload)

        // Emit to the responses flow
        scope.launch {
            _responses.emit(response)
        }

        // Handle specific response types
        when (response) {
            is PendantResponse.Battery -> {
                _batteryLevel.value = response.battery.soc
                Log.d(TAG, "Battery: ${response.battery.soc}%")
            }
            is PendantResponse.DeviceInfo -> {
                Log.d(TAG, "Device info received: ${response.info.deviceName}")
            }
            is PendantResponse.Status -> {
                Log.d(TAG, "Device status received")
            }
            is PendantResponse.Button -> {
                Log.d(TAG, "Button ${if (response.pressed) "pressed" else "released"}")
            }
            is PendantResponse.StorageBuffer -> {
                Log.d(TAG, "Storage buffer received")
            }
            is PendantResponse.TimeSync -> {
                Log.d(TAG, "Time sync response: ${if (response.success) "success" else "failed"}")
            }
            is PendantResponse.Unknown -> {
                Log.w(TAG, "Unknown response: ${response.raw.size} bytes")
            }
            is PendantResponse.ParseError -> {
                Log.e(TAG, "Parse error: ${response.message}")
            }
        }
    }

    /**
     * Handle peripheral state changes from Kable.
     */
    private fun handlePeripheralState(state: State) {
        Log.d(TAG, "Peripheral state: $state")

        when (state) {
            is State.Connecting -> {
                if (_connectionState.value != PendantConnectionState.CONNECTING) {
                    _connectionState.value = PendantConnectionState.CONNECTING
                }
            }
            is State.Connected -> {
                // We handle this in the connect() method after services are discovered
            }
            is State.Disconnecting -> {
                _connectionState.value = PendantConnectionState.DISCONNECTING
            }
            is State.Disconnected -> {
                // Only update if we weren't already disconnected
                if (_connectionState.value != PendantConnectionState.DISCONNECTED) {
                    Log.d(TAG, "Unexpected disconnection")
                    _connectionState.value = PendantConnectionState.DISCONNECTED
                    notificationJob?.cancel()
                    notificationJob = null
                    peripheral = null
                    _deviceInfo.value = null
                }
            }
        }
    }
}
