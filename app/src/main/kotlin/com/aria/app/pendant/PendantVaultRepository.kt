package com.aria.app.pendant

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Repository for saving Pendant recordings to the Obsidian vault.
 * Handles writing raw Opus audio files and creating metadata markdown files
 * in the ARIA/Pendant/ directory structure.
 * 
 * File structure:
 * - ARIA/
 *   - Pendant/
 *     - 2024-12-30_143022_ABC123.opus  (raw audio)
 *     - 2024-12-30_143022_ABC123.md    (metadata)
 */
class PendantVaultRepository(private val context: Context? = null) {

    companion object {
        private const val PENDANT_DIR = "Pendant"
        private const val ARIA_DIR = "ARIA"
        private const val MAX_SESSION_ID_LENGTH = 20
    }

    // Date/time formatters
    private val fileDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val fileTimeFormat = SimpleDateFormat("HHmmss", Locale.US)
    private val iso8601Format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
    private val humanDateTimeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    /**
     * Save a pendant recording to the vault.
     * Creates both .opus file and .md metadata file.
     * 
     * @param vaultUri URI of the vault root directory
     * @param recording The recording data to save
     * @return Result with the filename on success
     */
    suspend fun saveRecording(vaultUri: Uri, recording: PendantRecording): Result<String> {
        val ctx = context ?: return Result.failure(IllegalStateException("Context is required"))
        
        return try {
            val pendantDir = getOrCreatePendantDir(vaultUri)
                ?: return Result.failure(Exception("Cannot create Pendant directory"))

            val filename = generateFilename(recording)
            val mdFilename = generateMetadataFilename(filename)

            // Write opus audio file
            pendantDir.findFile(filename)?.delete()
            val opusFile = pendantDir.createFile("audio/ogg", filename)
                ?: return Result.failure(Exception("Cannot create opus file: $filename"))

            ctx.contentResolver.openOutputStream(opusFile.uri, "wt")?.use { output ->
                output.write(recording.opusData)
            } ?: return Result.failure(Exception("Cannot write to opus file"))

            // Write metadata markdown file
            val metadataContent = createMetadataContent(recording, filename)
            pendantDir.findFile(mdFilename)?.delete()
            val mdFile = pendantDir.createFile("text/markdown", mdFilename)
                ?: return Result.failure(Exception("Cannot create metadata file: $mdFilename"))

            ctx.contentResolver.openOutputStream(mdFile.uri, "wt")?.use { output ->
                output.write(metadataContent.toByteArray(Charsets.UTF_8))
            } ?: return Result.failure(Exception("Cannot write to metadata file"))

            Result.success(filename)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Generate a unique filename for a recording.
     * Format: 2024-12-30_143022_ABC123.opus
     */
    fun generateFilename(recording: PendantRecording): String {
        val date = Date(recording.timestampMs)
        val dateStr = fileDateFormat.format(date)
        val timeStr = fileTimeFormat.format(date)
        val sessionId = recording.sessionId.take(MAX_SESSION_ID_LENGTH)
        return "${dateStr}_${timeStr}_${sessionId}.opus"
    }

    /**
     * Generate the metadata filename from opus filename.
     */
    fun generateMetadataFilename(opusFilename: String): String {
        return opusFilename.replace(".opus", ".md")
    }

    /**
     * Create the metadata markdown content.
     */
    fun createMetadataContent(recording: PendantRecording, filename: String): String {
        val timestamp = Date(recording.timestampMs)
        val syncedAt = Date()

        val durationSeconds = recording.durationMs / 1000
        val durationDisplay = formatDuration(durationSeconds)

        val deviceSerial = recording.deviceSerial ?: "unknown"
        val firmware = recording.firmwareVersion ?: "unknown"
        val pageIndicesStr = recording.pageIndices.joinToString(", ", "[", "]")

        return buildString {
            // YAML frontmatter
            appendLine("---")
            appendLine("type: pendant-recording")
            appendLine("timestamp: ${iso8601Format.format(timestamp)}")
            appendLine("duration_ms: ${recording.durationMs}")
            appendLine("num_frames: ${recording.numFrames}")
            appendLine("device_serial: $deviceSerial")
            appendLine("firmware: $firmware")
            appendLine("flash_pages: $pageIndicesStr")
            appendLine("encrypted: ${recording.wasEncrypted}")
            appendLine("synced_at: ${iso8601Format.format(syncedAt)}")
            appendLine("---")
            appendLine()

            // Human-readable content
            appendLine("# Pendant Recording")
            appendLine()
            appendLine("- **Start**: ${humanDateTimeFormat.format(timestamp)}")
            appendLine("- **Duration**: $durationDisplay")
            appendLine("- **Device**: $deviceSerial (fw $firmware)")
            appendLine("- **Audio**: [[$filename]]")
        }
    }

    /**
     * Format duration in human-readable form.
     */
    private fun formatDuration(totalSeconds: Long): String {
        return when {
            totalSeconds < 60 -> "$totalSeconds seconds"
            totalSeconds < 3600 -> {
                val minutes = totalSeconds / 60
                val seconds = totalSeconds % 60
                if (seconds > 0) "$minutes minutes $seconds seconds" else "$minutes minutes"
            }
            else -> {
                val hours = totalSeconds / 3600
                val minutes = (totalSeconds % 3600) / 60
                val seconds = totalSeconds % 60
                buildString {
                    append("$hours hours")
                    if (minutes > 0) append(" $minutes minutes")
                    if (seconds > 0) append(" $seconds seconds")
                }
            }
        }
    }

    /**
     * Get or create the ARIA/Pendant directory.
     */
    private fun getOrCreatePendantDir(vaultUri: Uri): DocumentFile? {
        val ctx = context ?: return null

        val vaultDir = DocumentFile.fromTreeUri(ctx, vaultUri) ?: return null

        // Create ARIA directory if needed
        val ariaDir = vaultDir.findFile(ARIA_DIR)
            ?: vaultDir.createDirectory(ARIA_DIR)
            ?: return null

        // Create Pendant directory if needed
        return ariaDir.findFile(PENDANT_DIR)
            ?: ariaDir.createDirectory(PENDANT_DIR)
    }

    /**
     * Check if the ARIA/Pendant directory exists.
     */
    fun isPendantFolderPresent(vaultUri: Uri): Boolean {
        val ctx = context ?: return false
        return try {
            val vaultDir = DocumentFile.fromTreeUri(ctx, vaultUri) ?: return false
            val ariaDir = vaultDir.findFile(ARIA_DIR) ?: return false
            ariaDir.findFile(PENDANT_DIR) != null
        } catch (e: Exception) {
            false
        }
    }

    /**
     * List all pendant recordings in the vault.
     * Returns list of opus filenames.
     */
    fun listRecordings(vaultUri: Uri): List<String> {
        val ctx = context ?: return emptyList()
        return try {
            val vaultDir = DocumentFile.fromTreeUri(ctx, vaultUri) ?: return emptyList()
            val ariaDir = vaultDir.findFile(ARIA_DIR) ?: return emptyList()
            val pendantDir = ariaDir.findFile(PENDANT_DIR) ?: return emptyList()

            pendantDir.listFiles()
                .filter { it.name?.endsWith(".opus") == true }
                .mapNotNull { it.name }
                .sorted()
        } catch (e: Exception) {
            emptyList()
        }
    }
}
