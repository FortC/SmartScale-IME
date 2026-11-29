package com.srf.smartime.sticker.data

/**
 * 本地无限制表情包元数据实体。
 */
data class StickerItem(
    val id: Long,
    val filePath: String,
    val mimeType: String,
    val isAnimated: Boolean,
    val category: String,
    val tags: String,
    val pinyinTags: String,
    val md5: String,
    val usageCount: Int,
    val createdAt: Long
)
