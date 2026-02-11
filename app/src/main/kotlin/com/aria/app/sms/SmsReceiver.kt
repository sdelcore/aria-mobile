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
import com.aria.app.data.repository.VaultRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Receives incoming SMS messages and syncs them to the Obsidian vault.
 * Suggestions are now handled by the Aria.tap server.
 */
class SmsReceiver : BroadcastReceiver() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isNullOrEmpty()) return

        val prefsManager = PreferencesManager(context)
        val vaultUri = prefsManager.vaultUri

        // If vault not configured, skip
        if (vaultUri == null) return

        val vaultRepository = VaultRepository(context)
        val contactRepository = ContactRepository(context.contentResolver)

        // Convert to our SMS model, combining multi-part messages
        val smsMessages = messages.groupBy { it.displayOriginatingAddress }
            .map { (address, parts) ->
                Message.Sms(
                    id = System.currentTimeMillis(),
                    address = address ?: "Unknown",
                    body = parts.joinToString("") { it.displayMessageBody ?: "" },
                    timestamp = parts.firstOrNull()?.timestampMillis ?: System.currentTimeMillis(),
                    isRead = false,
                    isOutgoing = false
                )
            }

        // Get contact lookup if permission granted
        val hasContactsPermission = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

        // Process in background
        val pendingResult = goAsync()
        scope.launch {
            try {
                val contactLookup = if (hasContactsPermission) {
                    contactRepository.getPhoneLookupMap()
                } else {
                    emptyMap()
                }

                // Write to vault - Aria.tap server will detect and generate suggestions
                vaultRepository.appendMessagesToVault(vaultUri, smsMessages, contactLookup)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
