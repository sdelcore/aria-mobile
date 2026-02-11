package com.aria.app.pendant

import com.aria.app.pendant.proto.*
import com.google.protobuf.ByteString
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Unit tests for PendantProtocol.
 * Uses real protobuf serialization/parsing.
 */
class PendantProtocolTest {

    private lateinit var protocol: PendantProtocol

    @Before
    fun setUp() {
        protocol = PendantProtocol()
    }

    // ========================================================================
    // BLE Message Fragmentation Tests
    // ========================================================================

    @Test
    fun `createBleMessages returns single message for small payload`() {
        // Given a payload smaller than MAX_FRAGMENT_SIZE (256 bytes)
        val payload = ByteArray(100) { it.toByte() }

        // When we create BLE messages
        val messages = protocol.createBleMessages(payload)

        // Then we get exactly one message
        assertEquals(1, messages.size)

        // And the message contains the full payload with correct metadata
        val bleMsg = BLEMessageFromNativeToPendant.parseFrom(messages[0])
        assertEquals(0, bleMsg.bleFragmentSeq)
        assertEquals(1, bleMsg.numFragments)
        assertArrayEquals(payload, bleMsg.payload.toByteArray())
    }

    @Test
    fun `createBleMessages fragments large payloads correctly`() {
        // Given a payload larger than MAX_FRAGMENT_SIZE
        // 600 bytes should result in 3 fragments (256 + 256 + 88)
        val payload = ByteArray(600) { it.toByte() }

        // When we create BLE messages
        val messages = protocol.createBleMessages(payload)

        // Then we get 3 fragments
        assertEquals(3, messages.size)

        // And each fragment has correct metadata
        val msg0 = BLEMessageFromNativeToPendant.parseFrom(messages[0])
        val msg1 = BLEMessageFromNativeToPendant.parseFrom(messages[1])
        val msg2 = BLEMessageFromNativeToPendant.parseFrom(messages[2])

        // All have the same index
        assertEquals(msg0.index, msg1.index)
        assertEquals(msg1.index, msg2.index)

        // Fragment sequences are 0, 1, 2
        assertEquals(0, msg0.bleFragmentSeq)
        assertEquals(1, msg1.bleFragmentSeq)
        assertEquals(2, msg2.bleFragmentSeq)

        // All report 3 total fragments
        assertEquals(3, msg0.numFragments)
        assertEquals(3, msg1.numFragments)
        assertEquals(3, msg2.numFragments)

        // Fragment sizes are correct
        assertEquals(256, msg0.payload.size())
        assertEquals(256, msg1.payload.size())
        assertEquals(88, msg2.payload.size())

        // Reassembled payload matches original
        val reassembled = msg0.payload.toByteArray() + 
                          msg1.payload.toByteArray() + 
                          msg2.payload.toByteArray()
        assertArrayEquals(payload, reassembled)
    }

    @Test
    fun `createBleMessages increments message index`() {
        val payload1 = ByteArray(10)
        val payload2 = ByteArray(10)

        val messages1 = protocol.createBleMessages(payload1)
        val messages2 = protocol.createBleMessages(payload2)

        val msg1 = BLEMessageFromNativeToPendant.parseFrom(messages1[0])
        val msg2 = BLEMessageFromNativeToPendant.parseFrom(messages2[0])

        assertEquals(msg1.index + 1, msg2.index)
    }

    // ========================================================================
    // BLE Message Parsing/Reassembly Tests
    // ========================================================================

    @Test
    fun `parseBleMessage returns payload for single-fragment message`() {
        // Given a single-fragment BLE message
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        val bleMsg = BLEMessageFromPendantToNative.newBuilder()
            .setIndex(0)
            .setBleFragmentSeq(0)
            .setNumFragments(1)
            .setPayload(ByteString.copyFrom(payload))
            .build()

        // When we parse it
        val result = protocol.parseBleMessage(bleMsg.toByteArray())

        // Then we get the payload back
        assertNotNull(result)
        assertArrayEquals(payload, result)
    }

    @Test
    fun `parseBleMessage reassembles fragmented messages`() {
        // Given a 3-fragment message
        val fullPayload = ByteArray(300) { it.toByte() }
        val fragment0 = fullPayload.copyOfRange(0, 100)
        val fragment1 = fullPayload.copyOfRange(100, 200)
        val fragment2 = fullPayload.copyOfRange(200, 300)

        val msgIndex = 42

        // When we parse fragments out of order (0, 2, 1)
        val msg0 = BLEMessageFromPendantToNative.newBuilder()
            .setIndex(msgIndex)
            .setBleFragmentSeq(0)
            .setNumFragments(3)
            .setPayload(ByteString.copyFrom(fragment0))
            .build()

        val msg2 = BLEMessageFromPendantToNative.newBuilder()
            .setIndex(msgIndex)
            .setBleFragmentSeq(2)
            .setNumFragments(3)
            .setPayload(ByteString.copyFrom(fragment2))
            .build()

        val msg1 = BLEMessageFromPendantToNative.newBuilder()
            .setIndex(msgIndex)
            .setBleFragmentSeq(1)
            .setNumFragments(3)
            .setPayload(ByteString.copyFrom(fragment1))
            .build()

        // First two fragments return null (incomplete)
        val result0 = protocol.parseBleMessage(msg0.toByteArray())
        val result2 = protocol.parseBleMessage(msg2.toByteArray())
        assertNull(result0)
        assertNull(result2)

        // Last fragment returns complete payload
        val result1 = protocol.parseBleMessage(msg1.toByteArray())
        assertNotNull(result1)
        assertArrayEquals(fullPayload, result1)
    }

    @Test
    fun `parseBleMessage returns null for invalid data`() {
        val result = protocol.parseBleMessage(byteArrayOf(0xFF.toByte(), 0xFF.toByte()))
        assertNull(result)
    }

    // ========================================================================
    // Command Creation Tests
    // ========================================================================

    @Test
    fun `createGetDeviceInfoCommand creates valid protobuf`() {
        // When we create a device info command
        val cmdBytes = protocol.createGetDeviceInfoCommand()

        // Then we can parse the BLE message
        val bleMsg = BLEMessageFromNativeToPendant.parseFrom(cmdBytes)
        assertEquals(1, bleMsg.numFragments)

        // And the payload contains a ServerCommandMsg with get_device_info
        val serverCmd = ServerCommandMsg.parseFrom(bleMsg.payload)
        assertTrue(serverCmd.hasGetDeviceInfo())
        assertTrue(serverCmd.hasRequestData())
    }

    @Test
    fun `createGetDeviceStatusCommand creates valid protobuf`() {
        val cmdBytes = protocol.createGetDeviceStatusCommand()

        val bleMsg = BLEMessageFromNativeToPendant.parseFrom(cmdBytes)
        val serverCmd = ServerCommandMsg.parseFrom(bleMsg.payload)
        
        assertTrue(serverCmd.hasGetDeviceStatus())
        assertTrue(serverCmd.hasRequestData())
    }

    @Test
    fun `createDownloadFlashPagesCommand creates valid protobuf with batch mode`() {
        val cmdBytes = protocol.createDownloadFlashPagesCommand(batch = true)

        val bleMsg = BLEMessageFromNativeToPendant.parseFrom(cmdBytes)
        val serverCmd = ServerCommandMsg.parseFrom(bleMsg.payload)
        
        assertTrue(serverCmd.hasDownloadFlashPages())
        assertTrue(serverCmd.downloadFlashPages.batchModeEnabled)
    }

    @Test
    fun `createSetCurrentTimeCommand sets timestamp correctly`() {
        val timestamp = 1704067200000L // 2024-01-01 00:00:00 UTC

        val cmdBytes = protocol.createSetCurrentTimeCommand(timestamp)

        val bleMsg = BLEMessageFromNativeToPendant.parseFrom(cmdBytes)
        val serverCmd = ServerCommandMsg.parseFrom(bleMsg.payload)
        
        assertTrue(serverCmd.hasSetCurrentTime())
        assertEquals(timestamp, serverCmd.setCurrentTime.timestampMs)
    }

    @Test
    fun `createSetServerPublicKeyCommand includes public key`() {
        val publicKey = ByteArray(32) { it.toByte() }

        val cmdBytes = protocol.createSetServerPublicKeyCommand(publicKey)

        val bleMsg = BLEMessageFromNativeToPendant.parseFrom(cmdBytes)
        val serverCmd = ServerCommandMsg.parseFrom(bleMsg.payload)
        
        assertTrue(serverCmd.hasSetAudioEncryptionServerPublicKey())
        assertArrayEquals(publicKey, serverCmd.setAudioEncryptionServerPublicKey.publicKey.toByteArray())
    }

    @Test
    fun `createClearStorageCommand creates valid protobuf`() {
        val cmdBytes = protocol.createClearStorageCommand()

        val bleMsg = BLEMessageFromNativeToPendant.parseFrom(cmdBytes)
        val serverCmd = ServerCommandMsg.parseFrom(bleMsg.payload)
        
        assertTrue(serverCmd.hasClearPendantStorage())
    }

    // ========================================================================
    // Response Parsing Tests
    // ========================================================================

    @Test
    fun `parseResponse handles DeviceInfo correctly`() {
        // Given a PendantAllMsg with device info
        val deviceInfo = DeviceInfoMsg.newBuilder()
            .setFirmwareVersion("1.2.3")
            .setHardwareVersion("2.0")
            .setSerialNumber("ABC123")
            .setDeviceName("Test Pendant")
            .build()

        val msg = PendantAllMsg.newBuilder()
            .setDeviceInfo(deviceInfo)
            .build()

        // When we parse the response
        val response = protocol.parseResponse(msg.toByteArray())

        // Then we get a DeviceInfo response with correct data
        assertTrue(response is PendantResponse.DeviceInfo)
        val info = response as PendantResponse.DeviceInfo
        assertEquals("1.2.3", info.firmwareVersion)
        assertEquals("2.0", info.hardwareVersion)
        assertEquals("ABC123", info.serialNumber)
        assertEquals("Test Pendant", info.deviceName)
    }

    @Test
    fun `parseResponse handles DeviceStatus correctly`() {
        // Given a PendantAllMsg with device status
        val storageState = StorageState.newBuilder()
            .setOldestFlashPage(100)
            .setNewestFlashPage(200)
            .build()

        val batteryStatus = BatteryStatus.newBuilder()
            .setSoc(75)
            .setState(BatteryState.BATTERY_STATE_CHARGING)
            .build()

        val recordingStatus = DeviceRecordingStatus.newBuilder()
            .setRecordingState(RecordingState.RECORDING_STATE_RECORDING)
            .build()

        val deviceStatus = DeviceStatus.newBuilder()
            .setStorageState(storageState)
            .setBatteryStatus(batteryStatus)
            .setRecordingStatus(recordingStatus)
            .build()

        val msg = PendantAllMsg.newBuilder()
            .setDeviceStatus(deviceStatus)
            .build()

        // When we parse the response
        val response = protocol.parseResponse(msg.toByteArray())

        // Then we get a Status response with correct data
        assertTrue(response is PendantResponse.Status)
        val status = response as PendantResponse.Status
        assertEquals(100, status.oldestFlashPage)
        assertEquals(200, status.newestFlashPage)
        assertEquals(75, status.batteryPercent)
        assertTrue(status.isCharging)
        assertTrue(status.isRecording)
    }

    @Test
    fun `parseResponse handles StorageBuffer correctly`() {
        // Given a PendantAllMsg with storage buffer
        val flashPageData = ByteArray(1024) { it.toByte() }
        val storageBuffer = StorageBufferMsg.newBuilder()
            .setIndex(42)
            .setFlashPage(ByteString.copyFrom(flashPageData))
            .setFlashPageErrorValue(0) // No error
            .build()

        val msg = PendantAllMsg.newBuilder()
            .setStorageBuffer(storageBuffer)
            .build()

        // When we parse the response
        val response = protocol.parseResponse(msg.toByteArray())

        // Then we get a StorageBuffer response
        assertTrue(response is PendantResponse.StorageBuffer)
        val buffer = response as PendantResponse.StorageBuffer
        assertEquals(42, buffer.index)
        assertArrayEquals(flashPageData, buffer.flashPageData)
        assertEquals(0, buffer.error)
    }

    @Test
    fun `parseResponse handles Battery correctly`() {
        val batteryStatus = BatteryStatus.newBuilder()
            .setSoc(50)
            .setState(BatteryState.BATTERY_STATE_DISCHARGING)
            .build()

        val msg = PendantAllMsg.newBuilder()
            .setBatteryStatus(batteryStatus)
            .build()

        val response = protocol.parseResponse(msg.toByteArray())

        assertTrue(response is PendantResponse.Battery)
        val battery = response as PendantResponse.Battery
        assertEquals(50, battery.percent)
        assertFalse(battery.isCharging)
    }

    @Test
    fun `parseResponse handles TimeResponse correctly`() {
        val timeResponse = SetCurrentTimeResponse.newBuilder()
            .setSuccess(true)
            .build()

        val msg = PendantAllMsg.newBuilder()
            .setSetCurrentTimeResponse(timeResponse)
            .build()

        val response = protocol.parseResponse(msg.toByteArray())

        assertTrue(response is PendantResponse.TimeSync)
        assertTrue((response as PendantResponse.TimeSync).success)
    }

    @Test
    fun `parseResponse returns ParseError for invalid data`() {
        val response = protocol.parseResponse(byteArrayOf(0xFF.toByte(), 0xFF.toByte()))

        assertTrue(response is PendantResponse.ParseError)
    }

    @Test
    fun `parseResponse returns Unknown for unrecognized message type`() {
        // Empty PendantAllMsg (no content set)
        val msg = PendantAllMsg.newBuilder().build()

        val response = protocol.parseResponse(msg.toByteArray())

        assertTrue(response is PendantResponse.Unknown)
    }

    // ========================================================================
    // Audio Extraction Tests
    // ========================================================================

    @Test
    fun `extractAudioFromFlashPage extracts opus data`() {
        // Given a FlashPage with audio data
        val opusData = ByteArray(160) { it.toByte() }
        
        val audioData = PendantAudioData.newBuilder()
            .setCodecType(CodecType.CODEC_TYPE_OPUS)
            .setCodecBeamformingData(ByteString.copyFrom(opusData))
            .build()

        val chunk = Chunk.newBuilder()
            .setTimeOffsetMs(100)
            .setAudioData(audioData)
            .build()

        val flashPage = FlashPage.newBuilder()
            .setAbsoluteTimestampMs(1704067200000L)
            .addChunks(chunk)
            .build()

        // When we extract audio
        val result = protocol.extractAudioFromFlashPage(flashPage.toByteArray())

        // Then we get the opus data
        assertEquals(1704067200000L, result.timestampMs)
        assertArrayEquals(opusData, result.opusData)
    }

    @Test
    fun `extractAudioFromFlashPage handles encrypted data`() {
        // Given a FlashPage with encrypted audio
        val nonce = ByteArray(12) { (it + 1).toByte() }
        val ciphertext = ByteArray(160) { (it + 10).toByte() }
        val tag = ByteArray(16) { (it + 20).toByte() }

        val encryptedBytes = EncryptedBytes.newBuilder()
            .setNonce(ByteString.copyFrom(nonce))
            .setCiphertext(ByteString.copyFrom(ciphertext))
            .setTag(ByteString.copyFrom(tag))
            .build()

        val audioData = PendantAudioData.newBuilder()
            .setCodecType(CodecType.CODEC_TYPE_OPUS)
            .setEncryptedCodecBeamformingData(encryptedBytes)
            .build()

        val chunk = Chunk.newBuilder()
            .setAudioData(audioData)
            .build()

        val flashPage = FlashPage.newBuilder()
            .setAbsoluteTimestampMs(1704067200000L)
            .addChunks(chunk)
            .build()

        // When we extract audio
        val result = protocol.extractAudioFromFlashPage(flashPage.toByteArray())

        // Then we get the encrypted chunks
        assertEquals(1, result.encryptedData.size)
        val encryptedChunk = result.encryptedData[0]
        assertArrayEquals(nonce, encryptedChunk.nonce)
        assertArrayEquals(ciphertext, encryptedChunk.ciphertext)
        assertArrayEquals(tag, encryptedChunk.tag)
    }

    @Test
    fun `extractAudioFromFlashPage detects recording start and stop`() {
        // Given a FlashPage with audio data that has recording start/stop flags
        val audioDataStart = PendantAudioData.newBuilder()
            .setCodecType(CodecType.CODEC_TYPE_OPUS)
            .setDidStartRecording(true)
            .build()

        val audioDataStop = PendantAudioData.newBuilder()
            .setCodecType(CodecType.CODEC_TYPE_OPUS)
            .setDidStopRecording(true)
            .build()

        val flashPage = FlashPage.newBuilder()
            .setAbsoluteTimestampMs(1704067200000L)
            .addChunks(Chunk.newBuilder().setAudioData(audioDataStart).build())
            .addChunks(Chunk.newBuilder().setAudioData(audioDataStop).build())
            .build()

        // When we extract audio
        val result = protocol.extractAudioFromFlashPage(flashPage.toByteArray())

        // Then we detect the recording state changes
        assertTrue(result.didStartRecording)
        assertTrue(result.didStopRecording)
    }

    @Test
    fun `extractAudioFromFlashPage counts audio frames`() {
        // Given a FlashPage with multiple audio chunks
        val audioData = PendantAudioData.newBuilder()
            .setCodecType(CodecType.CODEC_TYPE_OPUS)
            .setCodecBeamformingData(ByteString.copyFrom(ByteArray(80)))
            .build()

        val flashPage = FlashPage.newBuilder()
            .setAbsoluteTimestampMs(1704067200000L)
            .addChunks(Chunk.newBuilder().setAudioData(audioData).build())
            .addChunks(Chunk.newBuilder().setAudioData(audioData).build())
            .addChunks(Chunk.newBuilder().setAudioData(audioData).build())
            .build()

        // When we extract audio
        val result = protocol.extractAudioFromFlashPage(flashPage.toByteArray())

        // Then we count the frames
        assertEquals(3, result.numFrames)
    }

    @Test
    fun `extractAudioFromFlashPage handles empty flash page`() {
        val flashPage = FlashPage.newBuilder()
            .setAbsoluteTimestampMs(1704067200000L)
            .build()

        val result = protocol.extractAudioFromFlashPage(flashPage.toByteArray())

        assertEquals(1704067200000L, result.timestampMs)
        assertEquals(0, result.opusData.size)
        assertEquals(0, result.encryptedData.size)
        assertEquals(0, result.numFrames)
        assertFalse(result.didStartRecording)
        assertFalse(result.didStopRecording)
    }

    @Test
    fun `extractAudioFromFlashPage handles invalid data gracefully`() {
        val result = protocol.extractAudioFromFlashPage(byteArrayOf(0xFF.toByte(), 0xFF.toByte()))

        assertEquals(0L, result.timestampMs)
        assertEquals(0, result.opusData.size)
    }
}
