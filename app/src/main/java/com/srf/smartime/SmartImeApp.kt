package com.srf.smartime

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.srf.engine.ai.OnDeviceTinyLM
import com.srf.engine.english.EnglishLexiconStore
import com.srf.engine.handwriting.HandwritingRecognizer
import com.srf.engine.lexicon.LexiconLoader
import com.srf.engine.lexicon.LexiconStore
import com.srf.engine.pinyin.PinyinEngine
import com.srf.engine.t9.T9PinyinEngine
import com.srf.smartime.ime.KeyFeedbackManager
import com.srf.smartime.sticker.StickerRepository
import com.srf.smartime.sticker.data.SmartDatabaseHelper
import com.srf.smartime.sticker.data.SqliteUserHistoryStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * 全局 Application 单例（针对华为鸿蒙/低端机深度优化启动耗时）：
 * - `onCreate()` 主线程耗时 < 5ms，绝不阻塞输入法服务拉起，杜绝鸿蒙看门狗 ANR。
 * - 35,000+ 大词库、8,000+ 单字与端侧轻量 AI 权重在单后台线程异步预热，完成后自动回调刷新键盘。
 */
class SmartImeApp : Application() {

    lateinit var dbHelper: SmartDatabaseHelper
        private set

    lateinit var userHistoryStore: SqliteUserHistoryStore
        private set

    lateinit var stickerRepository: StickerRepository
        private set

    lateinit var keyFeedbackManager: KeyFeedbackManager
        private set

    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val readyCallbacks = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    private var lexiconStore: LexiconStore? = null

    @Volatile
    private var englishLexiconStore: EnglishLexiconStore? = null

    @Volatile
    private var tinyLm: OnDeviceTinyLM? = null

    @Volatile
    private var handwritingRecognizer: HandwritingRecognizer? = null

    @Volatile
    var isEngineReady: Boolean = false
        private set

    @Volatile
    var engineLoadTimeMs: Long = 0L
        private set

    @Volatile
    var lastDiagnosticError: String? = null
        private set

    override fun onCreate() {
        super.onCreate()
        try {
            dbHelper = SmartDatabaseHelper(this)
            userHistoryStore = SqliteUserHistoryStore(dbHelper)
            stickerRepository = StickerRepository(this, dbHelper)
            keyFeedbackManager = KeyFeedbackManager(this)
        } catch (t: Throwable) {
            recordError("AppInit", t)
        }

        // 所有重 I/O（35,000+ 词库、AI 权重、首发贴纸与常用短语）全部后台异步预热
        bgExecutor.execute {
            try {
                dbHelper.ensureDefaultQuickPhrases()
                stickerRepository.ensureStarterStickers()
            } catch (t: Throwable) {
                recordError("StarterAssets", t)
            }
            ensureEngineLoadedBlocking()
        }
    }

    @Synchronized
    private fun ensureEngineLoadedBlocking() {
        if (isEngineReady) return
        val start = System.currentTimeMillis()
        try {
            val loadedLex = assets.open("dict/pinyin_chars.tsv").use { chars ->
                assets.open("dict/pinyin_words.tsv").use { words ->
                    assets.open("dict/context_bigrams.tsv").use { bigrams ->
                        LexiconLoader.loadAll(chars, words, bigrams)
                    }
                }
            }
            lexiconStore = loadedLex
        } catch (t: Throwable) {
            recordError("LoadLexicon", t)
            if (lexiconStore == null) lexiconStore = LexiconStore()
        }

        try {
            englishLexiconStore = assets.open("dict/english_words.tsv").use { EnglishLexiconStore.load(it) }
        } catch (t: Throwable) {
            recordError("LoadEnglishLexicon", t)
        }

        try {
            tinyLm = assets.open("ai/tiny_lm_weights.bin").use { OnDeviceTinyLM.load(it) }
        } catch (t: Throwable) {
            recordError("LoadTinyLM", t)
        }

        try {
            handwritingRecognizer = assets.open("dict/handwriting_strokes.bin").use {
                HandwritingRecognizer.load(it)
            }
        } catch (t: Throwable) {
            recordError("LoadHandwriting", t)
        }

        engineLoadTimeMs = System.currentTimeMillis() - start
        isEngineReady = true
        val callbacks = ArrayList(readyCallbacks)
        readyCallbacks.clear()
        mainHandler.post {
            for (cb in callbacks) {
                try {
                    cb()
                } catch (_: Throwable) {
                }
            }
        }
    }

    /** 若大词库已加载则立即返回，否则返回空壳保障 0ms 启动，待异步回调后再替换 */
    fun getLexiconIfReady(): LexiconStore = lexiconStore ?: LexiconStore()

    fun getTinyLmIfReady(): OnDeviceTinyLM? = tinyLm

    /** 兼容同步获取入口（主界面统计使用） */
    fun getLexicon(): LexiconStore = lexiconStore ?: LexiconStore()

    fun getEnglishLexicon(): EnglishLexiconStore? = englishLexiconStore

    fun getTinyLm(): OnDeviceTinyLM? = tinyLm

    fun getHandwritingRecognizer(): HandwritingRecognizer? = handwritingRecognizer

    fun createPinyinEngine(): PinyinEngine {
        return PinyinEngine(
            lexicon = getLexiconIfReady(),
            userHistory = userHistoryStore,
            tinyLm = getTinyLmIfReady(),
            englishLexicon = englishLexiconStore
        )
    }

    fun createT9Engine(): T9PinyinEngine {
        return T9PinyinEngine(
            lexicon = getLexiconIfReady(),
            userHistory = userHistoryStore
        )
    }

    /** 监听大词库与 AI 模型异步加载完成（已就绪则立即在主线程执行） */
    fun whenEngineReady(callback: () -> Unit) {
        if (isEngineReady) {
            mainHandler.post(callback)
        } else {
            readyCallbacks.add(callback)
            bgExecutor.execute { ensureEngineLoadedBlocking() }
        }
    }

    fun recordError(tag: String, t: Throwable) {
        lastDiagnosticError = "[$tag] ${t.javaClass.simpleName}: ${t.message}"
    }

    companion object {
        fun from(context: Context): SmartImeApp =
            context.applicationContext as SmartImeApp
    }
}
