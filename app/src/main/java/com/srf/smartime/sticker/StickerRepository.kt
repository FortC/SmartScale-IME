package com.srf.smartime.sticker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import com.srf.smartime.sticker.data.SmartDatabaseHelper
import com.srf.smartime.sticker.data.StickerItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 无限制本地表情包仓库：
 * - 文件全部保存在应用专属目录 `getExternalFilesDir("stickers")`（无需任何敏感存储权限，容量无上限）
 * - 支持 PNG / JPG / WebP / 动态 GIF 原画无损导入、MD5 自动去重、分类标签与拼音检索
 * - 支持全量本地 ZIP 备份与换机一键还原
 */
class StickerRepository(
    private val context: Context,
    private val db: SmartDatabaseHelper
) {
    val stickerDir: File by lazy {
        val ext = try {
            context.getExternalFilesDir("stickers")
        } catch (_: Throwable) {
            null
        }
        val target = if (ext != null && (ext.exists() || ext.mkdirs())) {
            ext
        } else {
            File(context.filesDir, "stickers").apply { if (!exists()) mkdirs() }
        }
        target
    }

    fun getStickerCount(): Int = db.getStickerCount()

    fun getAllCategories(): List<String> = db.getAllCategories()

    fun getAllStickers(): List<StickerItem> = db.getAllStickers()

    fun getRecentStickers(limit: Int = 80): List<StickerItem> = db.getRecentStickers(limit)

    fun getStickersByCategory(category: String): List<StickerItem> = db.getStickersByCategory(category)

    fun searchMatchingStickers(keyword: String, pinyinQuery: String, limit: Int = 4): List<StickerItem> {
        return db.searchStickers(keyword, pinyinQuery, limit)
    }

    fun recordUsage(id: Long) = db.incrementStickerUsage(id)

    fun updateMeta(id: Long, category: String, tags: String, pinyinTags: String) {
        db.updateStickerMeta(id, category, tags, pinyinTags)
    }

    fun deleteSticker(item: StickerItem) {
        db.deleteSticker(item.id)
        try {
            val f = File(item.filePath)
            if (f.exists()) f.delete()
        } catch (_: Throwable) {
        }
    }

    /**
     * 通过系统 SAF URI 导入单张或多张本地图片/GIF（保留 GIF 动图原始字节不重压缩！）。
     */
    fun importFromUri(
        uri: Uri,
        category: String = "收藏",
        tags: String = "",
        pinyinTags: String = ""
    ): Long? {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        if (bytes.isEmpty()) return null

        val mime = detectMimeType(bytes, context.contentResolver.getType(uri))
        val isAnim = mime == "image/gif"
        val ext = when (mime) {
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/jpeg" -> "jpg"
            else -> "png"
        }
        return saveRawBytes(bytes, ext, mime, isAnim, category, tags, pinyinTags)
    }

    /**
     * 保存 DIY 工坊制作的静态表情包到本地无限库。
     */
    fun saveDiyBitmap(
        bitmap: Bitmap,
        category: String = "DIY作品",
        tags: String,
        pinyinTags: String
    ): Long {
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 95, baos)
        val bytes = baos.toByteArray()
        return saveRawBytes(
            bytes = bytes,
            ext = "png",
            mimeType = "image/png",
            isAnimated = false,
            category = category,
            tags = tags,
            pinyinTags = pinyinTags
        )
    }

    /**
     * 保存 DIY 工坊多帧合成的动态 GIF 表情包到本地无限库。
     */
    fun saveDiyGif(
        gifBytes: ByteArray,
        category: String = "DIY动图",
        tags: String,
        pinyinTags: String
    ): Long {
        return saveRawBytes(
            bytes = gifBytes,
            ext = "gif",
            mimeType = "image/gif",
            isAnimated = true,
            category = category,
            tags = tags,
            pinyinTags = pinyinTags
        )
    }

    private fun saveRawBytes(
        bytes: ByteArray,
        ext: String,
        mimeType: String,
        isAnimated: Boolean,
        category: String,
        tags: String,
        pinyinTags: String
    ): Long {
        val md5 = computeMd5(bytes)
        val existing = db.findStickerByMd5(md5)
        if (existing != null && File(existing.filePath).exists()) {
            return existing.id
        }

        val fileName = "stk_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.$ext"
        val outFile = File(stickerDir, fileName)
        FileOutputStream(outFile).use { it.write(bytes) }

        return db.insertOrGetSticker(
            filePath = outFile.absolutePath,
            mimeType = mimeType,
            isAnimated = isAnimated,
            category = category,
            tags = tags,
            pinyinTags = pinyinTags,
            md5 = md5
        )
    }

    /**
     * 导出全部本地表情包和标签元数据到 ZIP 备份包（换机零丢失）。
     */
    fun exportBackupZip(outputStream: OutputStream): Int {
        val items = db.getAllStickers()
        val manifest = JSONArray()
        var exported = 0
        ZipOutputStream(outputStream).use { zos ->
            for (item in items) {
                val file = File(item.filePath)
                if (!file.exists()) continue
                val entryName = "files/${file.name}"
                zos.putNextEntry(ZipEntry(entryName))
                FileInputStream(file).use { fis -> fis.copyTo(zos) }
                zos.closeEntry()

                val obj = JSONObject().apply {
                    put("file", entryName)
                    put("mimeType", item.mimeType)
                    put("isAnimated", item.isAnimated)
                    put("category", item.category)
                    put("tags", item.tags)
                    put("pinyinTags", item.pinyinTags)
                }
                manifest.put(obj)
                exported++
            }
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write(manifest.toString(2).toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        return exported
    }

    /**
     * 从 ZIP 备份包批量导入还原表情包与分类/标签。
     */
    fun importBackupZip(inputStream: InputStream): Int {
        val fileBytes = HashMap<String, ByteArray>()
        var manifestJson: String? = null
        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val data = zis.readBytes()
                    if (entry.name == "manifest.json") {
                        manifestJson = String(data, Charsets.UTF_8)
                    } else {
                        fileBytes[entry.name] = data
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        var imported = 0
        val metaText = manifestJson
        if (!metaText.isNullOrBlank()) {
            val arr = JSONArray(metaText)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val entryName = obj.optString("file")
                val data = fileBytes[entryName] ?: continue
                val mime = obj.optString("mimeType", detectMimeType(data, null))
                val ext = when (mime) {
                    "image/gif" -> "gif"
                    "image/webp" -> "webp"
                    "image/jpeg" -> "jpg"
                    else -> "png"
                }
                saveRawBytes(
                    bytes = data,
                    ext = ext,
                    mimeType = mime,
                    isAnimated = obj.optBoolean("isAnimated", mime == "image/gif"),
                    category = obj.optString("category", "恢复导入"),
                    tags = obj.optString("tags", ""),
                    pinyinTags = obj.optString("pinyinTags", "")
                )
                imported++
            }
        } else {
            // 兼容用户直接导入普通图片压缩包
            for ((name, data) in fileBytes) {
                val mime = detectMimeType(data, null)
                val ext = when (mime) {
                    "image/gif" -> "gif"
                    "image/webp" -> "webp"
                    "image/jpeg" -> "jpg"
                    else -> "png"
                }
                val baseTag = name.substringAfterLast('/').substringBeforeLast('.')
                saveRawBytes(data, ext, mime, mime == "image/gif", "批量导入", baseTag, "")
                imported++
            }
        }
        return imported
    }

    /**
     * 首次安装自动生成 6 张内置实用文字表情包，让用户立刻能体验发图与拼音联想出图！
     */
    fun ensureStarterStickers() {
        if (db.getStickerCount() > 0) return

        data class Starter(
            val title: String,
            val sub: String,
            val bgColor: String,
            val accentColor: String,
            val tags: String,
            val pinyin: String
        )

        val starters = listOf(
            Starter("好的！", "OK 收到", "#DBEAFE", "#1D4ED8", "好的 收到 ok 没问题", "haode shoudao meiwenti"),
            Starter("哈哈哈哈", "笑死我了", "#FEF3C7", "#D97706", "哈哈 搞笑 开心 笑死", "haha gaoxiao kaixin"),
            Starter("谢谢老板", "大气！", "#DCFCE7", "#15803D", "谢谢 感谢 老板", "xiexie ganxie laoban"),
            Starter("加油冲鸭", "今天也是满分", "#FFE4E6", "#E11D48", "加油 冲 厉害 努力", "jiayou nuli lihai"),
            Starter("收到请放心", "马上安排", "#E0E7FF", "#4338CA", "收到 安排 马上 好的", "shoudao anpai mashang"),
            Starter("摸鱼中...", "勿扰勿cue", "#F3E8FF", "#7E22CE", "摸鱼 休息 下班 无聊", "moyu xiuxi xiaban")
        )

        for (st in starters) {
            val bmp = renderStarterBitmap(st.title, st.sub, st.bgColor, st.accentColor)
            saveDiyBitmap(bmp, category = "默认精选", tags = st.tags, pinyinTags = st.pinyin)
            bmp.recycle()
        }
    }

    private fun renderStarterBitmap(title: String, sub: String, bgHex: String, accentHex: String): Bitmap {
        val size = 360
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(bgHex) }
        val rect = RectF(14f, 14f, size - 14f, size - 14f)
        canvas.drawRoundRect(rect, 44f, 44f, bgPaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 8f
            color = Color.parseColor(accentHex)
        }
        canvas.drawRoundRect(rect, 44f, 44f, borderPaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor(accentHex)
            textAlign = Paint.Align.CENTER
            textSize = if (title.length >= 5) 56f else 68f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val strokePaint = Paint(titlePaint).apply {
            style = Paint.Style.STROKE
            strokeWidth = 10f
            color = Color.WHITE
        }
        canvas.drawText(title, size * 0.5f, size * 0.50f, strokePaint)
        canvas.drawText(title, size * 0.5f, size * 0.50f, titlePaint)

        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#334155")
            textAlign = Paint.Align.CENTER
            textSize = 32f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        canvas.drawText(sub, size * 0.5f, size * 0.72f, subPaint)
        return bmp
    }

    private fun detectMimeType(bytes: ByteArray, fallbackMime: String?): String {
        if (bytes.size >= 6) {
            // GIF87a / GIF89a
            if (bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()) {
                return "image/gif"
            }
            // PNG
            if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte()) {
                return "image/png"
            }
            // JPEG
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) {
                return "image/jpeg"
            }
            // RIFF....WEBP
            if (bytes.size >= 12 &&
                bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte()
            ) {
                return "image/webp"
            }
        }
        return when {
            fallbackMime?.contains("gif", ignoreCase = true) == true -> "image/gif"
            fallbackMime?.contains("webp", ignoreCase = true) == true -> "image/webp"
            fallbackMime?.contains("jpeg", ignoreCase = true) == true ||
                fallbackMime?.contains("jpg", ignoreCase = true) == true -> "image/jpeg"
            else -> "image/png"
        }
    }

    private fun computeMd5(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5").digest(bytes)
        val sb = StringBuilder(32)
        for (b in digest) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }
}
