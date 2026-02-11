package com.aria.app.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aria.app.MainActivity
import com.aria.app.data.preferences.PreferencesManager
import com.aria.app.data.repository.CallLogRepository
import com.aria.app.data.repository.ContactRelationshipRepository
import com.aria.app.data.repository.ContactRepository
import com.aria.app.data.repository.MessageRepository
import com.aria.app.data.repository.VaultRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Foreground service for periodic message and contact synchronization.
 * Runs continuously in the background with a persistent notification.
 */
class SyncService : Service() {

    companion object {
        private const val NOTIFICATION_ID = 1002
        private const val CHANNEL_ID = "aria_sync_channel"
        private const val SYNC_INTERVAL_MS = 15L * 60 * 1000  // 15 minutes

        /**
         * Start the sync service.
         */
        fun start(context: Context) {
            val intent = Intent(context, SyncService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /**
         * Stop the sync service.
         */
        fun stop(context: Context) {
            context.stopService(Intent(context, SyncService::class.java))
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var syncJob: Job? = null

    private lateinit var prefsManager: PreferencesManager
    private lateinit var messageRepository: MessageRepository
    private lateinit var contactRepository: ContactRepository
    private lateinit var contactRelationshipRepository: ContactRelationshipRepository
    private lateinit var callLogRepository: CallLogRepository
    private lateinit var vaultRepository: VaultRepository

    private val timeFormat = SimpleDateFormat("HH:mm", Locale.US)

    override fun onCreate() {
        super.onCreate()
        prefsManager = PreferencesManager(applicationContext)
        messageRepository = MessageRepository(contentResolver)
        contactRepository = ContactRepository(contentResolver)
        contactRelationshipRepository = ContactRelationshipRepository(applicationContext)
        callLogRepository = CallLogRepository(contentResolver)
        vaultRepository = VaultRepository(applicationContext)
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Start foreground immediately
        val notification = createSyncNotification("Starting...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        // Start periodic sync loop
        startSyncLoop()

        return START_STICKY
    }

    private fun startSyncLoop() {
        syncJob?.cancel()
        syncJob = serviceScope.launch {
            // Initial sync
            performSync()

            // Periodic sync loop
            while (isActive) {
                delay(SYNC_INTERVAL_MS)
                performSync()
            }
        }
    }

    private suspend fun performSync() {
        val vaultUri = prefsManager.vaultUri
        if (vaultUri == null) {
            updateNotification("No vault selected")
            return
        }

        val syncStartTime = System.currentTimeMillis()

        val hasSmsPermission = ContextCompat.checkSelfPermission(
            applicationContext,
            android.Manifest.permission.READ_SMS
        ) == PackageManager.PERMISSION_GRANTED

        val hasContactsPermission = ContextCompat.checkSelfPermission(
            applicationContext,
            android.Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

        val hasCallLogPermission = ContextCompat.checkSelfPermission(
            applicationContext,
            android.Manifest.permission.READ_CALL_LOG
        ) == PackageManager.PERMISSION_GRANTED

        var syncedMessages = 0
        var syncedContacts = 0

        // Incremental message sync: use stored timestamp or fall back to 30-day window
        val lastCheckTimestamp = prefsManager.getLastMessageCheckTimestamp()
        val isFullSync = lastCheckTimestamp == 0L
        val sinceTimestamp = if (isFullSync) {
            syncStartTime - (30L * 24 * 60 * 60 * 1000)
        } else {
            lastCheckTimestamp
        }

        val allMessages = if (hasSmsPermission) {
            try {
                messageRepository.getMessagesSince(sinceTimestamp)
            } catch (e: Exception) {
                android.util.Log.e("SyncService", "Failed to get messages: ${e.message}")
                emptyList()
            }
        } else {
            emptyList()
        }

        // Build contact lookup map
        val contacts = if (hasContactsPermission) {
            try {
                contactRepository.getAllContacts()
            } catch (e: Exception) {
                android.util.Log.e("SyncService", "Failed to get contacts: ${e.message}")
                emptyList()
            }
        } else {
            emptyList()
        }

        val contactLookup = contacts
            .flatMap { contact ->
                contact.phoneNumbers.map { phone ->
                    ContactRepository.normalizePhoneNumber(phone) to contact.displayName
                }
            }
            .toMap()

        // Sync messages to vault (full rewrite or incremental append)
        if (hasSmsPermission && allMessages.isNotEmpty()) {
            try {
                val result = if (isFullSync) {
                    vaultRepository.writeMessagesToVault(vaultUri, allMessages, contactLookup)
                } else {
                    vaultRepository.appendMessagesToVault(vaultUri, allMessages, contactLookup)
                }
                result.onSuccess { count ->
                    syncedMessages = count
                    prefsManager.setLastMessageCheckTimestamp(syncStartTime)
                }
            } catch (e: Exception) {
                android.util.Log.e("SyncService", "Message sync failed: ${e.message}")
            }
        } else if (hasSmsPermission && allMessages.isEmpty()) {
            // No new messages — still update timestamp to avoid re-querying
            prefsManager.setLastMessageCheckTimestamp(syncStartTime)
        }

        // Sync contacts with full relationship data (including message stats)
        if (hasContactsPermission && contacts.isNotEmpty()) {
            try {
                // Get call logs if permission granted
                val allCalls = if (hasCallLogPermission) {
                    try {
                        callLogRepository.getAllCalls()
                    } catch (e: Exception) {
                        emptyList()
                    }
                } else {
                    emptyList()
                }
                val callsByPhone = allCalls.groupBy { it.normalizedNumber }

                // Build sets of phones with new activity for incremental contact sync
                val contactSyncTimestamps = prefsManager.getAllContactSyncTimestamps()
                val phonesWithNewMessages = allMessages.map { msg ->
                    ContactRepository.normalizePhoneNumber(msg.address)
                }.toSet()
                val phonesWithNewCalls = allCalls.map { it.normalizedNumber }.toSet()

                // For contact stats we need 30-day messages (already have them if full sync,
                // otherwise need to fetch for accurate InteractionStats)
                val thirtyDaysAgo = syncStartTime - (30L * 24 * 60 * 60 * 1000)
                val statsMessages = if (isFullSync) {
                    allMessages
                } else {
                    try {
                        messageRepository.getMessagesSince(thirtyDaysAgo)
                    } catch (e: Exception) {
                        allMessages
                    }
                }

                contacts.forEach { contact ->
                    val normalizedPhone = contact.phoneNumbers.firstOrNull()?.let {
                        ContactRepository.normalizePhoneNumber(it)
                    } ?: ""

                    // Skip contacts with no new activity since last sync
                    val lastContactSync = contactSyncTimestamps[normalizedPhone] ?: 0L
                    if (lastContactSync > 0L &&
                        normalizedPhone !in phonesWithNewMessages &&
                        normalizedPhone !in phonesWithNewCalls) {
                        return@forEach
                    }

                    // Get messages for this contact (use full 30-day for accurate stats)
                    val contactMessages = statsMessages.filter { msg ->
                        ContactRepository.normalizePhoneNumber(msg.address) == normalizedPhone
                    }

                    // Get calls for this contact
                    val contactCalls = callsByPhone[normalizedPhone] ?: emptyList()

                    // Build full relationship with interaction stats
                    val relationship = contactRelationshipRepository.getRelationship(
                        contact,
                        vaultUri,
                        contactMessages,
                        contactCalls
                    )

                    // Save to vault
                    contactRelationshipRepository.saveRelationship(vaultUri, relationship)
                        .onSuccess {
                            syncedContacts++
                            prefsManager.setContactSyncTimestamp(normalizedPhone, syncStartTime)
                        }
                }
            } catch (e: Exception) {
                android.util.Log.e("SyncService", "Contact sync failed: ${e.message}")
            }
        }

        // Update notification with last sync time
        val currentTime = timeFormat.format(Date())
        val status = buildString {
            append("Last sync: $currentTime")
            if (syncedMessages > 0 || syncedContacts > 0) {
                append(" ($syncedMessages msgs, $syncedContacts contacts)")
            }
        }
        updateNotification(status)

        android.util.Log.d("SyncService", "Sync complete: $syncedMessages messages, $syncedContacts contacts" +
            if (isFullSync) " (full)" else " (incremental)")
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "ARIA Sync",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps ARIA sync service running"
                setShowBadge(false)
            }
            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun createSyncNotification(status: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ARIA Sync Active")
            .setContentText(status)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun updateNotification(status: String) {
        val notification = createSyncNotification(status)
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    override fun onDestroy() {
        syncJob?.cancel()
        super.onDestroy()
    }
}
