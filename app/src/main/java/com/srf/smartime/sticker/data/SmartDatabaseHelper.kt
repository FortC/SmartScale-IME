package com.srf.smartime.sticker.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.srf.engine.lexicon.UserHistoryStore
import com.srf.smartime.clipboard.ClipboardItem
import com.srf.smartime.clipboard.QuickPhraseItem
import java.util.concurrent.ConcurrentHashMap

/**
 * 统一本地 SQLite 数据库（标准 Android SDK SQLiteOpenHelper，无注解处理器依赖，兼容 Android 8~15）：
 * 1. stickers      - 无限制本地表情包索引（支持分类、标签、拼音检索、MD5去重、使用频率统计）
 * 2. user_words    - 用户自学习词频
 * 3. user_bigrams  - 用户上下文二元习惯
 * 4. tap_bias      - 用户小屏拇指各按键平均偏移校准
 */
class SmartDatabaseHelper(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE stickers (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                file_path TEXT NOT NULL,
                mime_type TEXT NOT NULL,
                is_animated INTEGER NOT NULL DEFAULT 0,
                category TEXT NOT NULL DEFAULT '默认',
                tags TEXT NOT NULL DEFAULT '',
                pinyin_tags TEXT NOT NULL DEFAULT '',
                md5 TEXT NOT NULL UNIQUE,
                usage_count INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_stickers_category ON stickers(category)")
        db.execSQL("CREATE INDEX idx_stickers_usage ON stickers(usage_count DESC, created_at DESC)")

        db.execSQL(
            """
            CREATE TABLE user_words (
                word TEXT PRIMARY KEY,
                pinyin TEXT NOT NULL DEFAULT '',
                freq INTEGER NOT NULL DEFAULT 1,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE user_bigrams (
                prev_token TEXT NOT NULL,
                next_word TEXT NOT NULL,
                freq INTEGER NOT NULL DEFAULT 1,
                PRIMARY KEY (prev_token, next_word)
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE tap_bias (
                key_char TEXT PRIMARY KEY,
                dx REAL NOT NULL DEFAULT 0,
                dy REAL NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        createClipboardAndPhraseTables(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createClipboardAndPhraseTables(db)
        }
    }

    private fun createClipboardAndPhraseTables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS clipboard_history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                content TEXT NOT NULL UNIQUE,
                pinned INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS quick_phrases (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                content TEXT NOT NULL UNIQUE,
                usage_count INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    // ==================== Clipboard History & Quick Phrases ====================

    fun saveClipboardText(raw: String) {
        val text = raw.trim()
        if (text.isEmpty() || text.length > 2000) return
        val now = System.currentTimeMillis()
        val db = writableDatabase
        var existingId: Long? = null
        var existingPinned = 0
        db.rawQuery("SELECT id, pinned FROM clipboard_history WHERE content = ? LIMIT 1", arrayOf(text)).use { c ->
            if (c.moveToFirst()) {
                existingId = c.getLong(0)
                existingPinned = c.getInt(1)
            }
        }
        val cv = ContentValues().apply {
            put("content", text)
            put("pinned", existingPinned)
            put("created_at", now)
        }
        if (existingId != null) {
            db.update("clipboard_history", cv, "id = ?", arrayOf(existingId.toString()))
        } else {
            db.insert("clipboard_history", null, cv)
            // 保留置顶项 + 最近 100 条非置顶项
            db.execSQL(
                """
                DELETE FROM clipboard_history
                WHERE pinned = 0 AND id NOT IN (
                    SELECT id FROM clipboard_history WHERE pinned = 0 ORDER BY created_at DESC LIMIT 100
                )
                """.trimIndent()
            )
        }
    }

    fun getClipboardHistory(limit: Int = 100): List<ClipboardItem> {
        val list = ArrayList<ClipboardItem>()
        readableDatabase.rawQuery(
            "SELECT id, content, pinned, created_at FROM clipboard_history ORDER BY pinned DESC, created_at DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    ClipboardItem(
                        id = c.getLong(0),
                        content = c.getString(1),
                        pinned = c.getInt(2) != 0,
                        createdAt = c.getLong(3)
                    )
                )
            }
        }
        return list
    }

    fun toggleClipboardPin(id: Long) {
        writableDatabase.execSQL(
            "UPDATE clipboard_history SET pinned = CASE WHEN pinned = 0 THEN 1 ELSE 0 END WHERE id = ?",
            arrayOf(id)
        )
    }

    fun deleteClipboardItem(id: Long) {
        writableDatabase.delete("clipboard_history", "id = ?", arrayOf(id.toString()))
    }

    fun clearUnpinnedClipboard() {
        writableDatabase.delete("clipboard_history", "pinned = 0", null)
    }

    fun ensureDefaultQuickPhrases() {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM quick_phrases", null).use { c ->
            if (c.moveToFirst() && c.getInt(0) > 0) return
        }
        val defaults = listOf(
            "收到回复" to "好的，收到，马上处理！",
            "开会稍后" to "稍等一下，我在开会，稍后回复您。",
            "在路上" to "正在路上，马上就到！",
            "感谢支持" to "辛苦了，非常感谢支持！",
            "核对地址" to "麻烦发一下具体收件地址和联系电话～",
            "没问题" to "没问题，交给我来处理，放心吧！"
        )
        for ((title, content) in defaults) {
            addQuickPhrase(title, content)
        }
    }

    fun getQuickPhrases(): List<QuickPhraseItem> {
        val list = ArrayList<QuickPhraseItem>()
        readableDatabase.rawQuery(
            "SELECT id, title, content, usage_count, created_at FROM quick_phrases ORDER BY usage_count DESC, created_at DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    QuickPhraseItem(
                        id = c.getLong(0),
                        title = c.getString(1),
                        content = c.getString(2),
                        usageCount = c.getInt(3),
                        createdAt = c.getLong(4)
                    )
                )
            }
        }
        return list
    }

    fun addQuickPhrase(title: String, content: String): Long {
        val cleanContent = content.trim()
        if (cleanContent.isEmpty()) return -1L
        val cleanTitle = title.trim().ifBlank { cleanContent.take(8) }
        val cv = ContentValues().apply {
            put("title", cleanTitle)
            put("content", cleanContent)
            put("usage_count", 0)
            put("created_at", System.currentTimeMillis())
        }
        return writableDatabase.insertWithOnConflict("quick_phrases", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun bumpQuickPhraseUsage(id: Long) {
        writableDatabase.execSQL(
            "UPDATE quick_phrases SET usage_count = usage_count + 1 WHERE id = ?",
            arrayOf(id)
        )
    }

    fun deleteQuickPhrase(id: Long) {
        writableDatabase.delete("quick_phrases", "id = ?", arrayOf(id.toString()))
    }

    // ==================== Sticker CRUD ====================

    fun insertOrGetSticker(
        filePath: String,
        mimeType: String,
        isAnimated: Boolean,
        category: String,
        tags: String,
        pinyinTags: String,
        md5: String
    ): Long {
        val existing = findStickerByMd5(md5)
        if (existing != null) return existing.id

        val cv = ContentValues().apply {
            put("file_path", filePath)
            put("mime_type", mimeType)
            put("is_animated", if (isAnimated) 1 else 0)
            put("category", category.ifBlank { "默认" })
            put("tags", tags.trim())
            put("pinyin_tags", pinyinTags.trim().lowercase())
            put("md5", md5)
            put("usage_count", 0)
            put("created_at", System.currentTimeMillis())
        }
        return writableDatabase.insert("stickers", null, cv)
    }

    fun findStickerByMd5(md5: String): StickerItem? {
        readableDatabase.rawQuery(
            "SELECT * FROM stickers WHERE md5 = ? LIMIT 1",
            arrayOf(md5)
        ).use { c ->
            return if (c.moveToFirst()) readSticker(c) else null
        }
    }

    fun getStickerCount(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM stickers", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun getAllCategories(): List<String> {
        val list = ArrayList<String>()
        readableDatabase.rawQuery(
            "SELECT DISTINCT category FROM stickers ORDER BY category ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val cat = c.getString(0)
                if (!cat.isNullOrBlank()) list.add(cat)
            }
        }
        return list
    }

    fun getAllStickers(): List<StickerItem> {
        return queryStickers("SELECT * FROM stickers ORDER BY created_at DESC", emptyArray())
    }

    fun getRecentStickers(limit: Int = 60): List<StickerItem> {
        return queryStickers(
            "SELECT * FROM stickers ORDER BY usage_count DESC, created_at DESC LIMIT ?",
            arrayOf(limit.toString())
        )
    }

    fun getStickersByCategory(category: String): List<StickerItem> {
        return queryStickers(
            "SELECT * FROM stickers WHERE category = ? ORDER BY usage_count DESC, created_at DESC",
            arrayOf(category)
        )
    }

    fun searchStickers(keyword: String, pinyinQuery: String, limit: Int): List<StickerItem> {
        val kw = keyword.trim()
        val py = pinyinQuery.trim().lowercase()
        if (kw.isEmpty() && py.isEmpty()) return emptyList()

        val whereParts = ArrayList<String>()
        val args = ArrayList<String>()
        if (kw.isNotEmpty()) {
            whereParts.add("tags LIKE ?")
            args.add("%$kw%")
            whereParts.add("category LIKE ?")
            args.add("%$kw%")
        }
        if (py.length >= 2) {
            whereParts.add("pinyin_tags LIKE ?")
            args.add("%$py%")
        }
        if (whereParts.isEmpty()) return emptyList()

        args.add(limit.toString())
        val sql = "SELECT * FROM stickers WHERE (${whereParts.joinToString(" OR ")}) " +
            "ORDER BY usage_count DESC, created_at DESC LIMIT ?"
        return queryStickers(sql, args.toTypedArray())
    }

    fun updateStickerMeta(id: Long, category: String, tags: String, pinyinTags: String) {
        val cv = ContentValues().apply {
            put("category", category.ifBlank { "默认" })
            put("tags", tags.trim())
            put("pinyin_tags", pinyinTags.trim().lowercase())
        }
        writableDatabase.update("stickers", cv, "id = ?", arrayOf(id.toString()))
    }

    fun incrementStickerUsage(id: Long) {
        writableDatabase.execSQL(
            "UPDATE stickers SET usage_count = usage_count + 1 WHERE id = ?",
            arrayOf(id)
        )
    }

    fun deleteSticker(id: Long) {
        writableDatabase.delete("stickers", "id = ?", arrayOf(id.toString()))
    }

    private fun queryStickers(sql: String, args: Array<String>): List<StickerItem> {
        val result = ArrayList<StickerItem>()
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                result.add(readSticker(c))
            }
        }
        return result
    }

    private fun readSticker(c: Cursor): StickerItem {
        return StickerItem(
            id = c.getLong(c.getColumnIndexOrThrow("id")),
            filePath = c.getString(c.getColumnIndexOrThrow("file_path")),
            mimeType = c.getString(c.getColumnIndexOrThrow("mime_type")),
            isAnimated = c.getInt(c.getColumnIndexOrThrow("is_animated")) != 0,
            category = c.getString(c.getColumnIndexOrThrow("category")),
            tags = c.getString(c.getColumnIndexOrThrow("tags")),
            pinyinTags = c.getString(c.getColumnIndexOrThrow("pinyin_tags")),
            md5 = c.getString(c.getColumnIndexOrThrow("md5")),
            usageCount = c.getInt(c.getColumnIndexOrThrow("usage_count")),
            createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"))
        )
    }

    companion object {
        private const val DB_NAME = "smart_scale_ime.db"
        private const val DB_VERSION = 2
    }
}

/**
 * 基于 SQLite + 内存直读缓存的用户习惯持久化实现（零打字阻塞 + 跨重启保留学习成果）。
 */
class SqliteUserHistoryStore(private val dbHelper: SmartDatabaseHelper) : UserHistoryStore {

    private val wordCache = ConcurrentHashMap<String, Int>()
    private val bigramCache = ConcurrentHashMap<String, ConcurrentHashMap<String, Int>>()
    private val tapBiasX = FloatArray(26)
    private val tapBiasY = FloatArray(26)

    init {
        loadFromDb()
    }

    private fun loadFromDb() {
        try {
            val db = dbHelper.readableDatabase
            db.rawQuery("SELECT word, freq FROM user_words", null).use { c ->
                while (c.moveToNext()) {
                    wordCache[c.getString(0)] = c.getInt(1)
                }
            }
            db.rawQuery("SELECT prev_token, next_word, freq FROM user_bigrams", null).use { c ->
                while (c.moveToNext()) {
                    val prev = c.getString(0)
                    val nxt = c.getString(1)
                    val freq = c.getInt(2)
                    bigramCache.getOrPut(prev) { ConcurrentHashMap() }[nxt] = freq
                }
            }
            db.rawQuery("SELECT key_char, dx, dy FROM tap_bias", null).use { c ->
                while (c.moveToNext()) {
                    val ch = c.getString(0).firstOrNull()?.lowercaseChar() ?: continue
                    val idx = ch - 'a'
                    if (idx in 0..25) {
                        tapBiasX[idx] = c.getFloat(1)
                        tapBiasY[idx] = c.getFloat(2)
                    }
                }
            }
        } catch (_: Throwable) {
            // 首次创建异常容错
        }
    }

    override fun getWordFrequency(word: String): Int = wordCache[word] ?: 0

    override fun getContextTransitions(prevToken: String): Map<String, Int> =
        bigramCache[prevToken] ?: emptyMap()

    override fun recordCommit(prevToken: String?, committedWord: String, pinyin: String) {
        if (committedWord.isBlank()) return
        val nextFreq = (wordCache[committedWord] ?: 0) + 1
        wordCache[committedWord] = nextFreq

        try {
            val db = dbHelper.writableDatabase
            val cv = ContentValues().apply {
                put("word", committedWord)
                put("pinyin", pinyin)
                put("freq", nextFreq)
                put("updated_at", System.currentTimeMillis())
            }
            db.insertWithOnConflict("user_words", null, cv, SQLiteDatabase.CONFLICT_REPLACE)

            if (!prevToken.isNullOrBlank()) {
                saveBigram(db, prevToken, committedWord)
                val lastChar = prevToken.takeLast(1)
                if (lastChar != prevToken) {
                    saveBigram(db, lastChar, committedWord)
                }
            }
        } catch (_: Throwable) {
            // 写入失败不影响前台打字
        }
    }

    private fun saveBigram(db: SQLiteDatabase, prev: String, nextWord: String) {
        val map = bigramCache.getOrPut(prev) { ConcurrentHashMap() }
        val cnt = (map[nextWord] ?: 0) + 1
        map[nextWord] = cnt
        val cv = ContentValues().apply {
            put("prev_token", prev)
            put("next_word", nextWord)
            put("freq", cnt)
        }
        db.insertWithOnConflict("user_bigrams", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun getTapBias(keyChar: Char): Pair<Float, Float> {
        val idx = keyChar.lowercaseChar() - 'a'
        if (idx !in 0..25) return 0f to 0f
        return tapBiasX[idx] to tapBiasY[idx]
    }

    override fun recordTapSample(keyChar: Char, normDx: Float, normDy: Float) {
        val lower = keyChar.lowercaseChar()
        val idx = lower - 'a'
        if (idx !in 0..25) return
        val alpha = 0.06f
        val nx = (tapBiasX[idx] * (1f - alpha) + normDx.coerceIn(-0.4f, 0.4f) * alpha)
            .coerceIn(-0.28f, 0.28f)
        val ny = (tapBiasY[idx] * (1f - alpha) + normDy.coerceIn(-0.4f, 0.4f) * alpha)
            .coerceIn(-0.28f, 0.28f)
        tapBiasX[idx] = nx
        tapBiasY[idx] = ny

        try {
            val cv = ContentValues().apply {
                put("key_char", lower.toString())
                put("dx", nx)
                put("dy", ny)
            }
            dbHelper.writableDatabase.insertWithOnConflict("tap_bias", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        } catch (_: Throwable) {
        }
    }
}
