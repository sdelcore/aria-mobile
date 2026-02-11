package com.aria.app.data.model

import android.net.Uri
import java.io.File

data class AppState(
    // Vault
    val vaultUri: Uri? = null,
    val vaultDisplayPath: String = "No folder selected",

    // Permissions
    val hasSmsPermission: Boolean = false,
    val hasReceiveSmsPermission: Boolean = false,
    val hasContactsPermission: Boolean = false,
    val hasWriteContactsPermission: Boolean = false,
    val hasSendSmsPermission: Boolean = false,
    val hasCallLogPermission: Boolean = false,

    // Bluetooth Permissions (for Pendant)
    val hasBluetoothConnectPermission: Boolean = false,
    val hasBluetoothScanPermission: Boolean = false,

    // Contacts
    val contactRelationships: List<ContactRelationship> = emptyList(),
    val isContactsLoading: Boolean = false,

    // Status/Sync
    val isSyncingMessages: Boolean = false,
    val lastSyncTimestamp: Long = 0L,
    val totalMessagesSynced: Int = 0,
    val logMessages: List<String> = emptyList(),

    // Updates
    val updateServerUrl: String = "",
    val updateAvailable: UpdateInfo? = null,
    val isCheckingForUpdate: Boolean = false,
    val isDownloadingUpdate: Boolean = false,
    val downloadProgress: Float = 0f,
    val cachedApkFile: File? = null,

    // Recording
    val hasRecordAudioPermission: Boolean = false,
    val isRecording: Boolean = false,
    val recordingDurationSeconds: Int = 0,
    val lastRecordingFilename: String? = null,
    val recordingError: String? = null,

    // Pendant
    val pendant: PendantState = PendantState()
) {
    val hasBluetoothPermission: Boolean
        get() = hasBluetoothConnectPermission && hasBluetoothScanPermission
}
