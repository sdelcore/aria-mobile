package com.aria.app.pendant

import java.util.UUID

/**
 * Constants for Limitless Pendant BLE communication.
 */
object PendantConstants {
    // BLE Service UUIDs
    val AUDIO_SERVICE_UUID: UUID = UUID.fromString("632de001-604c-446b-a80f-7963e950f3fb")
    val CONTROL_CHAR_UUID: UUID = UUID.fromString("632de002-604c-446b-a80f-7963e950f3fb")
    val AUDIO_DATA_CHAR_UUID: UUID = UUID.fromString("632de003-604c-446b-a80f-7963e950f3fb")
    
    // Standard BLE Battery Service
    val BATTERY_SERVICE_UUID: UUID = UUID.fromString("0000180F-0000-1000-8000-00805F9B34FB")
    val BATTERY_CHAR_UUID: UUID = UUID.fromString("00002A19-0000-1000-8000-00805F9B34FB")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")
    
    // BLE Configuration
    const val TARGET_MTU = 498
    const val MAX_FRAGMENT_SIZE = 256
    
    // Sync Configuration
    const val SYNC_INTERVAL_MS = 60 * 60 * 1000L  // 60 minutes
    const val RECONNECT_DELAY_MS = 5000L
    const val CONNECTION_TIMEOUT_MS = 30000L
    const val STATUS_REFRESH_INTERVAL_MS = 300_000L  // 5 minutes - BLE notifications provide real-time updates
    
    // Audio Configuration
    const val OPUS_SAMPLE_RATE = 16000
    const val OPUS_CHANNELS = 1
    
    // Notification
    const val NOTIFICATION_CHANNEL_ID = "pendant_service_channel"
    const val NOTIFICATION_ID = 2001
}
