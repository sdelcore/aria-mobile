package com.aria.app.data.model

import android.net.Uri

data class VaultNote(
    val path: String,
    val title: String,
    val lastModified: Long,
    val size: Long,
    val tags: List<String> = emptyList(),
    val links: List<String> = emptyList(),
    val preview: String = "",
    val uri: Uri
)

data class VaultIndex(
    val notes: List<VaultNote>,
    val lastIndexed: Long,
    val totalFiles: Int,
    val indexVersion: Int = 1
)

data class VaultSearchResult(
    val note: VaultNote,
    val matchType: MatchType,
    val score: Float
)

enum class MatchType {
    TITLE,
    TAG,
    CONTENT,
    RECENT,
    LINK
}
