package com.aria.app.pendant

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.aria.app.pendant.proto.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*

/**
 * Orchestrates the sync flow for Limitless Pendant:
 * 1. Get device status (flash page range)
 * 2. Start batch download
 * 3. Collect StorageBuffer responses
 * 4. Parse FlashPage, extract audio
 * 5. Decrypt if encrypted
 * 6. Group by recording session (did_start_recording/did_stop_recording)
 * 7. Save to vault via PendantRepository
 * 8. Clear pendant storage after successful sync
 */
class PendantSyncManager(
    private val context: Context,
    private val repository: PendantRepository,
    private val protocol: PendantProtocol,
    private val crypto: PendantCrypto
) {
    companion object {
        private const val TAG = "PendantSyncManager"
        private const val DOWNLOAD_TIMEOUT_MS = 300_000L // 5 minutes max for download
        private const val PAGE_TIMEOUT_MS = 10_000L // 10 seconds per page
    }

    private val _syncProgress = MutableStateFlow<SyncProgress?>(null)
    val syncProgress: StateFlow<SyncProgress?> = _syncProgress.asStateFlow()

    private val _lastSyncResult = MutableStateFlow<SyncResult?>(null)
    val lastSyncResult: StateFlow<SyncResult?> = _lastSyncResult.asStateFlow()

    private var syncJob: Job? = null
    private var isCancelled = false

    /**
     * Perform a full sync with the pendant.
     * Downloads all flash pages, extracts recordings, saves to vault, clears storage.
     */
    suspend fun sync(vaultUri: Uri): Result<SyncResult> = withContext(Dispatchers.IO) {
        if (syncJob?.isActive == true) {
            return@withContext Result.failure(IllegalStateException("Sync already in progress"))
        }

        isCancelled = false
        _syncProgress.value = SyncProgress(
            currentPage = 0,
            totalPages = 0,
            recordingsSaved = 0,
            bytesTransferred = 0
        )

        try {
            Log.d(TAG, "Starting pendant sync...")

            // Step 1: Sync time first
            repository.syncTime().onFailure {
                Log.w(TAG, "Time sync failed: ${it.message}")
            }

            // Step 2: Get device status to determine page range
            val statusResult = repository.getDeviceStatus()
            if (statusResult.isFailure) {
                return@withContext Result.failure(statusResult.exceptionOrNull() 
                    ?: Exception("Failed to get device status"))
            }

            val status = statusResult.getOrThrow()
            val storageState = status.storageState
            val oldestPage = storageState.oldestFlashPage
            val newestPage = storageState.newestFlashPage
            val totalPages = if (newestPage >= oldestPage) {
                newestPage - oldestPage + 1
            } else {
                0
            }

            Log.d(TAG, "Device has pages $oldestPage to $newestPage ($totalPages total)")

            if (totalPages <= 0) {
                Log.d(TAG, "No pages to sync")
                val result = SyncResult(
                    recordingsSaved = 0,
                    totalPages = 0,
                    filenames = emptyList(),
                    errors = emptyList()
                )
                _lastSyncResult.value = result
                _syncProgress.value = null
                return@withContext Result.success(result)
            }

            _syncProgress.value = SyncProgress(
                currentPage = 0,
                totalPages = totalPages,
                recordingsSaved = 0,
                bytesTransferred = 0
            )

            // Step 3: Get device info for metadata
            val deviceInfo = repository.getDeviceInfo().getOrNull()?.let { info ->
                PendantDeviceInfo(
                    address = "",
                    name = info.deviceName,
                    serialNumber = info.serialNumber,
                    firmwareVersion = info.firmwareVersion,
                    hardwareVersion = info.hardwareVersion
                )
            }

            // Step 4: Download and process pages
            val filenames = downloadAndProcessPages(oldestPage, newestPage, vaultUri, deviceInfo)

            // Step 5: Clear storage after successful sync
            if (filenames.isNotEmpty() && !isCancelled) {
                Log.d(TAG, "Clearing pendant storage after successful sync...")
                repository.clearStorage().onFailure {
                    Log.w(TAG, "Failed to clear storage: ${it.message}")
                }
            }

            val result = SyncResult(
                recordingsSaved = filenames.size,
                totalPages = totalPages,
                filenames = filenames,
                errors = emptyList()
            )
            _lastSyncResult.value = result
            _syncProgress.value = null

            Log.d(TAG, "Sync complete: ${filenames.size} recordings saved")
            Result.success(result)

        } catch (e: CancellationException) {
            Log.d(TAG, "Sync cancelled")
            _syncProgress.value = null
            Result.failure(e)
        } catch (e: Exception) {
            Log.e(TAG, "Sync failed: ${e.message}", e)
            _syncProgress.value = null
            Result.failure(e)
        }
    }

    /**
     * Cancel ongoing sync.
     */
    fun cancelSync() {
        Log.d(TAG, "Cancelling sync...")
        isCancelled = true
        syncJob?.cancel()
        syncJob = null
        _syncProgress.value = null
    }

    /**
     * Download flash pages and process them into recordings.
     * Each recording session (separated by start/stop events or time gaps)
     * becomes a separate file.
     */
    private suspend fun downloadAndProcessPages(
        oldestPage: Int,
        newestPage: Int,
        vaultUri: Uri,
        deviceInfo: PendantDeviceInfo?
    ): List<String> {
        val savedFilenames = mutableListOf<String>()
        val errors = mutableListOf<String>()
        var bytesTransferred = 0L
        val totalPages = newestPage - oldestPage + 1

        Log.d(TAG, "Starting batch download...")

        try {
            withTimeout(DOWNLOAD_TIMEOUT_MS) {
                val downloadResult = repository.downloadAudio(expectedPages = totalPages) { progress ->
                    _syncProgress.value = SyncProgress(
                        currentPage = (progress * totalPages).toInt(),
                        totalPages = totalPages,
                        recordingsSaved = savedFilenames.size,
                        bytesTransferred = bytesTransferred
                    )
                }

                if (downloadResult.isSuccess) {
                    val result = downloadResult.getOrThrow()

                    Log.d(TAG, "Download returned ${result.sessions.size} recording session(s)")

                    // Save each session as a separate file
                    for (session in result.sessions) {
                        val audioData = if (session.opusData.isNotEmpty()) {
                            session.opusData
                        } else {
                            session.pcmData
                        }

                        if (audioData.isEmpty()) {
                            Log.d(TAG, "Skipping empty session ${session.sessionIndex}")
                            continue
                        }

                        val isOpus = session.opusData.isNotEmpty()

                        // Use recording timestamp if valid, otherwise fall back to download time
                        val timestamp = if (PendantProtocol.isValidTimestamp(session.startTimestampMs)) {
                            session.startTimestampMs
                        } else {
                            Log.w(TAG, "Session ${session.sessionIndex} has invalid timestamp " +
                                    "(${session.startTimestampMs}), using download time instead")
                            System.currentTimeMillis()
                        }

                        // Save to vault
                        val filename = saveRecordingToVault(
                            vaultUri = vaultUri,
                            audioData = audioData,
                            timestampMs = timestamp,
                            isOpus = isOpus,
                            deviceSerial = deviceInfo?.serialNumber,
                            sessionIndex = session.sessionIndex
                        )

                        if (filename != null) {
                            savedFilenames.add(filename)
                            bytesTransferred += audioData.size
                            Log.d(TAG, "Saved recording session ${session.sessionIndex}: $filename")
                        }
                    }
                } else {
                    val error = downloadResult.exceptionOrNull()?.message ?: "Download failed"
                    errors.add(error)
                    Log.e(TAG, "Download failed: $error")
                }
            }
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "Download timed out")
            errors.add("Download timed out")
        }

        return savedFilenames
    }

    /**
     * Save a recording to the vault's ARIA/Pendant directory.
     * @param sessionIndex Optional session index to ensure unique filenames when multiple
     *                     sessions have the same timestamp (only added if > 0)
     */
    private fun saveRecordingToVault(
        vaultUri: Uri,
        audioData: ByteArray,
        timestampMs: Long,
        isOpus: Boolean,
        deviceSerial: String?,
        sessionIndex: Int = 0
    ): String? {
        try {
            val vaultDir = DocumentFile.fromTreeUri(context, vaultUri)
                ?: throw IllegalStateException("Cannot access vault")

            // Get or create ARIA directory
            val ariaDir = vaultDir.findFile("ARIA")
                ?: vaultDir.createDirectory("ARIA")
                ?: throw IllegalStateException("Cannot create ARIA directory")

            // Get or create Pendant directory (for pendant recordings)
            val pendantDir = ariaDir.findFile("Pendant")
                ?: ariaDir.createDirectory("Pendant")
                ?: throw IllegalStateException("Cannot create Pendant directory")

            // Generate filename with timestamp
            val dateFormat = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US)
            val date = Date(timestampMs)
            val extension = if (isOpus) "opus" else "pcm"
            val serialSuffix = deviceSerial?.let { "_${it.takeLast(4)}" } ?: ""
            // Add session suffix only if there are multiple sessions (sessionIndex > 0)
            val sessionSuffix = if (sessionIndex > 0) "_s$sessionIndex" else ""
            val filename = "${dateFormat.format(date)}${serialSuffix}${sessionSuffix}.$extension"

            // Check if file already exists and delete it
            pendantDir.findFile(filename)?.delete()

            // Determine mime type
            val mimeType = if (isOpus) "audio/opus" else "audio/pcm"

            // Create the file
            val targetFile = pendantDir.createFile(mimeType, filename)
                ?: throw IllegalStateException("Cannot create recording file")

            // Write the audio data
            context.contentResolver.openOutputStream(targetFile.uri)?.use { output ->
                output.write(audioData)
            } ?: throw IllegalStateException("Cannot open output stream")

            Log.d(TAG, "Saved recording to vault: $filename (${audioData.size} bytes)")
            return filename

        } catch (e: Exception) {
            Log.e(TAG, "Failed to save recording to vault: ${e.message}", e)
            return null
        }
    }

    /**
     * Decrypt audio data if encrypted.
     */
    private fun decryptAudioIfNeeded(
        encryptedData: EncryptedBytes?,
        plainData: ByteArray
    ): ByteArray {
        if (encryptedData != null && encryptedData.ciphertext.size() > 0) {
            val decrypted = crypto.decryptAudio(
                nonce = encryptedData.nonce.toByteArray(),
                ciphertext = encryptedData.ciphertext.toByteArray(),
                tag = encryptedData.tag.toByteArray()
            )
            if (decrypted != null) {
                return decrypted
            }
            Log.w(TAG, "Decryption failed, using empty data")
            return ByteArray(0)
        }
        return plainData
    }
}

/**
 * Result of a sync operation.
 */
data class SyncResult(
    /** Number of recordings successfully saved */
    val recordingsSaved: Int,
    /** Total number of flash pages processed */
    val totalPages: Int,
    /** List of saved filenames */
    val filenames: List<String>,
    /** List of error messages encountered */
    val errors: List<String>
) {
    val isSuccess: Boolean
        get() = errors.isEmpty()
    
    val hasRecordings: Boolean
        get() = recordingsSaved > 0
}

