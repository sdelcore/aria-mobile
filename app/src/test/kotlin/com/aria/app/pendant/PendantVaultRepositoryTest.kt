package com.aria.app.pendant

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.TimeZone

/**
 * Unit tests for PendantVaultRepository.
 * Tests filename generation, metadata content creation, and formatting.
 */
class PendantVaultRepositoryTest {

    private lateinit var repository: PendantVaultRepository

    @Before
    fun setup() {
        // Create repository without context for unit testing pure functions
        repository = PendantVaultRepository()
    }

    // ========================================================================
    // generateFilename tests
    // ========================================================================

    @Test
    fun `generateFilename creates correct format with date time and session`() {
        // 2024-12-30 14:30:22 EST
        val recording = createTestRecording(
            sessionId = "ABC123",
            timestampMs = 1735584622000L // 2024-12-30T14:30:22-05:00
        )

        val filename = repository.generateFilename(recording)

        // Format: 2024-12-30_143022_ABC123.opus
        assertTrue("Filename should end with .opus", filename.endsWith(".opus"))
        assertTrue("Filename should contain session ID", filename.contains("ABC123"))
        assertTrue("Filename should contain date", filename.contains("2024-12-30"))
        assertTrue("Filename should match pattern", 
            filename.matches(Regex("""\d{4}-\d{2}-\d{2}_\d{6}_\w+\.opus""")))
    }

    @Test
    fun `generateFilename uses timestamp for date`() {
        // Different timestamp - 2024-06-15 09:15:30
        val recording = createTestRecording(
            sessionId = "XYZ789",
            timestampMs = 1718446530000L // 2024-06-15T09:15:30-04:00 EDT
        )

        val filename = repository.generateFilename(recording)

        assertTrue("Filename should contain June date", filename.contains("2024-06-15"))
        assertTrue("Filename should contain session ID", filename.contains("XYZ789"))
    }

    @Test
    fun `generateFilename truncates long session IDs`() {
        val longSessionId = "A".repeat(100)
        val recording = createTestRecording(sessionId = longSessionId)

        val filename = repository.generateFilename(recording)

        // Filename should not be excessively long
        assertTrue("Filename should be reasonable length", filename.length < 100)
    }

    // ========================================================================
    // createMetadataContent tests
    // ========================================================================

    @Test
    fun `createMetadataContent includes all required frontmatter fields`() {
        val recording = createTestRecording(
            sessionId = "ABC123",
            timestampMs = 1735584622000L,
            durationMs = 45230,
            numFrames = 2261,
            deviceSerial = "ABC123456",
            firmwareVersion = "1.2.3",
            pageIndices = listOf(1042, 1043, 1044),
            wasEncrypted = true
        )
        val filename = "2024-12-30_143022_ABC123.opus"

        val content = repository.createMetadataContent(recording, filename)

        // Check frontmatter exists
        assertTrue("Should have frontmatter delimiters", content.startsWith("---\n"))
        assertTrue("Should have closing frontmatter", content.contains("\n---\n"))

        // Check required fields
        assertTrue("Should have type field", content.contains("type: pendant-recording"))
        assertTrue("Should have timestamp field", content.contains("timestamp:"))
        assertTrue("Should have duration_ms field", content.contains("duration_ms: 45230"))
        assertTrue("Should have num_frames field", content.contains("num_frames: 2261"))
        assertTrue("Should have device_serial field", content.contains("device_serial: ABC123456"))
        assertTrue("Should have firmware field", content.contains("firmware: 1.2.3"))
        assertTrue("Should have flash_pages field", content.contains("flash_pages: [1042, 1043, 1044]"))
        assertTrue("Should have encrypted field", content.contains("encrypted: true"))
        assertTrue("Should have synced_at field", content.contains("synced_at:"))
    }

    @Test
    fun `createMetadataContent formats duration correctly in seconds`() {
        val recording = createTestRecording(durationMs = 45230)
        val filename = "test.opus"

        val content = repository.createMetadataContent(recording, filename)

        // 45230ms = 45 seconds
        assertTrue("Should show duration as 45 seconds", content.contains("45 seconds"))
    }

    @Test
    fun `createMetadataContent formats duration for longer recordings`() {
        val recording = createTestRecording(durationMs = 125000) // 2 minutes 5 seconds
        val filename = "test.opus"

        val content = repository.createMetadataContent(recording, filename)

        // Should show "2 minutes 5 seconds" or similar
        assertTrue("Should format longer durations", 
            content.contains("2 minutes") || content.contains("2m") || content.contains("125 seconds"))
    }

    @Test
    fun `createMetadataContent formats timestamp in ISO 8601`() {
        // Use a fixed timezone for testing
        val recording = createTestRecording(timestampMs = 1735584622000L)
        val filename = "test.opus"

        val content = repository.createMetadataContent(recording, filename)

        // Should contain ISO 8601 timestamp with timezone
        assertTrue("Should have ISO 8601 timestamp format",
            content.contains(Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}""")))
    }

    @Test
    fun `createMetadataContent includes wiki-link to audio file`() {
        val recording = createTestRecording()
        val filename = "2024-12-30_143022_ABC123.opus"

        val content = repository.createMetadataContent(recording, filename)

        // Should have Obsidian wiki-link format
        assertTrue("Should have wiki-link to audio", 
            content.contains("[[2024-12-30_143022_ABC123.opus]]"))
    }

    @Test
    fun `createMetadataContent includes header and human readable info`() {
        val recording = createTestRecording(
            timestampMs = 1735584622000L,
            durationMs = 45230,
            deviceSerial = "ABC123456",
            firmwareVersion = "1.2.3"
        )
        val filename = "2024-12-30_143022_ABC123.opus"

        val content = repository.createMetadataContent(recording, filename)

        // Should have header
        assertTrue("Should have Pendant Recording header", content.contains("# Pendant Recording"))
        
        // Should have human-readable bullet points
        assertTrue("Should have Start bullet", content.contains("- **Start**:"))
        assertTrue("Should have Duration bullet", content.contains("- **Duration**:"))
        assertTrue("Should have Device bullet", content.contains("- **Device**:"))
        assertTrue("Should have Audio bullet", content.contains("- **Audio**:"))
    }

    @Test
    fun `createMetadataContent handles null device serial`() {
        val recording = createTestRecording(deviceSerial = null)
        val filename = "test.opus"

        val content = repository.createMetadataContent(recording, filename)

        // Should handle null gracefully
        assertTrue("Should have device_serial field", 
            content.contains("device_serial:") || content.contains("device_serial: null") || 
            content.contains("device_serial: unknown"))
    }

    @Test
    fun `createMetadataContent handles null firmware version`() {
        val recording = createTestRecording(firmwareVersion = null)
        val filename = "test.opus"

        val content = repository.createMetadataContent(recording, filename)

        // Should handle null gracefully
        assertTrue("Should have firmware field",
            content.contains("firmware:") || content.contains("firmware: null") ||
            content.contains("firmware: unknown"))
    }

    @Test
    fun `createMetadataContent handles empty page indices`() {
        val recording = createTestRecording(pageIndices = emptyList())
        val filename = "test.opus"

        val content = repository.createMetadataContent(recording, filename)

        // Should handle empty list
        assertTrue("Should have flash_pages field", content.contains("flash_pages: []"))
    }

    @Test
    fun `createMetadataContent encrypted false when not encrypted`() {
        val recording = createTestRecording(wasEncrypted = false)
        val filename = "test.opus"

        val content = repository.createMetadataContent(recording, filename)

        assertTrue("Should show encrypted: false", content.contains("encrypted: false"))
    }

    // ========================================================================
    // generateMetadataFilename tests
    // ========================================================================

    @Test
    fun `generateMetadataFilename replaces opus with md extension`() {
        val opusFilename = "2024-12-30_143022_ABC123.opus"

        val mdFilename = repository.generateMetadataFilename(opusFilename)

        assertEquals("2024-12-30_143022_ABC123.md", mdFilename)
    }

    // ========================================================================
    // Helper functions
    // ========================================================================

    private fun createTestRecording(
        sessionId: String = "TEST123",
        timestampMs: Long = 1735584622000L,
        durationMs: Long = 45230,
        opusData: ByteArray = ByteArray(1000),
        numFrames: Int = 2261,
        deviceSerial: String? = "DEVICE001",
        firmwareVersion: String? = "1.0.0",
        pageIndices: List<Int> = listOf(1, 2, 3),
        wasEncrypted: Boolean = true
    ): PendantRecording {
        return PendantRecording(
            sessionId = sessionId,
            timestampMs = timestampMs,
            durationMs = durationMs,
            opusData = opusData,
            numFrames = numFrames,
            deviceSerial = deviceSerial,
            firmwareVersion = firmwareVersion,
            pageIndices = pageIndices,
            wasEncrypted = wasEncrypted
        )
    }
}
