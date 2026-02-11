package com.aria.app.pendant

import android.util.Log
import com.aria.app.pendant.proto.*
import com.google.protobuf.ByteString

/**
 * Pendant BLE protocol implementation.
 * Handles message encoding/decoding, fragmentation, and audio extraction.
 */
class PendantProtocol {
    private var messageIndex = 0
    private val pendingFragments = mutableMapOf<Int, MutableList<ByteArray?>>()

    companion object {
        private const val TAG = "PendantProtocol"
        const val MAX_FRAGMENT_SIZE = 256

        // Timestamps before this are device uptime, not real epoch time.
        // The pendant uses this field for boot_uptime_ms when not time-synced.
        // Jan 1, 2020 00:00:00 UTC in milliseconds
        const val MIN_VALID_TIMESTAMP_MS = 1577836800000L

        /**
         * Check if a timestamp from FlashPage.absoluteTimestampMs is a valid
         * wall-clock time vs device uptime.
         */
        fun isValidTimestamp(timestampMs: Long): Boolean {
            return timestampMs > MIN_VALID_TIMESTAMP_MS
        }
    }

    // ========================================================================
    // BLE Message Fragmentation
    // ========================================================================

    /**
     * Create BLE message envelope(s) for sending to pendant.
     * Handles fragmentation if payload > MAX_FRAGMENT_SIZE bytes.
     */
    fun createBleMessages(payload: ByteArray): List<ByteArray> {
        val numFragments = (payload.size + MAX_FRAGMENT_SIZE - 1) / MAX_FRAGMENT_SIZE
        val currentIndex = messageIndex++
        
        if (numFragments <= 1) {
            // Single message, no fragmentation needed
            val msg = BLEMessageFromNativeToPendant.newBuilder()
                .setIndex(currentIndex)
                .setBleFragmentSeq(0)
                .setNumFragments(1)
                .setPayload(ByteString.copyFrom(payload))
                .build()
            return listOf(msg.toByteArray())
        }

        // Fragment the payload
        val messages = mutableListOf<ByteArray>()
        var offset = 0
        var fragmentSeq = 0

        while (offset < payload.size) {
            val end = minOf(offset + MAX_FRAGMENT_SIZE, payload.size)
            val fragment = payload.copyOfRange(offset, end)

            val msg = BLEMessageFromNativeToPendant.newBuilder()
                .setIndex(currentIndex)
                .setBleFragmentSeq(fragmentSeq)
                .setNumFragments(numFragments)
                .setPayload(ByteString.copyFrom(fragment))
                .build()

            messages.add(msg.toByteArray())
            offset = end
            fragmentSeq++
        }

        return messages
    }

    /**
     * Create a single BLE message envelope (for backwards compatibility).
     * Use createBleMessages() for payloads that may need fragmentation.
     */
    fun createBleMessage(payload: ByteArray): ByteArray {
        return createBleMessages(payload).first()
    }

    /**
     * Parse incoming BLE data and reassemble fragmented messages.
     * Returns complete payload when all fragments received, null otherwise.
     */
    fun parseBleMessage(data: ByteArray): ByteArray? {
        if (data.isEmpty()) {
            Log.w(TAG, "parseBleMessage: received empty data")
            return null
        }
        
        return try {
            val msg = BLEMessageFromPendantToNative.parseFrom(data)
            
            Log.v(TAG, "parseBleMessage: index=${msg.index}, fragment=${msg.bleFragmentSeq}/${msg.numFragments}, payload=${msg.payload.size()} bytes")

            if (msg.numFragments == 1) {
                return msg.payload.toByteArray()
            }

            // Handle fragmentation
            val fragments = pendingFragments.getOrPut(msg.index) {
                MutableList(msg.numFragments) { null }
            }
            fragments[msg.bleFragmentSeq] = msg.payload.toByteArray()
            
            Log.d(TAG, "Fragment ${msg.bleFragmentSeq + 1}/${msg.numFragments} received for message ${msg.index}")

            // Check if all fragments received
            if (fragments.all { it != null }) {
                pendingFragments.remove(msg.index)
                val reassembled = fragments.filterNotNull().reduce { acc, bytes -> acc + bytes }
                Log.d(TAG, "Message ${msg.index} reassembled: ${reassembled.size} bytes from ${msg.numFragments} fragments")
                reassembled
            } else {
                val received = fragments.count { it != null }
                Log.v(TAG, "Waiting for more fragments: $received/${msg.numFragments} received")
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "parseBleMessage failed: ${e.javaClass.simpleName}: ${e.message} (data: ${data.size} bytes)")
            // Log first few bytes for debugging
            if (data.size > 0) {
                val preview = data.take(16).joinToString(" ") { "%02x".format(it) }
                Log.e(TAG, "Data preview: $preview${if (data.size > 16) "..." else ""}")
            }
            null
        }
    }

    // ========================================================================
    // Response Parsing
    // ========================================================================

    /**
     * Parse a response payload into a structured response.
     */
    fun parseResponse(payload: ByteArray): PendantResponse {
        return try {
            val msg = PendantAllMsg.parseFrom(payload)

            when {
                msg.hasDeviceInfo() -> {
                    PendantResponse.DeviceInfo(msg.deviceInfo)
                }
                msg.hasDeviceStatus() -> {
                    PendantResponse.Status(msg.deviceStatus)
                }
                msg.hasBatteryStatus() -> {
                    PendantResponse.Battery(msg.batteryStatus)
                }
                msg.hasButtonStatus() -> PendantResponse.Button(msg.buttonStatus.pressed)
                msg.hasStorageBuffer() -> {
                    PendantResponse.StorageBuffer(msg.storageBuffer)
                }
                msg.hasSetCurrentTimeResponse() -> {
                    PendantResponse.TimeSync(msg.setCurrentTimeResponse.success)
                }
                else -> PendantResponse.Unknown(payload)
            }
        } catch (e: Exception) {
            PendantResponse.ParseError(e.message ?: "Unknown parse error")
        }
    }

    // ========================================================================
    // Command Creation Methods
    // ========================================================================

    fun createGetDeviceInfoCommand(): ByteArray {
        val cmd = ServerCommandMsg.newBuilder()
            .setGetDeviceInfo(GetDeviceInfo.getDefaultInstance())
            .setRequestData(RequestData.newBuilder().setRequestId(messageIndex + 1))
            .build()
        return createBleMessage(cmd.toByteArray())
    }

    fun createGetDeviceStatusCommand(): ByteArray {
        val cmd = ServerCommandMsg.newBuilder()
            .setGetDeviceStatus(GetDeviceStatus.getDefaultInstance())
            .setRequestData(RequestData.newBuilder().setRequestId(messageIndex + 1))
            .build()
        return createBleMessage(cmd.toByteArray())
    }

    fun createSetCurrentTimeCommand(timestampMs: Long = System.currentTimeMillis()): ByteArray {
        val cmd = ServerCommandMsg.newBuilder()
            .setSetCurrentTime(SetCurrentTime.newBuilder().setTimestampMs(timestampMs))
            .setRequestData(RequestData.newBuilder().setRequestId(messageIndex + 1))
            .build()
        return createBleMessage(cmd.toByteArray())
    }

    fun createDownloadFlashPagesCommand(batch: Boolean = true, realtime: Boolean = false): ByteArray {
        val cmd = ServerCommandMsg.newBuilder()
            .setDownloadFlashPages(
                DownloadFlashPages.newBuilder()
                    .setBatchModeEnabled(batch)
                    .setRealTimeModeEnabled(realtime)
            )
            .setRequestData(RequestData.newBuilder().setRequestId(messageIndex + 1))
            .build()
        return createBleMessage(cmd.toByteArray())
    }

    fun createSetServerPublicKeyCommand(publicKey: ByteArray): ByteArray {
        val cmd = ServerCommandMsg.newBuilder()
            .setSetAudioEncryptionServerPublicKey(
                SetServerPublicKey.newBuilder()
                    .setPublicKey(ByteString.copyFrom(publicKey))
            )
            .setRequestData(RequestData.newBuilder().setRequestId(messageIndex + 1))
            .build()
        return createBleMessage(cmd.toByteArray())
    }

    fun createClearStorageCommand(): ByteArray {
        val cmd = ServerCommandMsg.newBuilder()
            .setClearPendantStorage(ClearPendantStorage.getDefaultInstance())
            .setRequestData(RequestData.newBuilder().setRequestId(messageIndex + 1))
            .build()
        return createBleMessage(cmd.toByteArray())
    }

    fun createStartRecordingCommand(): ByteArray {
        val cmd = ServerCommandMsg.newBuilder()
            .setStartRecording(StartRecording.getDefaultInstance())
            .setRequestData(RequestData.newBuilder().setRequestId(messageIndex + 1))
            .build()
        return createBleMessage(cmd.toByteArray())
    }

    fun createStopRecordingCommand(): ByteArray {
        val cmd = ServerCommandMsg.newBuilder()
            .setStopRecording(StopRecording.getDefaultInstance())
            .setRequestData(RequestData.newBuilder().setRequestId(messageIndex + 1))
            .build()
        return createBleMessage(cmd.toByteArray())
    }

    fun createSetLedCommand(state: Int): ByteArray {
        val cmd = ServerCommandMsg.newBuilder()
            .setSetLed(SetLed.newBuilder().setState(state))
            .setRequestData(RequestData.newBuilder().setRequestId(messageIndex + 1))
            .build()
        return createBleMessage(cmd.toByteArray())
    }

    fun createSetLedBrightnessCommand(brightness: Int): ByteArray {
        val cmd = ServerCommandMsg.newBuilder()
            .setSetLedBrightness(SetLEDBrightness.newBuilder().setBrightness(brightness))
            .setRequestData(RequestData.newBuilder().setRequestId(messageIndex + 1))
            .build()
        return createBleMessage(cmd.toByteArray())
    }

    fun createSetVadThresholdCommand(threshold: Float): ByteArray {
        val cmd = ServerCommandMsg.newBuilder()
            .setSetVadThreshold(SetVADThreshold.newBuilder().setThreshold(threshold))
            .setRequestData(RequestData.newBuilder().setRequestId(messageIndex + 1))
            .build()
        return createBleMessage(cmd.toByteArray())
    }

    fun createSetDeviceNameCommand(name: String): ByteArray {
        val cmd = ServerCommandMsg.newBuilder()
            .setSetDeviceName(SetDeviceName.newBuilder().setName(name))
            .setRequestData(RequestData.newBuilder().setRequestId(messageIndex + 1))
            .build()
        return createBleMessage(cmd.toByteArray())
    }

    fun createAddWifiCredentialsCommand(ssid: String, password: String): ByteArray {
        val cmd = ServerCommandMsg.newBuilder()
            .setAddWifiCredentials(
                AddWifiCredentials.newBuilder()
                    .setSsid(ssid)
                    .setPassword(password)
            )
            .setRequestData(RequestData.newBuilder().setRequestId(messageIndex + 1))
            .build()
        return createBleMessage(cmd.toByteArray())
    }

    fun createConnectToWifiCommand(ssid: String): ByteArray {
        val cmd = ServerCommandMsg.newBuilder()
            .setConnectToWifi(ConnectToWifi.newBuilder().setSsid(ssid))
            .setRequestData(RequestData.newBuilder().setRequestId(messageIndex + 1))
            .build()
        return createBleMessage(cmd.toByteArray())
    }

    fun createDisconnectWifiCommand(): ByteArray {
        val cmd = ServerCommandMsg.newBuilder()
            .setDisconnectWifi(DisconnectWifi.getDefaultInstance())
            .setRequestData(RequestData.newBuilder().setRequestId(messageIndex + 1))
            .build()
        return createBleMessage(cmd.toByteArray())
    }

    fun createFactoryResetCommand(): ByteArray {
        val cmd = ServerCommandMsg.newBuilder()
            .setFactoryResetPendant(FactoryResetPendant.getDefaultInstance())
            .setRequestData(RequestData.newBuilder().setRequestId(messageIndex + 1))
            .build()
        return createBleMessage(cmd.toByteArray())
    }

    // ========================================================================
    // Audio Extraction
    // ========================================================================

    /**
     * Extract audio data from a FlashPage protobuf.
     */
    fun extractAudioFromFlashPage(data: ByteArray): FlashPageAudio {
        val opusData = mutableListOf<Byte>()
        val pcmData = mutableListOf<Byte>()
        val encryptedChunks = mutableListOf<EncryptedChunk>()
        var timestampMs = 0L
        var didStartRecording = false
        var didStopRecording = false
        var numFrames = 0

        try {
            val page = FlashPage.parseFrom(data)
            timestampMs = page.absoluteTimestampMs

            for (chunk in page.chunksList) {
                // Extract audio data
                if (chunk.hasAudioData()) {
                    val audio = chunk.audioData
                    numFrames++

                    // Check for recording status changes in audio data
                    if (audio.didStartRecording) didStartRecording = true
                    if (audio.didStopRecording) didStopRecording = true

                    // Extract unencrypted opus/codec data
                    if (audio.codecBeamformingData.size() > 0) {
                        opusData.addAll(audio.codecBeamformingData.toByteArray().toList())
                    }
                    if (audio.codecManualBeamformingData.size() > 0) {
                        opusData.addAll(audio.codecManualBeamformingData.toByteArray().toList())
                    }

                    // Extract PCM data
                    if (audio.pcmBeamformingData.size() > 0) {
                        pcmData.addAll(audio.pcmBeamformingData.toByteArray().toList())
                    }
                    if (audio.pcmManualBeamformingData.size() > 0) {
                        pcmData.addAll(audio.pcmManualBeamformingData.toByteArray().toList())
                    }

                    // Extract encrypted data
                    if (audio.hasEncryptedCodecBeamformingData()) {
                        val encrypted = audio.encryptedCodecBeamformingData
                        encryptedChunks.add(
                            EncryptedChunk(
                                nonce = encrypted.nonce.toByteArray(),
                                ciphertext = encrypted.ciphertext.toByteArray(),
                                tag = encrypted.tag.toByteArray()
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
            // Failed to parse, return empty result
        }

        return FlashPageAudio(
            timestampMs = timestampMs,
            opusData = opusData.toByteArray(),
            pcmData = pcmData.toByteArray(),
            encryptedData = encryptedChunks,
            didStartRecording = didStartRecording,
            didStopRecording = didStopRecording,
            numFrames = numFrames
        )
    }
}

// ========================================================================
// Response Types (wrapping protobuf types for backward compatibility)
// ========================================================================

/**
 * Sealed class representing different types of responses from the pendant.
 */
sealed class PendantResponse {
    /** Device information response */
    data class DeviceInfo(val info: DeviceInfoMsg) : PendantResponse() {
        // Convenience accessors
        val firmwareVersion: String get() = info.firmwareVersion
        val hardwareVersion: String get() = info.hardwareVersion
        val serialNumber: String get() = info.serialNumber
        val deviceName: String get() = info.deviceName
    }
    
    /** Device status response */
    data class Status(val status: DeviceStatus) : PendantResponse() {
        // Convenience accessors
        val oldestFlashPage: Int get() = status.storageState.oldestFlashPage
        val newestFlashPage: Int get() = status.storageState.newestFlashPage
        val batteryPercent: Int get() = status.batteryStatus.soc
        val isCharging: Boolean get() = status.batteryStatus.state == BatteryState.BATTERY_STATE_CHARGING
        val isRecording: Boolean get() = status.recordingStatus.recordingState == RecordingState.RECORDING_STATE_RECORDING
    }
    
    /** Storage buffer containing flash page data */
    data class StorageBuffer(val buffer: StorageBufferMsg) : PendantResponse() {
        // Convenience accessors
        val index: Int get() = buffer.index
        val flashPageData: ByteArray get() = buffer.flashPage.toByteArray()
        val error: Int get() = buffer.flashPageErrorValue
    }
    
    /** Battery status update */
    data class Battery(val battery: BatteryStatus) : PendantResponse() {
        // Convenience accessors
        val percent: Int get() = battery.soc
        val isCharging: Boolean get() = battery.state == BatteryState.BATTERY_STATE_CHARGING
    }
    
    /** Button press/release event */
    data class Button(val pressed: Boolean) : PendantResponse()
    
    /** Time synchronization response */
    data class TimeSync(val success: Boolean) : PendantResponse()
    
    /** Unknown/unrecognized response */
    data class Unknown(val raw: ByteArray) : PendantResponse() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false
            other as Unknown
            return raw.contentEquals(other.raw)
        }

        override fun hashCode(): Int = raw.contentHashCode()
    }
    
    /** Parse error */
    data class ParseError(val message: String) : PendantResponse()
}

// ========================================================================
// Audio Data Types
// ========================================================================

/**
 * Result of extracting audio from a flash page.
 */
data class FlashPageAudio(
    val timestampMs: Long,
    val opusData: ByteArray,
    val pcmData: ByteArray,
    val encryptedData: List<EncryptedChunk>,
    val didStartRecording: Boolean,
    val didStopRecording: Boolean,
    val numFrames: Int
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as FlashPageAudio
        return timestampMs == other.timestampMs &&
               opusData.contentEquals(other.opusData) &&
               pcmData.contentEquals(other.pcmData) &&
               encryptedData == other.encryptedData &&
               didStartRecording == other.didStartRecording &&
               didStopRecording == other.didStopRecording &&
               numFrames == other.numFrames
    }

    override fun hashCode(): Int {
        var result = timestampMs.hashCode()
        result = 31 * result + opusData.contentHashCode()
        result = 31 * result + pcmData.contentHashCode()
        result = 31 * result + encryptedData.hashCode()
        result = 31 * result + didStartRecording.hashCode()
        result = 31 * result + didStopRecording.hashCode()
        result = 31 * result + numFrames
        return result
    }
}

/**
 * Encrypted audio chunk with nonce, ciphertext, and authentication tag.
 */
data class EncryptedChunk(
    val nonce: ByteArray,
    val ciphertext: ByteArray,
    val tag: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as EncryptedChunk
        return nonce.contentEquals(other.nonce) &&
               ciphertext.contentEquals(other.ciphertext) &&
               tag.contentEquals(other.tag)
    }

    override fun hashCode(): Int {
        var result = nonce.contentHashCode()
        result = 31 * result + ciphertext.contentHashCode()
        result = 31 * result + tag.contentHashCode()
        return result
    }
}
