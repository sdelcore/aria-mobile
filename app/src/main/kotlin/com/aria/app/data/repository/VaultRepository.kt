package com.aria.app.data.repository

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.aria.app.data.model.Attachment
import com.aria.app.data.model.Contact
import com.aria.app.data.model.Message
import com.aria.app.data.model.SmsMessage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Represents a parsed message from vault markdown for conversation context.
 */
data class ParsedMessage(
    val timestamp: Long,
    val speaker: String,
    val body: String,
    val isOutgoing: Boolean
)

/**
 * Represents a conversation loaded from vault with metadata.
 */
data class VaultConversation(
    val contactName: String,
    val phoneNumber: String?,
    val messages: List<ParsedMessage>
)

class VaultRepository(private val context: Context) {

    private val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.US)

    fun writeSmsToVault(
        vaultUri: Uri,
        messages: List<SmsMessage>,
        contactLookup: Map<String, String>
    ): Result<Int> {
        return try {
            val vaultDir = DocumentFile.fromTreeUri(context, vaultUri)
                ?: return Result.failure(Exception("Cannot access vault directory"))

            // Create ARIA/SMS subdirectory structure
            val ariaDir = vaultDir.findFile("ARIA")
                ?: vaultDir.createDirectory("ARIA")
                ?: return Result.failure(Exception("Cannot create ARIA directory"))

            val smsDir = ariaDir.findFile("SMS")
                ?: ariaDir.createDirectory("SMS")
                ?: return Result.failure(Exception("Cannot create SMS directory"))

            // Group messages by phone number (normalized)
            val messagesByPhone = messages.groupBy {
                ContactRepository.normalizePhoneNumber(it.address)
            }

            var writtenCount = 0

            messagesByPhone.forEach { (normalizedPhone, phoneMessages) ->
                // Get contact name or use phone number
                val contactName = ContactRepository.lookupContactName(
                    phoneMessages.first().address,
                    contactLookup
                )
                val displayName = contactName ?: phoneMessages.first().address

                // Sanitize filename
                val sanitizedName = displayName
                    .replace(Regex("[^a-zA-Z0-9\\s+\\-]"), "")
                    .replace("\\s+".toRegex(), "_")
                    .take(50)
                    .ifBlank { normalizedPhone }

                val fileName = "$sanitizedName.md"

                // Build chat content grouped by date
                val content = StringBuilder().apply {
                    append("# $displayName\n")
                    if (contactName != null) {
                        append("${phoneMessages.first().address}\n")
                    }
                    append("\n---\n\n")

                    // Group by date within this conversation
                    val messagesByDate = phoneMessages
                        .sortedBy { it.timestamp }
                        .groupBy { dateFormat.format(Date(it.timestamp)) }

                    messagesByDate.forEach { (date, dayMessages) ->
                        append("## $date\n\n")

                        dayMessages.forEach { msg ->
                            val time = timeFormat.format(Date(msg.timestamp))
                            val speaker = if (msg.isOutgoing) "Me" else displayName
                            append("**$time - $speaker**\n")
                            append("${msg.body}\n\n")
                        }
                    }
                }

                // Delete existing file if present (full overwrite per conversation)
                smsDir.findFile(fileName)?.delete()

                // Create new file
                val targetFile = smsDir.createFile("text/markdown", fileName)
                    ?: return Result.failure(Exception("Cannot create file $fileName"))

                context.contentResolver.openOutputStream(targetFile.uri, "wt")?.use { output ->
                    output.write(content.toString().toByteArray(Charsets.UTF_8))
                }

                writtenCount += phoneMessages.size
            }

            Result.success(writtenCount)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Appends new SMS messages to existing conversation files.
     * Used by SmsReceiver for real-time incoming messages.
     */
    fun appendSmsToVault(
        vaultUri: Uri,
        messages: List<SmsMessage>,
        contactLookup: Map<String, String>
    ): Result<Int> {
        return try {
            val vaultDir = DocumentFile.fromTreeUri(context, vaultUri)
                ?: return Result.failure(Exception("Cannot access vault directory"))

            val ariaDir = vaultDir.findFile("ARIA")
                ?: vaultDir.createDirectory("ARIA")
                ?: return Result.failure(Exception("Cannot create ARIA directory"))

            val smsDir = ariaDir.findFile("SMS")
                ?: ariaDir.createDirectory("SMS")
                ?: return Result.failure(Exception("Cannot create SMS directory"))

            val messagesByPhone = messages.groupBy {
                ContactRepository.normalizePhoneNumber(it.address)
            }

            var writtenCount = 0

            messagesByPhone.forEach { (normalizedPhone, phoneMessages) ->
                val contactName = ContactRepository.lookupContactName(
                    phoneMessages.first().address,
                    contactLookup
                )
                val displayName = contactName ?: phoneMessages.first().address

                val sanitizedName = displayName
                    .replace(Regex("[^a-zA-Z0-9\\s+\\-]"), "")
                    .replace("\\s+".toRegex(), "_")
                    .take(50)
                    .ifBlank { normalizedPhone }

                val fileName = "$sanitizedName.md"
                val existingFile = smsDir.findFile(fileName)

                val content = if (existingFile != null) {
                    // Read existing content and append
                    val existingContent = context.contentResolver
                        .openInputStream(existingFile.uri)
                        ?.bufferedReader()
                        ?.use { it.readText() } ?: ""

                    appendMessagesToContent(existingContent, phoneMessages, displayName)
                } else {
                    // Create new file content
                    buildNewConversationContent(phoneMessages, displayName, contactName)
                }

                // Write content
                val targetFile = existingFile
                    ?: smsDir.createFile("text/markdown", fileName)
                    ?: return Result.failure(Exception("Cannot create file $fileName"))

                context.contentResolver.openOutputStream(targetFile.uri, "wt")?.use { output ->
                    output.write(content.toByteArray(Charsets.UTF_8))
                }

                writtenCount += phoneMessages.size
            }

            Result.success(writtenCount)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun appendMessagesToContent(
        existingContent: String,
        messages: List<SmsMessage>,
        displayName: String
    ): String {
        val result = StringBuilder(existingContent.trimEnd())

        messages.sortedBy { it.timestamp }.forEach { msg ->
            val msgDate = dateFormat.format(Date(msg.timestamp))
            val time = timeFormat.format(Date(msg.timestamp))
            val speaker = if (msg.isOutgoing) "Me" else displayName
            val dateHeader = "## $msgDate"

            // Check if this date section exists
            if (!existingContent.contains(dateHeader)) {
                // Add new date section
                result.append("\n\n$dateHeader\n\n")
            } else {
                // Append to existing section (just add newlines)
                result.append("\n")
            }

            result.append("**$time - $speaker**\n")
            result.append("${msg.body}\n")
        }

        return result.toString()
    }

    private fun buildNewConversationContent(
        messages: List<SmsMessage>,
        displayName: String,
        contactName: String?
    ): String {
        return StringBuilder().apply {
            append("# $displayName\n")
            if (contactName != null) {
                append("${messages.first().address}\n")
            }
            append("\n---\n\n")

            val messagesByDate = messages
                .sortedBy { it.timestamp }
                .groupBy { dateFormat.format(Date(it.timestamp)) }

            messagesByDate.forEach { (date, dayMessages) ->
                append("## $date\n\n")

                dayMessages.forEach { msg ->
                    val time = timeFormat.format(Date(msg.timestamp))
                    val speaker = if (msg.isOutgoing) "Me" else displayName
                    append("**$time - $speaker**\n")
                    append("${msg.body}\n\n")
                }
            }
        }.toString()
    }

    fun writeContactsToVault(vaultUri: Uri, contacts: List<Contact>): Result<Int> {
        return try {
            val vaultDir = DocumentFile.fromTreeUri(context, vaultUri)
                ?: return Result.failure(Exception("Cannot access vault directory"))

            // Create ARIA/Contacts subdirectory structure
            val ariaDir = vaultDir.findFile("ARIA")
                ?: vaultDir.createDirectory("ARIA")
                ?: return Result.failure(Exception("Cannot create ARIA directory"))

            val contactsDir = ariaDir.findFile("Contacts")
                ?: ariaDir.createDirectory("Contacts")
                ?: return Result.failure(Exception("Cannot create Contacts directory"))

            var writtenCount = 0

            contacts.forEach { contact ->
                // Sanitize filename: replace invalid chars, limit length
                val sanitizedName = contact.displayName
                    .replace(Regex("[^a-zA-Z0-9\\s]"), "")
                    .replace("\\s+".toRegex(), "_")
                    .take(50)
                    .ifBlank { "Unknown_${contact.id}" }

                val fileName = "$sanitizedName.md"

                // Build markdown content
                val content = StringBuilder().apply {
                    append("# ${contact.displayName}\n\n")
                    append("## Phone Numbers\n\n")
                    contact.phoneNumbers.forEach { number ->
                        append("- $number\n")
                    }
                    append("\n---\n")
                    append("*Synced from ARIA*\n")
                }

                // Delete existing file if present (full overwrite)
                contactsDir.findFile(fileName)?.delete()

                // Create new file
                val targetFile = contactsDir.createFile("text/markdown", fileName)
                    ?: return Result.failure(Exception("Cannot create file $fileName"))

                context.contentResolver.openOutputStream(targetFile.uri, "wt")?.use { output ->
                    output.write(content.toString().toByteArray(Charsets.UTF_8))
                }

                writtenCount++
            }

            Result.success(writtenCount)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun getVaultDisplayPath(uri: Uri): String {
        return DocumentFile.fromTreeUri(context, uri)?.name ?: uri.lastPathSegment ?: "Unknown"
    }

    /**
     * Checks if the ARIA folder exists in the vault.
     */
    fun isAriaFolderPresent(vaultUri: Uri): Boolean {
        return try {
            val vaultDir = DocumentFile.fromTreeUri(context, vaultUri) ?: return false
            vaultDir.findFile("ARIA") != null
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Reads a conversation from the vault markdown file and returns parsed messages.
     * Used to get conversation context for suggestion generation without re-querying ContentProvider.
     *
     * @param vaultUri The vault directory URI
     * @param normalizedPhone Phone number normalized to last 10 digits (for file lookup fallback)
     * @param contactName Contact display name (used for filename lookup)
     * @return List of parsed messages from the conversation, sorted by timestamp ascending
     */
    fun getConversationFromVault(
        vaultUri: Uri,
        normalizedPhone: String,
        contactName: String?
    ): List<ParsedMessage> {
        return try {
            val vaultDir = DocumentFile.fromTreeUri(context, vaultUri) ?: return emptyList()
            val ariaDir = vaultDir.findFile("ARIA") ?: return emptyList()
            val messagesDir = ariaDir.findFile("Messages") ?: return emptyList()

            // Try to find the file by contact name first, then by normalized phone
            val displayName = contactName ?: normalizedPhone
            val sanitizedName = displayName
                .replace(Regex("[^a-zA-Z0-9\\s+\\-]"), "")
                .replace("\\s+".toRegex(), "_")
                .take(50)
                .ifBlank { normalizedPhone }

            val fileName = "$sanitizedName.md"
            val file = messagesDir.findFile(fileName)

            if (file == null) {
                android.util.Log.d("VaultRepository", "Conversation file not found: $fileName")
                return emptyList()
            }

            // Read file content
            val content = context.contentResolver
                .openInputStream(file.uri)
                ?.bufferedReader()
                ?.use { it.readText() } ?: return emptyList()

            // Parse the markdown content
            parseConversationMarkdown(content, displayName)
        } catch (e: Exception) {
            android.util.Log.e("VaultRepository", "Failed to read conversation from vault: ${e.message}")
            emptyList()
        }
    }

    /**
     * Parses vault markdown content into a list of ParsedMessage objects.
     *
     * Expected format:
     * ```
     * # Contact Name
     * +1234567890
     *
     * ---
     *
     * ## 2024-12-23
     *
     * **10:32 - John Smith**
     * Message body here
     *
     * **10:45 - Me**
     * Reply body
     * ```
     */
    private fun parseConversationMarkdown(content: String, displayName: String): List<ParsedMessage> {
        val messages = mutableListOf<ParsedMessage>()
        val lines = content.lines()

        var currentDate: String? = null
        var currentTime: String? = null
        var currentSpeaker: String? = null
        var currentBody = StringBuilder()

        // Regex patterns
        val datePattern = Regex("^## (\\d{4}-\\d{2}-\\d{2})$")
        val messagePattern = Regex("^\\*\\*(\\d{2}:\\d{2}) - (.+?)\\*\\*$")

        fun saveCurrentMessage() {
            if (currentDate != null && currentTime != null && currentSpeaker != null) {
                val body = currentBody.toString().trim()
                if (body.isNotEmpty() || currentBody.isNotEmpty()) {
                    try {
                        // Parse timestamp from date + time
                        val dateTimeStr = "$currentDate $currentTime"
                        val dateTimeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                        val timestamp = dateTimeFormat.parse(dateTimeStr)?.time ?: 0L

                        messages.add(ParsedMessage(
                            timestamp = timestamp,
                            speaker = currentSpeaker!!,
                            body = body,
                            isOutgoing = currentSpeaker == "Me"
                        ))
                    } catch (e: Exception) {
                        // Skip malformed messages
                    }
                }
            }
            currentBody = StringBuilder()
        }

        for (line in lines) {
            // Check for date header
            val dateMatch = datePattern.matchEntire(line)
            if (dateMatch != null) {
                saveCurrentMessage()
                currentDate = dateMatch.groupValues[1]
                currentTime = null
                currentSpeaker = null
                continue
            }

            // Check for message header
            val messageMatch = messagePattern.matchEntire(line)
            if (messageMatch != null) {
                saveCurrentMessage()
                currentTime = messageMatch.groupValues[1]
                currentSpeaker = messageMatch.groupValues[2]
                continue
            }

            // Skip header lines and separators
            if (line.startsWith("# ") || line == "---" || line.isBlank()) {
                if (currentSpeaker == null) continue
            }

            // Accumulate body text (skip attachment links for context)
            if (currentSpeaker != null && !line.startsWith("![[") && !line.startsWith("[[")) {
                if (currentBody.isNotEmpty()) {
                    currentBody.append("\n")
                }
                currentBody.append(line)
            }
        }

        // Save last message
        saveCurrentMessage()

        android.util.Log.d("VaultRepository", "Parsed ${messages.size} messages from vault for $displayName")
        return messages.sortedBy { it.timestamp }
    }

    /**
     * Writes messages (SMS/MMS) to vault with attachment support.
     * Uses Messages/ folder (migrated from SMS/).
     */
    fun writeMessagesToVault(
        vaultUri: Uri,
        messages: List<Message>,
        contactLookup: Map<String, String>
    ): Result<Int> {
        return try {
            val vaultDir = DocumentFile.fromTreeUri(context, vaultUri)
                ?: return Result.failure(Exception("Cannot access vault directory"))

            val ariaDir = vaultDir.findFile("ARIA")
                ?: vaultDir.createDirectory("ARIA")
                ?: return Result.failure(Exception("Cannot create ARIA directory"))

            // Get or create Messages directory (with migration from SMS/)
            val messagesDir = getOrCreateMessagesDir(ariaDir)
                ?: return Result.failure(Exception("Cannot create Messages directory"))

            // Create Attachments directory for MMS media
            val attachmentsDir = ariaDir.findFile("Attachments")
                ?: ariaDir.createDirectory("Attachments")

            // Group messages by phone number
            val messagesByPhone = messages.groupBy {
                ContactRepository.normalizePhoneNumber(it.address)
            }

            var writtenCount = 0

            messagesByPhone.forEach { (normalizedPhone, phoneMessages) ->
                val contactName = ContactRepository.lookupContactName(
                    phoneMessages.first().address,
                    contactLookup
                )
                val displayName = contactName ?: phoneMessages.first().address

                val sanitizedName = displayName
                    .replace(Regex("[^a-zA-Z0-9\\s+\\-]"), "")
                    .replace("\\s+".toRegex(), "_")
                    .take(50)
                    .ifBlank { normalizedPhone }

                val fileName = "$sanitizedName.md"

                val content = StringBuilder().apply {
                    append("# $displayName\n")
                    if (contactName != null) {
                        append("${phoneMessages.first().address}\n")
                    }
                    append("\n---\n\n")

                    val messagesByDate = phoneMessages
                        .sortedBy { it.timestamp }
                        .groupBy { dateFormat.format(Date(it.timestamp)) }

                    messagesByDate.forEach { (date, dayMessages) ->
                        append("## $date\n\n")

                        dayMessages.forEach { msg ->
                            append(formatMessage(msg, displayName, attachmentsDir, contactLookup))
                        }
                    }
                }

                // Delete existing file if present
                messagesDir.findFile(fileName)?.delete()

                val targetFile = messagesDir.createFile("text/markdown", fileName)
                    ?: return Result.failure(Exception("Cannot create file $fileName"))

                context.contentResolver.openOutputStream(targetFile.uri, "wt")?.use { output ->
                    output.write(content.toString().toByteArray(Charsets.UTF_8))
                }

                writtenCount += phoneMessages.size
            }

            Result.success(writtenCount)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Appends new messages to existing conversation files.
     * Used for real-time incoming messages.
     */
    fun appendMessagesToVault(
        vaultUri: Uri,
        messages: List<Message>,
        contactLookup: Map<String, String>
    ): Result<Int> {
        return try {
            val vaultDir = DocumentFile.fromTreeUri(context, vaultUri)
                ?: return Result.failure(Exception("Cannot access vault directory"))

            val ariaDir = vaultDir.findFile("ARIA")
                ?: vaultDir.createDirectory("ARIA")
                ?: return Result.failure(Exception("Cannot create ARIA directory"))

            val messagesDir = getOrCreateMessagesDir(ariaDir)
                ?: return Result.failure(Exception("Cannot create Messages directory"))

            val attachmentsDir = ariaDir.findFile("Attachments")
                ?: ariaDir.createDirectory("Attachments")

            // Group messages by thread ID (for groups) or normalized phone (for 1:1)
            val messagesByConversation = groupMessagesByConversation(messages)

            var writtenCount = 0

            messagesByConversation.forEach { (_, conversationMessages) ->
                val firstMsg = conversationMessages.first()
                val isGroupConversation = firstMsg is Message.Mms && firstMsg.isGroup

                // Extract group name for group conversations (used for speaker attribution)
                val groupName = if (isGroupConversation) {
                    val mmsMsg = firstMsg as Message.Mms
                    generateGroupDisplayName(mmsMsg, contactLookup)
                } else null

                val (displayName, fileName) = if (isGroupConversation) {
                    val sanitizedName = sanitizeFileName(groupName!!)
                    groupName to "Group_$sanitizedName.md"
                } else {
                    val contactName = ContactRepository.lookupContactName(
                        firstMsg.address,
                        contactLookup
                    )
                    val name = contactName ?: firstMsg.address
                    val sanitizedName = sanitizeFileName(name).ifBlank {
                        ContactRepository.normalizePhoneNumber(firstMsg.address)
                    }
                    name to "$sanitizedName.md"
                }

                val existingFile = messagesDir.findFile(fileName)

                val content = if (existingFile != null) {
                    val existingContent = context.contentResolver
                        .openInputStream(existingFile.uri)
                        ?.bufferedReader()
                        ?.use { it.readText() } ?: ""
                    appendMessagesToContent(existingContent, conversationMessages, displayName, attachmentsDir, contactLookup, groupName)
                } else {
                    val contactName = if (isGroupConversation) null else ContactRepository.lookupContactName(
                        firstMsg.address,
                        contactLookup
                    )
                    buildNewConversationContent(conversationMessages, displayName, contactName, attachmentsDir, contactLookup, groupName)
                }

                val targetFile = existingFile
                    ?: messagesDir.createFile("text/markdown", fileName)
                    ?: return Result.failure(Exception("Cannot create file $fileName"))

                context.contentResolver.openOutputStream(targetFile.uri, "wt")?.use { output ->
                    output.write(content.toByteArray(Charsets.UTF_8))
                }

                writtenCount += conversationMessages.size
            }

            Result.success(writtenCount)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Gets or creates the Messages directory, migrating from SMS/ if needed.
     */
    private fun getOrCreateMessagesDir(ariaDir: DocumentFile): DocumentFile? {
        // Check if Messages dir already exists
        ariaDir.findFile("Messages")?.let { return it }

        // Check if legacy SMS dir exists
        val smsDir = ariaDir.findFile("SMS")
        if (smsDir != null) {
            // Create Messages directory
            val messagesDir = ariaDir.createDirectory("Messages") ?: return null

            // Copy files from SMS to Messages
            smsDir.listFiles().forEach { file ->
                if (file.isFile && file.name?.endsWith(".md") == true) {
                    val newFile = messagesDir.createFile("text/markdown", file.name!!)
                    if (newFile != null) {
                        try {
                            context.contentResolver.openInputStream(file.uri)?.use { input ->
                                context.contentResolver.openOutputStream(newFile.uri)?.use { output ->
                                    input.copyTo(output)
                                }
                            }
                        } catch (e: Exception) {
                            // Continue with other files if one fails
                        }
                    }
                }
            }

            // Delete old SMS directory after successful migration
            smsDir.delete()

            return messagesDir
        }

        // No existing dir, create new Messages directory
        return ariaDir.createDirectory("Messages")
    }

    private fun formatMessage(
        msg: Message,
        displayName: String,
        attachmentsDir: DocumentFile?,
        contactLookup: Map<String, String> = emptyMap(),
        groupName: String? = null
    ): String {
        val time = timeFormat.format(Date(msg.timestamp))
        val speaker = when {
            msg.isOutgoing -> "Me"
            msg is Message.Mms && msg.isGroup && groupName != null -> {
                // For group MMS, look up individual sender name
                val senderName = ContactRepository.lookupContactName(msg.address, contactLookup)
                    ?: ContactRepository.normalizePhoneNumber(msg.address).takeLast(4)
                "$senderName ($groupName)"
            }
            else -> displayName
        }

        val sb = StringBuilder()
        sb.append("**$time - $speaker**\n")
        sb.append("${msg.body}\n")

        // Handle attachments for MMS messages
        if (msg is Message.Mms && msg.attachments.isNotEmpty()) {
            msg.attachments.forEach { attachment ->
                val attachmentLink = downloadAndLinkAttachment(attachment, msg.timestamp, attachmentsDir)
                if (attachmentLink != null) {
                    sb.append(attachmentLink)
                } else {
                    // Fallback to metadata if download fails
                    val sizeStr = formatFileSize(attachment.size)
                    sb.append("[Attachment: ${attachment.mimeType}, $sizeStr]\n")
                }
            }
        }

        sb.append("\n")
        return sb.toString()
    }

    private fun downloadAndLinkAttachment(
        attachment: Attachment,
        timestamp: Long,
        attachmentsDir: DocumentFile?
    ): String? {
        if (attachmentsDir == null || attachment.contentUri == null) return null

        try {
            val extension = getExtensionFromMimeType(attachment.mimeType)
            val fileName = "${timestamp}_${attachment.id}.$extension"

            // Check if already downloaded
            attachmentsDir.findFile(fileName)?.let { existing ->
                return formatAttachmentLink(attachment.mimeType, fileName)
            }

            // Download the attachment
            val sourceUri = Uri.parse(attachment.contentUri)
            val targetFile = attachmentsDir.createFile(attachment.mimeType, fileName) ?: return null

            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                context.contentResolver.openOutputStream(targetFile.uri)?.use { output ->
                    input.copyTo(output)
                }
            }

            return formatAttachmentLink(attachment.mimeType, fileName)
        } catch (e: Exception) {
            return null
        }
    }

    private fun formatAttachmentLink(mimeType: String, fileName: String): String {
        return if (mimeType.startsWith("image/")) {
            "![[ARIA/Attachments/$fileName]]\n"
        } else {
            "[[ARIA/Attachments/$fileName]]\n"
        }
    }

    private fun getExtensionFromMimeType(mimeType: String): String {
        return when {
            mimeType.startsWith("image/jpeg") -> "jpg"
            mimeType.startsWith("image/png") -> "png"
            mimeType.startsWith("image/gif") -> "gif"
            mimeType.startsWith("image/webp") -> "webp"
            mimeType.startsWith("video/mp4") -> "mp4"
            mimeType.startsWith("video/3gpp") -> "3gp"
            mimeType.startsWith("audio/") -> "mp3"
            else -> "bin"
        }
    }

    private fun formatFileSize(bytes: Long): String {
        return when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "${bytes / 1024} KB"
            else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }

    private fun appendMessagesToContent(
        existingContent: String,
        messages: List<Message>,
        displayName: String,
        attachmentsDir: DocumentFile?,
        contactLookup: Map<String, String> = emptyMap(),
        groupName: String? = null
    ): String {
        val result = StringBuilder(existingContent.trimEnd())

        messages.sortedBy { it.timestamp }.forEach { msg ->
            val msgDate = dateFormat.format(Date(msg.timestamp))
            val dateHeader = "## $msgDate"

            if (!existingContent.contains(dateHeader)) {
                result.append("\n\n$dateHeader\n\n")
            } else {
                result.append("\n")
            }

            result.append(formatMessage(msg, displayName, attachmentsDir, contactLookup, groupName).trimEnd())
            result.append("\n")
        }

        return result.toString()
    }

    private fun buildNewConversationContent(
        messages: List<Message>,
        displayName: String,
        contactName: String?,
        attachmentsDir: DocumentFile?,
        contactLookup: Map<String, String> = emptyMap(),
        groupName: String? = null
    ): String {
        return StringBuilder().apply {
            append("# $displayName\n")
            if (contactName != null) {
                append("${messages.first().address}\n")
            }
            append("\n---\n\n")

            val messagesByDate = messages
                .sortedBy { it.timestamp }
                .groupBy { dateFormat.format(Date(it.timestamp)) }

            messagesByDate.forEach { (date, dayMessages) ->
                append("## $date\n\n")

                dayMessages.forEach { msg ->
                    append(formatMessage(msg, displayName, attachmentsDir, contactLookup, groupName))
                }
            }
        }.toString()
    }

    /**
     * Groups messages by conversation - uses threadId for group MMS, normalized phone for 1:1.
     */
    private fun groupMessagesByConversation(messages: List<Message>): Map<String, List<Message>> {
        return messages.groupBy { msg ->
            // For group MMS with threadId, use threadId as key
            if (msg is Message.Mms && msg.isGroup && msg.threadId != null) {
                "thread_${msg.threadId}"
            } else if (msg.threadId != null) {
                // For 1:1 with threadId, still use normalized phone for consistency
                ContactRepository.normalizePhoneNumber(msg.address)
            } else {
                // Fallback to normalized phone
                ContactRepository.normalizePhoneNumber(msg.address)
            }
        }
    }

    /**
     * Generates a display name for a group conversation.
     * Uses MMS subject if available, otherwise generates from recipient names.
     */
    private fun generateGroupDisplayName(
        mmsMsg: Message.Mms,
        contactLookup: Map<String, String>
    ): String {
        // Use subject if available (often contains group name)
        mmsMsg.subject?.takeIf { it.isNotBlank() }?.let { return it }

        // Generate from participant names (first 3)
        val participantNames = mmsMsg.recipients.take(3).map { phone ->
            ContactRepository.lookupContactName(phone, contactLookup)
                ?: ContactRepository.normalizePhoneNumber(phone).takeLast(4)
        }

        val suffix = if (mmsMsg.recipients.size > 3) {
            " +${mmsMsg.recipients.size - 3}"
        } else ""

        return participantNames.joinToString(", ") + suffix
    }

    /**
     * Sanitizes a string for use as a filename.
     */
    private fun sanitizeFileName(name: String): String {
        return name
            .replace(Regex("[^a-zA-Z0-9\\s+\\-]"), "")
            .replace("\\s+".toRegex(), "_")
            .take(50)
    }

    /**
     * Gets all conversations from vault for caching on app startup.
     * Lists all .md files in ARIA/Messages/ and parses each one.
     * @return List of VaultConversation objects with contact info and messages
     */
    fun getAllConversationsFromVault(vaultUri: Uri): List<VaultConversation> {
        return try {
            val vaultDir = DocumentFile.fromTreeUri(context, vaultUri) ?: return emptyList()
            val ariaDir = vaultDir.findFile("ARIA") ?: return emptyList()
            val messagesDir = ariaDir.findFile("Messages") ?: return emptyList()

            val conversations = mutableListOf<VaultConversation>()

            messagesDir.listFiles().forEach { file ->
                if (file.isFile && file.name?.endsWith(".md") == true) {
                    val fileName = file.name?.removeSuffix(".md") ?: return@forEach
                    try {
                        val content = context.contentResolver
                            .openInputStream(file.uri)
                            ?.bufferedReader()
                            ?.use { it.readText() } ?: return@forEach

                        // Parse header for contact name and phone
                        val lines = content.lines()
                        val contactName = lines.firstOrNull()?.removePrefix("# ")?.trim() ?: fileName
                        val phoneNumber = lines.getOrNull(1)?.trim()?.takeIf {
                            it.startsWith("+") || it.all { c -> c.isDigit() || c == '-' || c == ' ' }
                        }

                        val messages = parseConversationMarkdown(content, contactName)
                        if (messages.isNotEmpty()) {
                            conversations.add(VaultConversation(
                                contactName = contactName,
                                phoneNumber = phoneNumber,
                                messages = messages
                            ))
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("VaultRepository", "Failed to parse $fileName: ${e.message}")
                    }
                }
            }

            android.util.Log.d("VaultRepository", "Loaded ${conversations.size} conversations from vault")
            conversations
        } catch (e: Exception) {
            android.util.Log.e("VaultRepository", "Failed to get conversations from vault: ${e.message}")
            emptyList()
        }
    }
}
