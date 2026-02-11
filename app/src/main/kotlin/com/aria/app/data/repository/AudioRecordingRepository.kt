package com.aria.app.data.repository

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Repository for audio recording functionality.
 * Records audio using AudioRecord API and saves as WAV files to the vault.
 */
class AudioRecordingRepository(private val context: Context) {

    companion object {
        private const val SAMPLE_RATE = 44100
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val BITS_PER_SAMPLE = 16
        private const val CHANNELS = 1
        private const val BYTE_RATE = SAMPLE_RATE * CHANNELS * BITS_PER_SAMPLE / 8
        private const val BLOCK_ALIGN = CHANNELS * BITS_PER_SAMPLE / 8
    }

    private var audioRecord: AudioRecord? = null
    private var recordingThread: Thread? = null
    private var isRecording = false
    private var tempFile: File? = null
    private var recordingStartTime: Long = 0L

    /**
     * Start recording audio to a temporary file.
     * @return Result indicating success or failure
     */
    fun startRecording(): Result<Unit> {
        if (isRecording) {
            return Result.failure(IllegalStateException("Already recording"))
        }

        val bufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        if (bufferSize == AudioRecord.ERROR || bufferSize == AudioRecord.ERROR_BAD_VALUE) {
            return Result.failure(IllegalStateException("Invalid buffer size: $bufferSize"))
        }

        try {
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                bufferSize * 2
            )

            if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
                audioRecord?.release()
                audioRecord = null
                return Result.failure(IllegalStateException("AudioRecord failed to initialize"))
            }

            // Create temp file for recording
            tempFile = File(context.cacheDir, "recording_temp.pcm")
            tempFile?.delete() // Remove any existing temp file

            isRecording = true
            recordingStartTime = System.currentTimeMillis()
            audioRecord?.startRecording()

            // Start recording thread
            recordingThread = Thread {
                writeAudioDataToFile(bufferSize)
            }.apply { start() }

            return Result.success(Unit)
        } catch (e: SecurityException) {
            return Result.failure(e)
        } catch (e: Exception) {
            audioRecord?.release()
            audioRecord = null
            return Result.failure(e)
        }
    }

    private fun writeAudioDataToFile(bufferSize: Int) {
        val buffer = ByteArray(bufferSize)
        val outputStream = FileOutputStream(tempFile)

        try {
            while (isRecording) {
                val read = audioRecord?.read(buffer, 0, bufferSize) ?: -1
                if (read > 0) {
                    outputStream.write(buffer, 0, read)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            outputStream.close()
        }
    }

    /**
     * Stop recording and save the WAV file to the vault.
     * @param vaultUri The URI of the vault directory
     * @return Result containing the filename on success
     */
    suspend fun stopRecording(vaultUri: Uri): Result<String> = withContext(Dispatchers.IO) {
        if (!isRecording) {
            return@withContext Result.failure(IllegalStateException("Not recording"))
        }

        isRecording = false

        // Stop and release AudioRecord
        try {
            audioRecord?.stop()
        } catch (e: Exception) {
            // Ignore stop errors
        }
        audioRecord?.release()
        audioRecord = null

        // Wait for recording thread to finish
        recordingThread?.join(1000)
        recordingThread = null

        val pcmFile = tempFile ?: return@withContext Result.failure(IllegalStateException("No temp file"))
        if (!pcmFile.exists()) {
            return@withContext Result.failure(IllegalStateException("Temp file not found"))
        }

        // Generate filename with timestamp
        val dateFormat = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US)
        val filename = "${dateFormat.format(Date())}.wav"

        try {
            // Create WAV file in cache first
            val wavFile = File(context.cacheDir, filename)
            convertPcmToWav(pcmFile, wavFile)

            // Copy to vault
            copyToVault(wavFile, vaultUri, filename)

            // Clean up temp files
            pcmFile.delete()
            wavFile.delete()

            Result.success(filename)
        } catch (e: Exception) {
            pcmFile.delete()
            Result.failure(e)
        }
    }

    /**
     * Cancel recording without saving.
     */
    fun cancelRecording() {
        isRecording = false

        try {
            audioRecord?.stop()
        } catch (e: Exception) {
            // Ignore stop errors
        }
        audioRecord?.release()
        audioRecord = null

        recordingThread?.join(1000)
        recordingThread = null

        tempFile?.delete()
        tempFile = null
    }

    /**
     * Check if currently recording.
     */
    fun isRecording(): Boolean = isRecording

    /**
     * Get the current recording duration in seconds.
     */
    fun getRecordingDurationSeconds(): Int {
        if (!isRecording) return 0
        return ((System.currentTimeMillis() - recordingStartTime) / 1000).toInt()
    }

    /**
     * Convert raw PCM data to WAV format by adding the WAV header.
     */
    private fun convertPcmToWav(pcmFile: File, wavFile: File) {
        val pcmData = pcmFile.readBytes()
        val dataSize = pcmData.size
        val fileSize = dataSize + 36 // Total file size minus 8 bytes for RIFF header

        FileOutputStream(wavFile).use { output ->
            // RIFF header
            output.write("RIFF".toByteArray())
            output.write(intToByteArrayLE(fileSize))
            output.write("WAVE".toByteArray())

            // fmt subchunk
            output.write("fmt ".toByteArray())
            output.write(intToByteArrayLE(16)) // Subchunk1Size (16 for PCM)
            output.write(shortToByteArrayLE(1)) // AudioFormat (1 for PCM)
            output.write(shortToByteArrayLE(CHANNELS.toShort()))
            output.write(intToByteArrayLE(SAMPLE_RATE))
            output.write(intToByteArrayLE(BYTE_RATE))
            output.write(shortToByteArrayLE(BLOCK_ALIGN.toShort()))
            output.write(shortToByteArrayLE(BITS_PER_SAMPLE.toShort()))

            // data subchunk
            output.write("data".toByteArray())
            output.write(intToByteArrayLE(dataSize))
            output.write(pcmData)
        }
    }

    /**
     * Copy the WAV file to the vault's ARIA/Recordings directory.
     */
    private fun copyToVault(wavFile: File, vaultUri: Uri, filename: String) {
        val vaultDir = DocumentFile.fromTreeUri(context, vaultUri)
            ?: throw IllegalStateException("Cannot access vault")

        // Get or create ARIA directory
        val ariaDir = vaultDir.findFile("ARIA")
            ?: vaultDir.createDirectory("ARIA")
            ?: throw IllegalStateException("Cannot create ARIA directory")

        // Get or create Recordings directory
        val recordingsDir = ariaDir.findFile("Recordings")
            ?: ariaDir.createDirectory("Recordings")
            ?: throw IllegalStateException("Cannot create Recordings directory")

        // Check if file already exists and delete it
        recordingsDir.findFile(filename)?.delete()

        // Create the file
        val targetFile = recordingsDir.createFile("audio/wav", filename)
            ?: throw IllegalStateException("Cannot create recording file")

        // Write the WAV data
        context.contentResolver.openOutputStream(targetFile.uri)?.use { output ->
            wavFile.inputStream().use { input ->
                input.copyTo(output)
            }
        } ?: throw IllegalStateException("Cannot open output stream")
    }

    /**
     * Convert an integer to a 4-byte little-endian array.
     */
    private fun intToByteArrayLE(value: Int): ByteArray {
        return byteArrayOf(
            (value and 0xFF).toByte(),
            ((value shr 8) and 0xFF).toByte(),
            ((value shr 16) and 0xFF).toByte(),
            ((value shr 24) and 0xFF).toByte()
        )
    }

    /**
     * Convert a short to a 2-byte little-endian array.
     */
    private fun shortToByteArrayLE(value: Short): ByteArray {
        return byteArrayOf(
            (value.toInt() and 0xFF).toByte(),
            ((value.toInt() shr 8) and 0xFF).toByte()
        )
    }
}
