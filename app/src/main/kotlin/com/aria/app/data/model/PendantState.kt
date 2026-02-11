package com.aria.app.data.model

import com.aria.app.pendant.PendantConnectionState
import com.aria.app.pendant.PendantDevice

/**
 * Recording state for pendant device.
 */
enum class PendantRecordingState {
    IDLE,       // Not recording
    RECORDING,  // Actively recording audio
    LISTENING   // Listening for voice activity (VAD)
}

/**
 * State for Pendant device.
 */
data class PendantState(
    // Connection
    val connectionState: PendantConnectionState = PendantConnectionState.DISCONNECTED,
    val connectedDeviceAddress: String? = null,

    // Device info
    val firmwareVersion: String? = null,
    val hardwareVersion: String? = null,
    val serialNumber: String? = null,
    val deviceName: String? = null,

    // Status
    val batteryLevel: Int? = null,
    val isCharging: Boolean = false,
    val recordingState: PendantRecordingState = PendantRecordingState.IDLE,
    val storageUsedPercent: Int = 0,
    val storedPages: Int = 0,
    val wifiConnected: Boolean = false,
    val wifiSsid: String? = null,

    // Settings
    val ledBrightness: Int = 100,
    val vadThreshold: Float = 0.5f,

    // Scanning
    val isScanning: Boolean = false,
    val discoveredDevices: List<PendantDevice> = emptyList(),

    // Download
    val isDownloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val lastDownloadedFilename: String? = null,
    val downloadError: String? = null,

    // Button events
    val lastButtonPressTime: Long? = null
) {
    val isConnected: Boolean
        get() = connectionState == PendantConnectionState.CONNECTED

    val isConnecting: Boolean
        get() = connectionState in listOf(
            PendantConnectionState.CONNECTING,
            PendantConnectionState.BONDING,
            PendantConnectionState.DISCOVERING_SERVICES
        )
    
    val isSyncing: Boolean
        get() = connectionState == PendantConnectionState.SYNCING
    
    val hasError: Boolean
        get() = connectionState in listOf(
            PendantConnectionState.CONNECTION_FAILED,
            PendantConnectionState.BLUETOOTH_DISABLED,
            PendantConnectionState.PERMISSION_DENIED
        )

    val hasStoredAudio: Boolean
        get() = storageUsedPercent > 0 || storedPages > 0

    val isRecording: Boolean
        get() = recordingState == PendantRecordingState.RECORDING

    val isListening: Boolean
        get() = recordingState == PendantRecordingState.LISTENING

    val isActive: Boolean
        get() = recordingState != PendantRecordingState.IDLE
}
