package com.aria.app.sms

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Telephony
import androidx.core.content.ContextCompat
import com.aria.app.data.model.Message
import com.aria.app.data.preferences.PreferencesManager
import com.aria.app.data.repository.ContactRepository
import com.aria.app.data.repository.MessageRepository
import com.aria.app.data.repository.VaultRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Receives incoming MMS messages and syncs them to the Obsidian vault.
 * Suggestions are now handled by the Aria.tap server.
 */
class MmsReceiver : BroadcastReceiver() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onReceive(context: Context, intent: Intent) {
        // MMS uses WAP_PUSH_RECEIVED action
        if (intent.action != Telephony.Sms.Intents.WAP_PUSH_RECEIVED_ACTION) return

        val prefsManager = PreferencesManager(context)
        val vaultUri = prefsManager.vaultUri

        // If vault not configured, skip
        if (vaultUri == null) return

        val vaultRepository = VaultRepository(context)
        val contactRepository = ContactRepository(context.contentResolver)
        val messageRepository = MessageRepository(context.contentResolver)

        val hasContactsPermission = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

        val pendingResult = goAsync()
        scope.launch {
            try {
                // MMS messages are downloaded asynchronously by the system
                // Exponential backoff polling for MMS download
                var attempts = 0
                var recentMessages: List<Message.Mms> = emptyList()
                val maxAttempts = 5

                while (attempts < maxAttempts && recentMessages.isEmpty()) {
                    val delayMs = 1000L * (1 shl attempts) // 1s, 2s, 4s, 8s, 16s
                    delay(delayMs)

                    val twoMinutesAgo = System.currentTimeMillis() - 120_000
                    recentMessages = messageRepository.getMessagesSince(twoMinutesAgo)
                        .filterIsInstance<Message.Mms>()
                        .filter { !it.isOutgoing }

                    attempts++
                }

                if (recentMessages.isEmpty()) {
                    return@launch
                }

                val contactLookup = if (hasContactsPermission) {
                    contactRepository.getPhoneLookupMap()
                } else {
                    emptyMap()
                }

                // Write to vault - Aria.tap server will detect and generate suggestions
                vaultRepository.appendMessagesToVault(vaultUri, recentMessages, contactLookup)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
