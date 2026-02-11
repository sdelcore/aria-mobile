package com.aria.app.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.SmsManager
import android.util.Log

/**
 * Receives external intents to send SMS messages.
 * This enables Home Assistant (via Aria.tap server) to trigger SMS sends.
 *
 * Intent action: com.aria.app.SEND_SMS
 * Required extras:
 *   - phone_number: String - destination phone number
 *   - message: String - SMS message body
 */
class ExternalSmsSendReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_SEND_SMS = "com.aria.app.SEND_SMS"
        const val EXTRA_PHONE_NUMBER = "phone_number"
        const val EXTRA_MESSAGE = "message"
        private const val TAG = "ExternalSmsSendReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SEND_SMS) return

        val phoneNumber = intent.getStringExtra(EXTRA_PHONE_NUMBER)
        val message = intent.getStringExtra(EXTRA_MESSAGE)

        if (phoneNumber.isNullOrBlank()) {
            Log.e(TAG, "Missing or empty phone number")
            return
        }

        if (message.isNullOrBlank()) {
            Log.e(TAG, "Missing or empty message")
            return
        }

        Log.i(TAG, "Sending SMS to $phoneNumber (${message.length} chars)")

        try {
            val smsManager = context.getSystemService(SmsManager::class.java)
            val parts = smsManager.divideMessage(message)

            if (parts.size == 1) {
                smsManager.sendTextMessage(phoneNumber, null, message, null, null)
            } else {
                smsManager.sendMultipartTextMessage(phoneNumber, null, parts, null, null)
            }

            Log.i(TAG, "SMS sent successfully to $phoneNumber")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send SMS: ${e.message}", e)
        }
    }
}
