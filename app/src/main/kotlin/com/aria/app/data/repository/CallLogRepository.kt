package com.aria.app.data.repository

import android.content.ContentResolver
import android.provider.CallLog

enum class CallType {
    INCOMING,
    OUTGOING,
    MISSED
}

data class CallLogEntry(
    val id: Long,
    val number: String,
    val normalizedNumber: String,
    val type: CallType,
    val timestamp: Long,
    val duration: Long  // seconds
)

class CallLogRepository(private val contentResolver: ContentResolver) {

    /**
     * Gets all calls from the call log.
     */
    fun getAllCalls(): List<CallLogEntry> {
        val calls = mutableListOf<CallLogEntry>()

        val projection = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.NUMBER,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION
        )

        contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            projection,
            null,
            null,
            "${CallLog.Calls.DATE} DESC"
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndexOrThrow(CallLog.Calls._ID)
            val numberIndex = cursor.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
            val typeIndex = cursor.getColumnIndexOrThrow(CallLog.Calls.TYPE)
            val dateIndex = cursor.getColumnIndexOrThrow(CallLog.Calls.DATE)
            val durationIndex = cursor.getColumnIndexOrThrow(CallLog.Calls.DURATION)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIndex)
                val number = cursor.getString(numberIndex) ?: ""
                val typeInt = cursor.getInt(typeIndex)
                val timestamp = cursor.getLong(dateIndex)
                val duration = cursor.getLong(durationIndex)

                val callType = when (typeInt) {
                    CallLog.Calls.INCOMING_TYPE -> CallType.INCOMING
                    CallLog.Calls.OUTGOING_TYPE -> CallType.OUTGOING
                    CallLog.Calls.MISSED_TYPE -> CallType.MISSED
                    else -> CallType.MISSED  // Treat unknown types as missed
                }

                calls.add(CallLogEntry(
                    id = id,
                    number = number,
                    normalizedNumber = ContactRepository.normalizePhoneNumber(number),
                    type = callType,
                    timestamp = timestamp,
                    duration = duration
                ))
            }
        }

        return calls
    }

    /**
     * Gets calls for a specific normalized phone number.
     */
    fun getCallsForContact(normalizedPhone: String): List<CallLogEntry> {
        return getAllCalls().filter { it.normalizedNumber == normalizedPhone }
    }

    /**
     * Gets calls since a specific timestamp.
     */
    fun getCallsSince(timestamp: Long): List<CallLogEntry> {
        val calls = mutableListOf<CallLogEntry>()

        val projection = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.NUMBER,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION
        )

        contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            projection,
            "${CallLog.Calls.DATE} > ?",
            arrayOf(timestamp.toString()),
            "${CallLog.Calls.DATE} DESC"
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndexOrThrow(CallLog.Calls._ID)
            val numberIndex = cursor.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
            val typeIndex = cursor.getColumnIndexOrThrow(CallLog.Calls.TYPE)
            val dateIndex = cursor.getColumnIndexOrThrow(CallLog.Calls.DATE)
            val durationIndex = cursor.getColumnIndexOrThrow(CallLog.Calls.DURATION)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIndex)
                val number = cursor.getString(numberIndex) ?: ""
                val typeInt = cursor.getInt(typeIndex)
                val callTimestamp = cursor.getLong(dateIndex)
                val duration = cursor.getLong(durationIndex)

                val callType = when (typeInt) {
                    CallLog.Calls.INCOMING_TYPE -> CallType.INCOMING
                    CallLog.Calls.OUTGOING_TYPE -> CallType.OUTGOING
                    CallLog.Calls.MISSED_TYPE -> CallType.MISSED
                    else -> CallType.MISSED
                }

                calls.add(CallLogEntry(
                    id = id,
                    number = number,
                    normalizedNumber = ContactRepository.normalizePhoneNumber(number),
                    type = callType,
                    timestamp = callTimestamp,
                    duration = duration
                ))
            }
        }

        return calls
    }

    /**
     * Groups calls by normalized phone number.
     * Returns a map of normalized phone -> list of calls.
     */
    fun getCallsByContact(): Map<String, List<CallLogEntry>> {
        return getAllCalls().groupBy { it.normalizedNumber }
    }
}
