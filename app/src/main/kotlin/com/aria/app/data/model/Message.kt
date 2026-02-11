package com.aria.app.data.model

sealed class Message {
    abstract val id: Long
    abstract val address: String
    abstract val body: String
    abstract val timestamp: Long
    abstract val isRead: Boolean
    abstract val isOutgoing: Boolean
    abstract val threadId: Long?

    data class Sms(
        override val id: Long,
        override val address: String,
        override val body: String,
        override val timestamp: Long,
        override val isRead: Boolean,
        override val isOutgoing: Boolean,
        override val threadId: Long? = null
    ) : Message()

    data class Mms(
        override val id: Long,
        override val address: String,
        override val body: String,
        override val timestamp: Long,
        override val isRead: Boolean,
        override val isOutgoing: Boolean,
        override val threadId: Long? = null,
        val attachments: List<Attachment>,
        val recipients: List<String> = emptyList(),
        val subject: String? = null
    ) : Message() {
        val isGroup: Boolean get() = recipients.size > 1
    }
}

data class Attachment(
    val id: Long,
    val mimeType: String,
    val name: String?,
    val size: Long,
    val contentUri: String?
)

/**
 * Groups multiple messages from the same conversation for UI display.
 * Supports both 1:1 and group conversations.
 */
data class ConversationGroup(
    val threadId: Long?,
    val normalizedPhone: String,
    val contactName: String?,
    val address: String,  // Original address for opening SMS app
    val messages: List<Message>,  // Sorted by timestamp ascending (oldest first)
    val participants: List<String> = emptyList(),
    val isGroup: Boolean = false,
    val groupName: String? = null
) {
    val latestMessage: Message get() = messages.last()
    val messageCount: Int get() = messages.size
    val displayName: String get() = groupName ?: contactName ?: address
}
