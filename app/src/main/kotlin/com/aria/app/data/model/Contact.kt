package com.aria.app.data.model

data class Contact(
    val id: Long,
    val displayName: String,
    val phoneNumbers: List<String>
)
