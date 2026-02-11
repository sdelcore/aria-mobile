package com.aria.app.data.repository

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.Telephony
import com.aria.app.data.model.SmsMessage

class SmsRepository(private val contentResolver: ContentResolver) {

    private val projection = arrayOf(
        Telephony.Sms._ID,
        Telephony.Sms.ADDRESS,
        Telephony.Sms.BODY,
        Telephony.Sms.DATE,
        Telephony.Sms.READ
    )

    fun getAllSms(): List<SmsMessage> {
        val smsList = mutableListOf<SmsMessage>()

        // Query inbox (received messages)
        queryMessages(
            uri = Uri.parse("content://sms/inbox"),
            selection = null,
            selectionArgs = null,
            isOutgoing = false
        ).let { smsList.addAll(it) }

        // Query sent messages
        queryMessages(
            uri = Uri.parse("content://sms/sent"),
            selection = null,
            selectionArgs = null,
            isOutgoing = true
        ).let { smsList.addAll(it) }

        return smsList.sortedByDescending { it.timestamp }
    }

    fun getSmsSince(timestamp: Long): List<SmsMessage> {
        val smsList = mutableListOf<SmsMessage>()
        val selection = "${Telephony.Sms.DATE} > ?"
        val selectionArgs = arrayOf(timestamp.toString())

        // Query inbox (received messages)
        queryMessages(
            uri = Uri.parse("content://sms/inbox"),
            selection = selection,
            selectionArgs = selectionArgs,
            isOutgoing = false
        ).let { smsList.addAll(it) }

        // Query sent messages
        queryMessages(
            uri = Uri.parse("content://sms/sent"),
            selection = selection,
            selectionArgs = selectionArgs,
            isOutgoing = true
        ).let { smsList.addAll(it) }

        return smsList.sortedByDescending { it.timestamp }
    }

    private fun queryMessages(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<String>?,
        isOutgoing: Boolean
    ): List<SmsMessage> {
        val messages = mutableListOf<SmsMessage>()

        contentResolver.query(uri, projection, selection, selectionArgs, "${Telephony.Sms.DATE} DESC")
            ?.use { cursor ->
                while (cursor.moveToNext()) {
                    messages.add(cursor.toSmsMessage(isOutgoing))
                }
            }

        return messages
    }

    private fun Cursor.toSmsMessage(isOutgoing: Boolean): SmsMessage {
        return SmsMessage(
            id = getLong(getColumnIndexOrThrow(Telephony.Sms._ID)),
            address = getString(getColumnIndexOrThrow(Telephony.Sms.ADDRESS)) ?: "Unknown",
            body = getString(getColumnIndexOrThrow(Telephony.Sms.BODY)) ?: "",
            timestamp = getLong(getColumnIndexOrThrow(Telephony.Sms.DATE)),
            isRead = getInt(getColumnIndexOrThrow(Telephony.Sms.READ)) == 1,
            isOutgoing = isOutgoing
        )
    }
}
