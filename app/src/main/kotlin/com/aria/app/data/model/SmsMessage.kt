package com.aria.app.data.model

@Deprecated(
    message = "Use Message.Sms instead",
    replaceWith = ReplaceWith("Message.Sms", "com.aria.app.data.model.Message")
)
data class SmsMessage(
    val id: Long,
    val address: String,
    val body: String,
    val timestamp: Long,
    val isRead: Boolean,
    val isOutgoing: Boolean
)
