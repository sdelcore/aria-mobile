package com.aria.app.data.model

data class ContactRelationship(
    val contactId: Long,
    val normalizedPhone: String,
    val displayName: String,
    val phoneNumbers: List<String>,
    val relationshipType: RelationshipType = RelationshipType.UNSET,
    val notes: String = "",
    val importantDates: List<ImportantDate> = emptyList(),
    val interactionStats: InteractionStats? = null,
    val emails: List<EmailEntry> = emptyList(),
    val organization: OrganizationInfo? = null
)

data class EmailEntry(
    val address: String,
    val type: String  // "Personal", "Work", "Other"
)

data class OrganizationInfo(
    val company: String?,
    val title: String?
)

enum class RelationshipType(val displayName: String) {
    UNSET("Not Set"),
    FAMILY("Family"),
    FRIEND("Friend"),
    WORK("Work"),
    ACQUAINTANCE("Acquaintance"),
    SERVICE("Service/Business"),
    OTHER("Other")
}

data class ImportantDate(
    val label: String,
    val date: String,
    val recurring: Boolean = true
)

data class InteractionStats(
    // Message stats
    val lastMessageTimestamp: Long,
    val totalMessageCount: Int,
    val inboundCount: Int,
    val outboundCount: Int,
    val averageMessagesPerWeek: Float,
    val recentTopics: List<String> = emptyList(),

    // Call stats
    val callCount: Int = 0,
    val incomingCallCount: Int = 0,
    val outgoingCallCount: Int = 0,
    val missedCallCount: Int = 0,
    val totalCallDurationSeconds: Long = 0L,
    val lastCallTimestamp: Long = 0L,

    // Combined last interaction (max of lastMessage, lastCall)
    val lastInteractionTimestamp: Long = 0L
)
