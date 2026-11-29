package com.srf.smartime.clipboard

data class ClipboardItem(
    val id: Long,
    val content: String,
    val pinned: Boolean,
    val createdAt: Long
)

data class QuickPhraseItem(
    val id: Long,
    val title: String,
    val content: String,
    val usageCount: Int,
    val createdAt: Long
)
