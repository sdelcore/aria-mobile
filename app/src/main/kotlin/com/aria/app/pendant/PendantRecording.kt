package com.aria.app.pendant

/**
 * Represents a recording downloaded from the Limitless Pendant.
 * Contains opus-encoded audio data and metadata about the recording session.
 */
data class PendantRecording(
    /** Unique identifier for the recording session */
    val sessionId: String,
    
    /** Unix timestamp in milliseconds when the recording started */
    val timestampMs: Long,
    
    /** Duration of the recording in milliseconds */
    val durationMs: Long,
    
    /** Raw opus-encoded audio data */
    val opusData: ByteArray,
    
    /** Number of opus frames in the recording */
    val numFrames: Int,
    
    /** Serial number of the device that created this recording */
    val deviceSerial: String?,
    
    /** Firmware version of the device at time of recording */
    val firmwareVersion: String?,
    
    /** Flash page indices that comprise this recording */
    val pageIndices: List<Int>,
    
    /** Whether the recording was encrypted on the device */
    val wasEncrypted: Boolean
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as PendantRecording

        if (sessionId != other.sessionId) return false
        if (timestampMs != other.timestampMs) return false
        if (durationMs != other.durationMs) return false
        if (!opusData.contentEquals(other.opusData)) return false
        if (numFrames != other.numFrames) return false
        if (deviceSerial != other.deviceSerial) return false
        if (firmwareVersion != other.firmwareVersion) return false
        if (pageIndices != other.pageIndices) return false
        if (wasEncrypted != other.wasEncrypted) return false

        return true
    }

    override fun hashCode(): Int {
        var result = sessionId.hashCode()
        result = 31 * result + timestampMs.hashCode()
        result = 31 * result + durationMs.hashCode()
        result = 31 * result + opusData.contentHashCode()
        result = 31 * result + numFrames
        result = 31 * result + (deviceSerial?.hashCode() ?: 0)
        result = 31 * result + (firmwareVersion?.hashCode() ?: 0)
        result = 31 * result + pageIndices.hashCode()
        result = 31 * result + wasEncrypted.hashCode()
        return result
    }
}
