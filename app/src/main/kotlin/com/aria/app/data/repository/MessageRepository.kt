package com.aria.app.data.repository

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import com.aria.app.data.model.Attachment
import com.aria.app.data.model.Message
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Represents a batch of messages from paginated querying with timing metrics.
 */
data class MessageBatch(
    val messages: List<Message>,
    val batchIndex: Int,
    val smsQueryTimeMs: Long,
    val mmsQueryTimeMs: Long,
    val hasMore: Boolean
)

class MessageRepository(private val contentResolver: ContentResolver) {

    companion object {
        private val MMS_URI = Uri.parse("content://mms")
        private val MMS_PART_URI = Uri.parse("content://mms/part")

        // MMS message box types
        private const val MMS_MESSAGE_BOX_INBOX = 1
        private const val MMS_MESSAGE_BOX_SENT = 2

        // MMS address types
        private const val MMS_ADDR_TYPE_FROM = 137
        private const val MMS_ADDR_TYPE_TO = 151
        private const val MMS_ADDR_TYPE_CC = 129
        private const val MMS_ADDR_TYPE_BCC = 130
    }

    /**
     * Represents an MMS address with its type.
     */
    data class MmsAddress(val address: String, val type: Int) {
        val isFrom: Boolean get() = type == MMS_ADDR_TYPE_FROM
        val isTo: Boolean get() = type == MMS_ADDR_TYPE_TO
        val isCc: Boolean get() = type == MMS_ADDR_TYPE_CC
        val isBcc: Boolean get() = type == MMS_ADDR_TYPE_BCC
    }

    private val smsProjection = arrayOf(
        Telephony.Sms._ID,
        Telephony.Sms.ADDRESS,
        Telephony.Sms.BODY,
        Telephony.Sms.DATE,
        Telephony.Sms.READ,
        Telephony.Sms.THREAD_ID
    )

    private val mmsProjection = arrayOf(
        Telephony.Mms._ID,
        Telephony.Mms.DATE,
        Telephony.Mms.READ,
        Telephony.Mms.MESSAGE_BOX,
        Telephony.Mms.THREAD_ID,
        Telephony.Mms.SUBJECT
    )

    fun getAllMessages(): List<Message> {
        android.util.Log.d("MessageRepository", "getAllMessages() ENTERED")
        val messages = mutableListOf<Message>()

        android.util.Log.d("MessageRepository", "About to query SMS inbox...")
        val smsStart = System.currentTimeMillis()
        val smsMessages = querySmsMessages()
        val smsTime = System.currentTimeMillis() - smsStart
        messages.addAll(smsMessages)
        android.util.Log.d("MessageRepository", "SMS done: ${smsMessages.size} in ${smsTime}ms")

        android.util.Log.d("MessageRepository", "About to query MMS...")
        val mmsStart = System.currentTimeMillis()
        val mmsMessages = queryMmsMessages()
        val mmsTime = System.currentTimeMillis() - mmsStart
        messages.addAll(mmsMessages)
        android.util.Log.d("MessageRepository", "MMS done: ${mmsMessages.size} in ${mmsTime}ms")

        android.util.Log.d("MessageRepository", "Total: ${messages.size} messages")

        return messages.sortedByDescending { it.timestamp }
    }

    fun getMessagesSince(timestamp: Long): List<Message> {
        val messages = mutableListOf<Message>()
        messages.addAll(querySmsMessages(sinceTimestamp = timestamp))
        messages.addAll(queryMmsMessages(sinceTimestamp = timestamp))
        return messages.sortedByDescending { it.timestamp }
    }

    /**
     * Queries messages in batches, emitting each batch with timing metrics.
     * Useful for incremental sync with progress reporting.
     *
     * @param batchSize Number of messages per batch (default 25)
     * @param sinceTimestamp Only query messages newer than this timestamp (optional)
     */
    fun getMessagesInBatches(
        batchSize: Int = 25,
        sinceTimestamp: Long? = null
    ): Flow<MessageBatch> = flow {
        var smsOffset = 0
        var mmsOffset = 0
        var batchIndex = 0
        var smsHasMore = true
        var mmsHasMore = true

        android.util.Log.d("MessageRepository", "Starting batched query with batchSize=$batchSize")

        while (smsHasMore || mmsHasMore) {
            val batchStart = System.currentTimeMillis()
            val batchMessages = mutableListOf<Message>()

            // Query SMS batch
            val smsStart = System.currentTimeMillis()
            val smsBatch = if (smsHasMore) {
                querySmsMessagesPaginated(batchSize, smsOffset, sinceTimestamp)
            } else {
                emptyList()
            }
            val smsTime = System.currentTimeMillis() - smsStart
            batchMessages.addAll(smsBatch)

            if (smsBatch.size < batchSize) {
                smsHasMore = false
            } else {
                smsOffset += smsBatch.size
            }

            // Query MMS batch
            val mmsStart = System.currentTimeMillis()
            val mmsBatch = if (mmsHasMore) {
                queryMmsMessagesPaginated(batchSize, mmsOffset, sinceTimestamp)
            } else {
                emptyList()
            }
            val mmsTime = System.currentTimeMillis() - mmsStart
            batchMessages.addAll(mmsBatch)

            if (mmsBatch.size < batchSize) {
                mmsHasMore = false
            } else {
                mmsOffset += mmsBatch.size
            }

            // Sort combined batch by timestamp descending
            val sortedBatch = batchMessages.sortedByDescending { it.timestamp }

            val hasMore = smsHasMore || mmsHasMore

            android.util.Log.d("MessageRepository",
                "Batch $batchIndex: ${sortedBatch.size} msgs (${smsBatch.size} SMS, ${mmsBatch.size} MMS) - SMS: ${smsTime}ms, MMS: ${mmsTime}ms")

            emit(MessageBatch(
                messages = sortedBatch,
                batchIndex = batchIndex,
                smsQueryTimeMs = smsTime,
                mmsQueryTimeMs = mmsTime,
                hasMore = hasMore
            ))

            batchIndex++

            // Safety: prevent infinite loop if no messages in batch
            if (sortedBatch.isEmpty()) break
        }

        android.util.Log.d("MessageRepository", "Batched query complete: $batchIndex batches")
    }

    /**
     * Queries SMS messages with LIMIT/OFFSET pagination.
     * Uses cursor window as fallback if LIMIT in sortOrder fails.
     */
    private fun querySmsMessagesPaginated(
        limit: Int,
        offset: Int,
        sinceTimestamp: Long? = null
    ): List<Message.Sms> {
        val messages = mutableListOf<Message.Sms>()
        val selection = sinceTimestamp?.let { "${Telephony.Sms.DATE} > ?" }
        val selectionArgs = sinceTimestamp?.let { arrayOf(it.toString()) }

        // Try LIMIT/OFFSET in sortOrder (works on most devices)
        val sortOrderWithLimit = "${Telephony.Sms.DATE} DESC LIMIT $limit OFFSET $offset"

        // Query inbox with pagination
        try {
            contentResolver.query(
                Uri.parse("content://sms/inbox"),
                smsProjection,
                selection,
                selectionArgs,
                sortOrderWithLimit
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    messages.add(cursor.toSmsMessage(isOutgoing = false))
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("MessageRepository", "Paginated SMS inbox query failed, using cursor window: ${e.message}")
            messages.addAll(querySmsWithCursorWindow(Uri.parse("content://sms/inbox"), offset, limit, selection, selectionArgs, false))
        }

        // Query sent with pagination
        try {
            contentResolver.query(
                Uri.parse("content://sms/sent"),
                smsProjection,
                selection,
                selectionArgs,
                sortOrderWithLimit
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    messages.add(cursor.toSmsMessage(isOutgoing = true))
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("MessageRepository", "Paginated SMS sent query failed, using cursor window: ${e.message}")
            messages.addAll(querySmsWithCursorWindow(Uri.parse("content://sms/sent"), offset, limit, selection, selectionArgs, true))
        }

        return messages
    }

    /**
     * Fallback: Query SMS using cursor window (moveToPosition) instead of LIMIT/OFFSET.
     */
    private fun querySmsWithCursorWindow(
        uri: Uri,
        offset: Int,
        limit: Int,
        selection: String?,
        selectionArgs: Array<String>?,
        isOutgoing: Boolean
    ): List<Message.Sms> {
        val messages = mutableListOf<Message.Sms>()
        try {
            contentResolver.query(
                uri,
                smsProjection,
                selection,
                selectionArgs,
                "${Telephony.Sms.DATE} DESC"
            )?.use { cursor ->
                if (cursor.moveToPosition(offset)) {
                    var count = 0
                    while (count < limit && !cursor.isAfterLast) {
                        messages.add(cursor.toSmsMessage(isOutgoing))
                        cursor.moveToNext()
                        count++
                    }
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("MessageRepository", "SMS cursor window query failed: ${e.message}")
        }
        return messages
    }

    /**
     * Queries MMS messages with LIMIT/OFFSET pagination.
     * Uses cursor window as fallback if LIMIT in sortOrder fails.
     */
    private fun queryMmsMessagesPaginated(
        limit: Int,
        offset: Int,
        sinceTimestamp: Long? = null
    ): List<Message.Mms> {
        val messages = mutableListOf<Message.Mms>()

        // MMS stores date in seconds, not milliseconds
        val selection = sinceTimestamp?.let { "${Telephony.Mms.DATE} > ?" }
        val selectionArgs = sinceTimestamp?.let { arrayOf((it / 1000).toString()) }

        val sortOrderWithLimit = "${Telephony.Mms.DATE} DESC LIMIT $limit OFFSET $offset"

        try {
            contentResolver.query(
                MMS_URI,
                mmsProjection,
                selection,
                selectionArgs,
                sortOrderWithLimit
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    processMmsCursor(cursor)?.let { messages.add(it) }
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("MessageRepository", "Paginated MMS query failed, using cursor window: ${e.message}")
            messages.addAll(queryMmsWithCursorWindow(offset, limit, selection, selectionArgs))
        }

        return messages
    }

    /**
     * Fallback: Query MMS using cursor window (moveToPosition) instead of LIMIT/OFFSET.
     */
    private fun queryMmsWithCursorWindow(
        offset: Int,
        limit: Int,
        selection: String?,
        selectionArgs: Array<String>?
    ): List<Message.Mms> {
        val messages = mutableListOf<Message.Mms>()
        try {
            contentResolver.query(
                MMS_URI,
                mmsProjection,
                selection,
                selectionArgs,
                "${Telephony.Mms.DATE} DESC"
            )?.use { cursor ->
                if (cursor.moveToPosition(offset)) {
                    var count = 0
                    while (count < limit && !cursor.isAfterLast) {
                        processMmsCursor(cursor)?.let { messages.add(it) }
                        cursor.moveToNext()
                        count++
                    }
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("MessageRepository", "MMS cursor window query failed: ${e.message}")
        }
        return messages
    }

    /**
     * Processes a single MMS cursor row into a Message.Mms object.
     */
    private fun processMmsCursor(cursor: Cursor): Message.Mms? {
        val id = cursor.getLong(cursor.getColumnIndexOrThrow(Telephony.Mms._ID))
        val messageBox = cursor.getInt(cursor.getColumnIndexOrThrow(Telephony.Mms.MESSAGE_BOX))
        val isOutgoing = messageBox == MMS_MESSAGE_BOX_SENT

        // Get all addresses for group message support
        val allAddresses = getMmsAddresses(id)
        val address = getMmsAddress(id, isOutgoing) ?: return null
        val recipients = getRecipientsFromAddresses(allAddresses, isOutgoing)

        val body = getMmsBody(id)
        val attachments = getMmsAttachments(id)
        val dateSeconds = cursor.getLong(cursor.getColumnIndexOrThrow(Telephony.Mms.DATE))

        // Extract thread ID and subject
        val threadIdIndex = cursor.getColumnIndex(Telephony.Mms.THREAD_ID)
        val threadId = if (threadIdIndex >= 0 && !cursor.isNull(threadIdIndex)) cursor.getLong(threadIdIndex) else null

        val subjectIndex = cursor.getColumnIndex(Telephony.Mms.SUBJECT)
        val subject = if (subjectIndex >= 0 && !cursor.isNull(subjectIndex)) cursor.getString(subjectIndex) else null

        return Message.Mms(
            id = id,
            address = address,
            body = body,
            timestamp = dateSeconds * 1000,
            isRead = cursor.getInt(cursor.getColumnIndexOrThrow(Telephony.Mms.READ)) == 1,
            isOutgoing = isOutgoing,
            threadId = threadId,
            attachments = attachments,
            recipients = recipients,
            subject = subject
        )
    }

    private fun querySmsMessages(sinceTimestamp: Long? = null): List<Message.Sms> {
        val messages = mutableListOf<Message.Sms>()
        val selection = sinceTimestamp?.let { "${Telephony.Sms.DATE} > ?" }
        val selectionArgs = sinceTimestamp?.let { arrayOf(it.toString()) }

        // Query inbox
        querySms(
            uri = Uri.parse("content://sms/inbox"),
            selection = selection,
            selectionArgs = selectionArgs,
            isOutgoing = false
        ).let { messages.addAll(it) }

        // Query sent
        querySms(
            uri = Uri.parse("content://sms/sent"),
            selection = selection,
            selectionArgs = selectionArgs,
            isOutgoing = true
        ).let { messages.addAll(it) }

        return messages
    }

    private fun querySms(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<String>?,
        isOutgoing: Boolean
    ): List<Message.Sms> {
        val messages = mutableListOf<Message.Sms>()
        android.util.Log.d("MessageRepository", "About to call contentResolver.query($uri)...")
        try {
            val cursor = contentResolver.query(uri, smsProjection, selection, selectionArgs, "${Telephony.Sms.DATE} DESC")
            android.util.Log.d("MessageRepository", "Query returned, cursor is ${if (cursor == null) "null" else "not null"}")
            cursor?.use {
                android.util.Log.d("MessageRepository", "$uri has ${it.count} rows")
                while (it.moveToNext()) {
                    messages.add(it.toSmsMessage(isOutgoing))
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("MessageRepository", "SMS query failed for $uri: ${e.message}", e)
        }
        android.util.Log.d("MessageRepository", "Returning ${messages.size} messages from $uri")
        return messages
    }

    private fun Cursor.toSmsMessage(isOutgoing: Boolean): Message.Sms {
        val threadIdIndex = getColumnIndex(Telephony.Sms.THREAD_ID)
        return Message.Sms(
            id = getLong(getColumnIndexOrThrow(Telephony.Sms._ID)),
            address = getString(getColumnIndexOrThrow(Telephony.Sms.ADDRESS)) ?: "Unknown",
            body = getString(getColumnIndexOrThrow(Telephony.Sms.BODY)) ?: "",
            timestamp = getLong(getColumnIndexOrThrow(Telephony.Sms.DATE)),
            isRead = getInt(getColumnIndexOrThrow(Telephony.Sms.READ)) == 1,
            isOutgoing = isOutgoing,
            threadId = if (threadIdIndex >= 0 && !isNull(threadIdIndex)) getLong(threadIdIndex) else null
        )
    }

    private fun queryMmsMessages(sinceTimestamp: Long? = null): List<Message.Mms> {
        val messages = mutableListOf<Message.Mms>()
        var addressTime = 0L
        var bodyTime = 0L
        var attachmentTime = 0L
        var mmsCount = 0

        // MMS stores date in seconds, not milliseconds
        val selection = sinceTimestamp?.let { "${Telephony.Mms.DATE} > ?" }
        val selectionArgs = sinceTimestamp?.let { arrayOf((it / 1000).toString()) }

        try {
            contentResolver.query(
                MMS_URI,
                mmsProjection,
                selection,
                selectionArgs,
                "${Telephony.Mms.DATE} DESC"
            )?.use { cursor ->
                val totalMms = cursor.count
                android.util.Log.d("MessageRepository", "MMS cursor has $totalMms rows")

                while (cursor.moveToNext()) {
                    mmsCount++
                    if (mmsCount % 10 == 0) {
                        android.util.Log.d("MessageRepository", "Processing MMS $mmsCount/$totalMms...")
                    }

                    val id = cursor.getLong(cursor.getColumnIndexOrThrow(Telephony.Mms._ID))
                    val messageBox = cursor.getInt(cursor.getColumnIndexOrThrow(Telephony.Mms.MESSAGE_BOX))
                    val isOutgoing = messageBox == MMS_MESSAGE_BOX_SENT

                    val addrStart = System.currentTimeMillis()
                    val allAddresses = getMmsAddresses(id)
                    val address = getMmsAddress(id, isOutgoing)
                    val recipients = getRecipientsFromAddresses(allAddresses, isOutgoing)
                    addressTime += System.currentTimeMillis() - addrStart

                    if (address == null) continue

                    val bodyStart = System.currentTimeMillis()
                    val body = getMmsBody(id)
                    bodyTime += System.currentTimeMillis() - bodyStart

                    val attachStart = System.currentTimeMillis()
                    val attachments = getMmsAttachments(id)
                    attachmentTime += System.currentTimeMillis() - attachStart

                    val dateSeconds = cursor.getLong(cursor.getColumnIndexOrThrow(Telephony.Mms.DATE))

                    // Extract thread ID and subject
                    val threadIdIndex = cursor.getColumnIndex(Telephony.Mms.THREAD_ID)
                    val threadId = if (threadIdIndex >= 0 && !cursor.isNull(threadIdIndex)) cursor.getLong(threadIdIndex) else null

                    val subjectIndex = cursor.getColumnIndex(Telephony.Mms.SUBJECT)
                    val subject = if (subjectIndex >= 0 && !cursor.isNull(subjectIndex)) cursor.getString(subjectIndex) else null

                    messages.add(Message.Mms(
                        id = id,
                        address = address,
                        body = body,
                        timestamp = dateSeconds * 1000,
                        isRead = cursor.getInt(cursor.getColumnIndexOrThrow(Telephony.Mms.READ)) == 1,
                        isOutgoing = isOutgoing,
                        threadId = threadId,
                        attachments = attachments,
                        recipients = recipients,
                        subject = subject
                    ))
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("MessageRepository", "MMS query failed: ${e.message}")
        }

        if (messages.isNotEmpty()) {
            android.util.Log.d("MessageRepository", "MMS breakdown: address=${addressTime}ms, body=${bodyTime}ms, attachments=${attachmentTime}ms")
        }

        return messages
    }

    private fun Cursor.toMmsMessage(): Message.Mms? {
        val id = getLong(getColumnIndexOrThrow(Telephony.Mms._ID))
        val messageBox = getInt(getColumnIndexOrThrow(Telephony.Mms.MESSAGE_BOX))
        val isOutgoing = messageBox == MMS_MESSAGE_BOX_SENT

        val allAddresses = getMmsAddresses(id)
        val address = getMmsAddress(id, isOutgoing) ?: return null
        val recipients = getRecipientsFromAddresses(allAddresses, isOutgoing)
        val body = getMmsBody(id)
        val attachments = getMmsAttachments(id)

        // MMS date is in seconds, convert to milliseconds
        val dateSeconds = getLong(getColumnIndexOrThrow(Telephony.Mms.DATE))
        val timestamp = dateSeconds * 1000

        // Extract thread ID and subject
        val threadIdIndex = getColumnIndex(Telephony.Mms.THREAD_ID)
        val threadId = if (threadIdIndex >= 0 && !isNull(threadIdIndex)) getLong(threadIdIndex) else null

        val subjectIndex = getColumnIndex(Telephony.Mms.SUBJECT)
        val subject = if (subjectIndex >= 0 && !isNull(subjectIndex)) getString(subjectIndex) else null

        return Message.Mms(
            id = id,
            address = address,
            body = body,
            timestamp = timestamp,
            isRead = getInt(getColumnIndexOrThrow(Telephony.Mms.READ)) == 1,
            isOutgoing = isOutgoing,
            threadId = threadId,
            attachments = attachments,
            recipients = recipients,
            subject = subject
        )
    }

    private fun getMmsAddress(mmsId: Long, isOutgoing: Boolean): String? {
        val addrUri = Uri.parse("content://mms/$mmsId/addr")
        // For incoming: type 137 (FROM), for outgoing: type 151 (TO)
        val addrType = if (isOutgoing) MMS_ADDR_TYPE_TO else MMS_ADDR_TYPE_FROM

        contentResolver.query(
            addrUri,
            arrayOf(Telephony.Mms.Addr.ADDRESS, Telephony.Mms.Addr.TYPE),
            "${Telephony.Mms.Addr.TYPE} = ?",
            arrayOf(addrType.toString()),
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val address = cursor.getString(cursor.getColumnIndexOrThrow(Telephony.Mms.Addr.ADDRESS))
                // Filter out "insert-address-token" placeholder
                if (address != null && !address.contains("insert-address-token")) {
                    return address
                }
            }
        }

        // Fallback: try to get any address
        contentResolver.query(
            addrUri,
            arrayOf(Telephony.Mms.Addr.ADDRESS),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val address = cursor.getString(cursor.getColumnIndexOrThrow(Telephony.Mms.Addr.ADDRESS))
                if (address != null && !address.contains("insert-address-token")) {
                    return address
                }
            }
        }

        return null
    }

    /**
     * Gets ALL addresses associated with an MMS message.
     * Returns a list of MmsAddress with type information for group message support.
     */
    private fun getMmsAddresses(mmsId: Long): List<MmsAddress> {
        val addresses = mutableListOf<MmsAddress>()
        val addrUri = Uri.parse("content://mms/$mmsId/addr")

        contentResolver.query(
            addrUri,
            arrayOf(Telephony.Mms.Addr.ADDRESS, Telephony.Mms.Addr.TYPE),
            null,
            null,
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val address = cursor.getString(cursor.getColumnIndexOrThrow(Telephony.Mms.Addr.ADDRESS))
                val type = cursor.getInt(cursor.getColumnIndexOrThrow(Telephony.Mms.Addr.TYPE))
                if (address != null && !address.contains("insert-address-token")) {
                    addresses.add(MmsAddress(address, type))
                }
            }
        }

        return addresses
    }

    /**
     * Extracts recipients (TO/CC/BCC) from MMS addresses, excluding the FROM address.
     * For outgoing messages, all addresses are recipients.
     * For incoming messages, TO/CC/BCC addresses (excluding self) are group participants.
     */
    private fun getRecipientsFromAddresses(addresses: List<MmsAddress>, isOutgoing: Boolean): List<String> {
        return if (isOutgoing) {
            // For outgoing: all TO/CC/BCC are recipients
            addresses.filter { it.isTo || it.isCc || it.isBcc }.map { it.address }
        } else {
            // For incoming: FROM is sender, others are group participants (including self)
            addresses.filter { !it.isFrom }.map { it.address }
        }
    }

    private fun getMmsBody(mmsId: Long): String {
        val partUri = Uri.parse("content://mms/$mmsId/part")
        val textParts = StringBuilder()

        contentResolver.query(
            partUri,
            arrayOf(
                Telephony.Mms.Part._ID,
                Telephony.Mms.Part.CONTENT_TYPE,
                Telephony.Mms.Part.TEXT
            ),
            "${Telephony.Mms.Part.CONTENT_TYPE} = ?",
            arrayOf("text/plain"),
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val text = cursor.getString(cursor.getColumnIndexOrThrow(Telephony.Mms.Part.TEXT))
                if (text != null) {
                    if (textParts.isNotEmpty()) {
                        textParts.append("\n")
                    }
                    textParts.append(text)
                }
            }
        }

        return textParts.toString()
    }

    private fun getMmsAttachments(mmsId: Long): List<Attachment> {
        val partUri = Uri.parse("content://mms/$mmsId/part")
        val attachments = mutableListOf<Attachment>()

        contentResolver.query(
            partUri,
            arrayOf(
                Telephony.Mms.Part._ID,
                Telephony.Mms.Part.CONTENT_TYPE,
                Telephony.Mms.Part.NAME,
                Telephony.Mms.Part._DATA
            ),
            "${Telephony.Mms.Part.CONTENT_TYPE} != ?",
            arrayOf("text/plain"),
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val contentType = cursor.getString(
                    cursor.getColumnIndexOrThrow(Telephony.Mms.Part.CONTENT_TYPE)
                ) ?: continue

                // Skip SMIL and other non-media types
                if (contentType.startsWith("application/smil")) continue

                val partId = cursor.getLong(cursor.getColumnIndexOrThrow(Telephony.Mms.Part._ID))
                val name = cursor.getString(cursor.getColumnIndex(Telephony.Mms.Part.NAME))
                val dataPath = cursor.getString(cursor.getColumnIndex(Telephony.Mms.Part._DATA))

                // Estimate size from content if possible
                val size = getAttachmentSize(partId)

                attachments.add(
                    Attachment(
                        id = partId,
                        mimeType = contentType,
                        name = name,
                        size = size,
                        contentUri = "content://mms/part/$partId"
                    )
                )
            }
        }

        return attachments
    }

    private fun getAttachmentSize(partId: Long): Long {
        return try {
            val partUri = Uri.parse("content://mms/part/$partId")
            contentResolver.openInputStream(partUri)?.use { stream ->
                stream.available().toLong()
            } ?: 0L
        } catch (e: Exception) {
            0L
        }
    }
}
