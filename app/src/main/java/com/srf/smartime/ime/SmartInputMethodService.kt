package com.srf.smartime.ime

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.inputmethodservice.InputMethodService
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.srf.engine.handwriting.StrokePoint
import com.srf.engine.pinyin.Candidate
import com.srf.engine.pinyin.PinyinEngine
import com.srf.engine.t9.T9PinyinEngine
import com.srf.engine.util.SmartUtilityEngine
import com.srf.smartime.R
import com.srf.smartime.SmartImeApp
import com.srf.smartime.diy.DiyStickerActivity
import com.srf.smartime.otp.OtpSessionManager
import com.srf.smartime.prefs.ImePreferences
import com.srf.smartime.prefs.InputLayoutMode
import com.srf.smartime.prefs.KeyboardTheme
import com.srf.smartime.prefs.OneHandMode
import com.srf.smartime.sticker.StickerCommitHelper
import com.srf.smartime.sticker.data.StickerItem
import com.srf.smartime.ui.MainActivity
import com.srf.smartime.ui.MotionEffects
import com.srf.smartime.ui.StickerManagerActivity
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 灵犀小屏输入法核心 InputMethodService（v1.6 全能旗舰版）：
 * - 三大输入模式自由无缝切换：26 键动态防误触全拼 / T9 九宫格拼音（带左侧音节筛选栏） / 离线 4,500 字笔锋手写板
 * - 多档精细震动 + 纯内存 DSP 合成机械键盘轴体音效（HiFi 麻将音 / 青轴 / 茶轴 / 红轴）+ 3D 机械立体键帽
 * - 7 套旗舰皮肤（含赛博机械 RGB / 复古客制化 PBT / 樱花粉黛 / 森系抹茶）+ 相册照片自定义键盘皮肤
 * - 35,135 中文词组 + 3,200 上下文连续联想 + 10,000 英文词库 + 无限本地表情包与多帧 DIY GIF + 免敏感权限验证码填充
 */
class SmartInputMethodService : InputMethodService(),
    DynamicKeyboardView.KeyboardActionListener,
    T9KeyboardView.T9ActionListener,
    HandwritingPadView.HandwritingListener,
    CandidateBarView.CandidateBarListener,
    FeatureHubPanel.FeatureHubListener,
    CandidateExpandPanel.ExpandListener,
    StickerKeyboardPanel.StickerPanelListener,
    ClipboardKeyboardPanel.ClipboardPanelListener,
    OtpSessionManager.OtpListener {

    private enum class ActivePanel { KEYBOARD, FEATURE_HUB, CANDIDATES_EXPAND, STICKERS, CLIPBOARD }

    private lateinit var prefs: ImePreferences
    private lateinit var engine: PinyinEngine
    private lateinit var t9Engine: T9PinyinEngine

    private var rootView: View? = null
    private var candidateBar: CandidateBarView? = null
    private var keyboardView: DynamicKeyboardView? = null
    private var t9KeyboardView: T9KeyboardView? = null
    private var handwritingPadView: HandwritingPadView? = null
    private var featureHubPanel: FeatureHubPanel? = null
    private var expandPanel: CandidateExpandPanel? = null
    private var stickerPanel: StickerKeyboardPanel? = null
    private var clipboardPanel: ClipboardKeyboardPanel? = null

    private var activePanel = ActivePanel.KEYBOARD
    private var lastNonHandwritingMode = InputLayoutMode.QWERTY_26
    private var currentCandidates: List<Candidate> = emptyList()
    private var handwritingCandidates: List<Candidate> = emptyList()
    private var handwritingStrokeCount: Int = 0
    private var suppressIdleAssociations = false

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        applyPreferencesToViews()
        if (key == ImePreferences.KEY_INPUT_LAYOUT && activePanel == ActivePanel.KEYBOARD) {
            clearAllComposingOnModeSwitch()
            switchPanel(ActivePanel.KEYBOARD)
        }
        refreshPredictionAndCandidates()
        refreshOtpBanner()
    }

    private var clipboardManager: ClipboardManager? = null
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        captureClipboardSnapshot()
    }

    override fun onCreate() {
        super.onCreate()
        try {
            prefs = ImePreferences(this)
            prefs.registerListener(prefListener)
            OtpSessionManager.registerListener(this)

            clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            try {
                clipboardManager?.addPrimaryClipChangedListener(clipListener)
            } catch (_: Throwable) {
            }

            val app = SmartImeApp.from(this)
            engine = app.createPinyinEngine()
            t9Engine = app.createT9Engine()

            if (!app.isEngineReady) {
                app.whenEngineReady {
                    val prevComposing = engine.rawEnglishComposing.ifEmpty { engine.composing }
                    val prevCtx = engine.committedContext
                    val prevT9Digits = t9Engine.rawDigits
                    val upgraded = app.createPinyinEngine()
                    val upgradedT9 = app.createT9Engine()
                    if (prevCtx.isNotEmpty()) {
                        upgraded.setExternalContext(prevCtx)
                        upgradedT9.committedContext = prevCtx
                    }
                    prevComposing.forEach { upgraded.appendLetter(it) }
                    prevT9Digits.forEach { upgradedT9.appendDigit(it) }
                    engine = upgraded
                    t9Engine = upgradedT9
                    keyboardView?.userHistoryStore = engine.userHistory
                    applyPreferencesToViews()
                    refreshPredictionAndCandidates()
                }
            }
        } catch (t: Throwable) {
            SmartImeApp.from(this).recordError("ImeOnCreate", t)
            if (!::prefs.isInitialized) prefs = ImePreferences(this)
            if (!::engine.isInitialized) engine = SmartImeApp.from(this).createPinyinEngine()
            if (!::t9Engine.isInitialized) t9Engine = SmartImeApp.from(this).createT9Engine()
        }
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onEvaluateInputViewShown(): Boolean {
        super.onEvaluateInputViewShown()
        return true
    }

    override fun onCreateInputView(): View {
        val themedContext = ContextThemeWrapper(this, R.style.Theme_SmartScaleIME)
        val themedInflater = LayoutInflater.from(themedContext)
        val view = themedInflater.inflate(R.layout.ime_root, null)
        rootView = view
        candidateBar = view.findViewById(R.id.candidate_bar)
        keyboardView = view.findViewById(R.id.dynamic_keyboard_view)
        t9KeyboardView = view.findViewById(R.id.t9_keyboard_view)
        handwritingPadView = view.findViewById(R.id.handwriting_pad_view)
        featureHubPanel = view.findViewById(R.id.feature_hub_panel)
        expandPanel = view.findViewById(R.id.candidate_expand_panel)
        stickerPanel = view.findViewById(R.id.sticker_panel)
        clipboardPanel = view.findViewById(R.id.clipboard_panel)

        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, navBottom)
            insets
        }

        val feedbackMgr = SmartImeApp.from(this).keyFeedbackManager
        candidateBar?.listener = this
        keyboardView?.listener = this
        keyboardView?.userHistoryStore = engine.userHistory
        keyboardView?.feedbackManager = feedbackMgr
        t9KeyboardView?.listener = this
        t9KeyboardView?.feedbackManager = feedbackMgr
        handwritingPadView?.listener = this
        handwritingPadView?.feedbackManager = feedbackMgr
        featureHubPanel?.listener = this
        expandPanel?.listener = this
        stickerPanel?.listener = this
        clipboardPanel?.listener = this

        applyPreferencesToViews()
        switchPanel(ActivePanel.KEYBOARD)
        refreshPredictionAndCandidates(snapLayout = true)
        return view
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        engine.clearComposing()
        t9Engine.clearComposing()
        t9KeyboardView?.resetNumericLayer()
        handwritingPadView?.clearCanvas(notifyEmpty = false)
        handwritingCandidates = emptyList()
        handwritingStrokeCount = 0
        suppressIdleAssociations = false

        val before = currentInputConnection?.getTextBeforeCursor(48, 0)?.toString().orEmpty()
        if (before.isNotBlank()) {
            engine.setExternalContext(before)
            t9Engine.committedContext = engine.committedContext
        } else {
            engine.clearContext()
            t9Engine.committedContext = ""
        }

        val actionId = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val label = when (actionId) {
            EditorInfo.IME_ACTION_SEARCH -> "搜索"
            EditorInfo.IME_ACTION_SEND -> "发送"
            EditorInfo.IME_ACTION_GO -> "前往"
            EditorInfo.IME_ACTION_NEXT -> "下一项"
            EditorInfo.IME_ACTION_DONE -> "完成"
            else -> "换行"
        }
        keyboardView?.enterLabel = label
        t9KeyboardView?.enterLabel = label
        handwritingPadView?.enterLabel = label

        applyPreferencesToViews()
        switchPanel(ActivePanel.KEYBOARD)
        refreshPredictionAndCandidates(snapLayout = true)
        captureClipboardSnapshot()
        refreshOtpBanner()
        refreshInlineCalculator()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        engine.clearComposing()
        t9Engine.clearComposing()
        handwritingPadView?.clearCanvas(notifyEmpty = false)
        handwritingCandidates = emptyList()
        handwritingStrokeCount = 0
        currentInputConnection?.finishComposingText()
        switchPanel(ActivePanel.KEYBOARD)
    }

    override fun onDestroy() {
        super.onDestroy()
        OtpSessionManager.unregisterListener(this)
        try {
            clipboardManager?.removePrimaryClipChangedListener(clipListener)
        } catch (_: Throwable) {
        }
        if (::prefs.isInitialized) {
            prefs.unregisterListener(prefListener)
        }
    }

    override fun onActiveOtpChanged(otp: OtpSessionManager.ActiveOtp?) {
        refreshOtpBanner()
    }

    private fun captureClipboardSnapshot() {
        val cm = clipboardManager ?: return
        val clipText = try {
            val clip = cm.primaryClip
            if (clip != null && clip.itemCount > 0) {
                clip.getItemAt(0).coerceToText(this)?.toString().orEmpty()
            } else {
                ""
            }
        } catch (_: Throwable) {
            ""
        }.trim()

        if (clipText.isNotEmpty()) {
            SmartImeApp.from(this).dbHelper.saveClipboardText(clipText)
            if (::prefs.isInitialized && prefs.enableOtpAutofill) {
                OtpSessionManager.scanClipboard(this)
                refreshOtpBanner()
            }
            if (activePanel == ActivePanel.CLIPBOARD) {
                clipboardPanel?.reload()
            }
        }
    }

    private fun refreshOtpBanner() {
        if (!::prefs.isInitialized || !prefs.enableOtpAutofill) {
            candidateBar?.updateActiveOtp(null)
            return
        }
        candidateBar?.updateActiveOtp(OtpSessionManager.getActiveOtp())
    }

    private fun refreshInlineCalculator() {
        val before = currentInputConnection?.getTextBeforeCursor(48, 0)?.toString().orEmpty()
        val calcRes = SmartUtilityEngine.evaluateTrailingEquation(before)
        candidateBar?.updateCalcResult(calcRes)
    }

    private fun applyPreferencesToViews() {
        val theme = prefs.keyboardTheme
        val layoutMode = prefs.inputLayoutMode
        if (layoutMode != InputLayoutMode.HANDWRITING) {
            lastNonHandwritingMode = layoutMode
        }

        engine.enableFuzzyPinyin = prefs.enableFuzzyPinyin
        engine.enableTypoCorrection = prefs.enableTypoCorrection
        engine.predictor.config = engine.predictor.config.copy(
            enableNeuralAi = prefs.enableNeuralAi
        )

        rootView?.setBackgroundColor(theme.kbBg)
        candidateBar?.enableSmoothMotion = prefs.enableSmoothMotion
        candidateBar?.applyTheme(theme)
        candidateBar?.updateInputLayoutMode(layoutMode)
        featureHubPanel?.syncState(prefs, theme)
        expandPanel?.applyTheme(theme)
        clipboardPanel?.applyTheme(theme.isDark, theme.kbBg, theme.barBg)

        val heightDp = prefs.keyboardHeightLevel.heightDp
        val targetH = (heightDp * resources.displayMetrics.density).roundToInt()

        keyboardView?.let { kv ->
            kv.setPreferredHeightDp(heightDp)
            val lp = kv.layoutParams
            if (lp != null && lp.height != targetH) {
                lp.height = targetH
                kv.layoutParams = lp
            }
            kv.isEnglishMode = prefs.englishMode
            kv.updateStyleConfig(
                mode = prefs.scaleMode,
                morphStrength = prefs.morphStrengthFloat,
                showGlow = prefs.showProbGlow,
                debugHitbox = prefs.showHitboxDebug,
                vibProfile = prefs.vibrationProfile,
                mechSound = prefs.mechanicalSoundProfile,
                soundVol = prefs.soundVolumePercent,
                mech3d = prefs.mechanicalKeycap3d,
                theme = theme,
                handMode = prefs.oneHandMode,
                smoothMotion = prefs.enableSmoothMotion,
                skinPath = prefs.customSkinPath,
                skinKeyAlpha = prefs.customSkinKeyAlphaPercent
            )
        }

        t9KeyboardView?.let { t9v ->
            t9v.setPreferredHeightDp(heightDp)
            val lp = t9v.layoutParams
            if (lp != null && lp.height != targetH) {
                lp.height = targetH
                t9v.layoutParams = lp
            }
            t9v.vibrationProfile = prefs.vibrationProfile
            t9v.soundProfile = prefs.mechanicalSoundProfile
            t9v.soundVolumePercent = prefs.soundVolumePercent
            t9v.mechanicalKeycap3d = prefs.mechanicalKeycap3d
            t9v.enableSmoothMotion = prefs.enableSmoothMotion
            t9v.showProbGlow = prefs.showProbGlow
            t9v.customSkinPath = prefs.customSkinPath
            t9v.customSkinKeyAlphaPercent = prefs.customSkinKeyAlphaPercent
            t9v.oneHandMode = prefs.oneHandMode
            t9v.keyboardTheme = theme
        }

        handwritingPadView?.let { hw ->
            hw.setPreferredHeightDp(heightDp)
            val lp = hw.layoutParams
            if (lp != null && lp.height != targetH) {
                lp.height = targetH
                hw.layoutParams = lp
            }
            hw.vibrationProfile = prefs.vibrationProfile
            hw.soundProfile = prefs.mechanicalSoundProfile
            hw.soundVolumePercent = prefs.soundVolumePercent
            hw.mechanicalKeycap3d = prefs.mechanicalKeycap3d
            hw.customSkinPath = prefs.customSkinPath
            hw.customSkinKeyAlphaPercent = prefs.customSkinKeyAlphaPercent
            hw.keyboardTheme = theme
        }
    }

    private fun refreshPredictionAndCandidates(snapLayout: Boolean = false) {
        when (prefs.inputLayoutMode) {
            InputLayoutMode.T9_9KEY -> refreshT9State()
            InputLayoutMode.HANDWRITING -> refreshHandwritingState()
            InputLayoutMode.QWERTY_26 -> refreshQwertyState(snapLayout)
        }
    }

    private fun refreshT9State() {
        val raw = t9Engine.rawDigits
        val isIdleAssoc = raw.isEmpty()
        currentCandidates = if (isIdleAssoc && suppressIdleAssociations) {
            emptyList()
        } else {
            t9Engine.getCandidates(limit = 44)
        }

        val displayPy = t9Engine.getDisplayComposing(currentCandidates.firstOrNull())
        if (raw.isNotEmpty()) {
            currentInputConnection?.setComposingText(displayPy, 1)
        }

        val sidebarSyls = t9Engine.getSidebarSyllables()
        val digitProbs = t9Engine.predictNextDigitProbabilities()
        t9KeyboardView?.updateT9State(
            composingActive = raw.isNotEmpty(),
            lockedActive = t9Engine.lockedPrefix.isNotEmpty(),
            syllables = sidebarSyls,
            digitProbs = digitProbs
        )

        val topCandText = currentCandidates.firstOrNull()?.text.orEmpty()
        val matchedStickers = if (raw.length >= 2 && topCandText.isNotEmpty()) {
            SmartImeApp.from(this).stickerRepository.searchMatchingStickers(
                keyword = topCandText,
                pinyinQuery = currentCandidates.firstOrNull()?.pinyin.orEmpty(),
                limit = 2
            )
        } else {
            emptyList()
        }

        val hintText = if (raw.isNotEmpty()) "九宫格 T9 · 点左栏锁音节" else ""
        candidateBar?.updateState(
            displayComposing = displayPy,
            aiHint = hintText,
            candidates = currentCandidates,
            matchedStickers = matchedStickers,
            isPhraseAssociationOnly = isIdleAssoc && currentCandidates.isNotEmpty()
        )
        if (activePanel == ActivePanel.CANDIDATES_EXPAND) {
            if (currentCandidates.isEmpty()) switchPanel(ActivePanel.KEYBOARD)
            else expandPanel?.submitCandidates(
                if (isIdleAssoc) "词组连续联想（上文：${t9Engine.committedContext}）" else "九宫格候选 · $displayPy",
                currentCandidates
            )
        }
    }

    private fun refreshHandwritingState() {
        if (handwritingCandidates.isNotEmpty()) {
            currentCandidates = handwritingCandidates
            candidateBar?.updateState(
                displayComposing = "手写 · ${handwritingStrokeCount}画",
                aiHint = "离线 4,500 字识别（点字上屏）",
                candidates = currentCandidates,
                matchedStickers = emptyList(),
                isPhraseAssociationOnly = false
            )
            if (activePanel == ActivePanel.CANDIDATES_EXPAND) {
                expandPanel?.submitCandidates("手写候选 · ${handwritingStrokeCount}画", currentCandidates)
            }
            return
        }

        // 未书写时展示基于上文的词组连续联想（写完「你」直接点出「好/们/的」！）
        currentCandidates = if (suppressIdleAssociations) {
            emptyList()
        } else {
            engine.getCandidates(limit = 32)
        }
        candidateBar?.updateState(
            displayComposing = "",
            aiHint = "",
            candidates = currentCandidates,
            matchedStickers = emptyList(),
            isPhraseAssociationOnly = currentCandidates.isNotEmpty()
        )
    }

    private fun refreshQwertyState(snapLayout: Boolean) {
        val isEn = prefs.englishMode
        val pred = engine.predictNextLetters(isEnglishMode = isEn)
        keyboardView?.updatePredictions(pred.probabilities, snapImmediately = snapLayout)

        val topStr = pred.topChars.take(4).joinToString(" ") { (ch, p) ->
            "$ch ${(p * 100f).roundToInt()}%"
        }

        if (isEn) {
            val rawEn = engine.rawEnglishComposing
            currentCandidates = if (rawEn.isNotEmpty()) engine.getEnglishCandidates(limit = 20) else emptyList()
            if (rawEn.isNotEmpty()) {
                currentInputConnection?.setComposingText(rawEn, 1)
            }
            candidateBar?.updateState(
                displayComposing = if (rawEn.isNotEmpty()) "EN · $rawEn" else "",
                aiHint = "${pred.summary} · $topStr",
                candidates = currentCandidates,
                matchedStickers = emptyList(),
                isPhraseAssociationOnly = false
            )
            if (activePanel == ActivePanel.CANDIDATES_EXPAND) {
                if (currentCandidates.isEmpty()) switchPanel(ActivePanel.KEYBOARD)
                else expandPanel?.submitCandidates("英文候选 · $rawEn", currentCandidates)
            }
            return
        }

        val rawPy = engine.composing
        val isIdleAssoc = rawPy.isEmpty()
        currentCandidates = if (isIdleAssoc && suppressIdleAssociations) {
            emptyList()
        } else {
            engine.getCandidates(limit = 48)
        }

        val displayPy = engine.getDisplayComposing()
        if (rawPy.isNotEmpty()) {
            currentInputConnection?.setComposingText(displayPy, 1)
        }

        val topCandText = currentCandidates.firstOrNull()?.text.orEmpty()
        val matchedStickers = if (rawPy.length >= 2 || (!isIdleAssoc && topCandText.isNotEmpty())) {
            SmartImeApp.from(this).stickerRepository.searchMatchingStickers(
                keyword = topCandText,
                pinyinQuery = rawPy,
                limit = 2
            )
        } else {
            emptyList()
        }

        val hintText = "${pred.summary} · $topStr (${pred.latencyMicros / 1000f}ms)"
        candidateBar?.updateState(
            displayComposing = displayPy,
            aiHint = hintText,
            candidates = currentCandidates,
            matchedStickers = matchedStickers,
            isPhraseAssociationOnly = isIdleAssoc && currentCandidates.isNotEmpty()
        )
        if (activePanel == ActivePanel.CANDIDATES_EXPAND) {
            if (currentCandidates.isEmpty()) switchPanel(ActivePanel.KEYBOARD)
            else expandPanel?.submitCandidates(
                if (isIdleAssoc) "词组连续联想（上文：${engine.committedContext}）" else "全部候选 · $displayPy",
                currentCandidates
            )
        }
    }

    private fun clearAllComposingOnModeSwitch() {
        engine.clearComposing()
        t9Engine.clearComposing()
        t9KeyboardView?.resetNumericLayer()
        handwritingPadView?.clearCanvas(notifyEmpty = false)
        handwritingCandidates = emptyList()
        handwritingStrokeCount = 0
        currentInputConnection?.finishComposingText()
    }

    private fun switchInputLayoutMode(target: InputLayoutMode, toast: Boolean = false) {
        if (prefs.inputLayoutMode == target && activePanel == ActivePanel.KEYBOARD) return
        clearAllComposingOnModeSwitch()
        prefs.inputLayoutMode = target
        applyPreferencesToViews()
        switchPanel(ActivePanel.KEYBOARD)
        refreshPredictionAndCandidates(snapLayout = true)
        if (toast) {
            Toast.makeText(this, "已切换：${target.displayName}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun syncContextFromExternal(text: String) {
        if (text.isNotEmpty()) {
            engine.setExternalContext(text)
            t9Engine.committedContext = engine.committedContext
        } else {
            engine.clearContext()
            t9Engine.committedContext = ""
        }
    }

    // ==================== DynamicKeyboardView.KeyboardActionListener ====================

    override fun onLetterPressed(letter: Char, shifted: Boolean, usedBayesianFix: Boolean) {
        suppressIdleAssociations = false
        if (prefs.englishMode) {
            val ch = if (shifted) letter.uppercaseChar() else letter.lowercaseChar()
            engine.appendLetter(ch)
            refreshPredictionAndCandidates()
            return
        }
        engine.appendLetter(letter)
        refreshPredictionAndCandidates()
    }

    override fun onSymbolPressed(text: String) {
        suppressIdleAssociations = true
        if (engine.composing.isNotEmpty()) {
            if (prefs.englishMode) {
                val raw = engine.rawEnglishComposing
                engine.clearComposing()
                currentInputConnection?.commitText(raw, 1)
            } else {
                commitTopCandidateOrRaw()
            }
        }
        currentInputConnection?.commitText(text, 1)
        syncContextFromExternal("")
        refreshPredictionAndCandidates()
        refreshInlineCalculator()
    }

    override fun onBackspace() {
        if (engine.backspace()) {
            if (engine.composing.isEmpty()) {
                currentInputConnection?.setComposingText("", 1)
            }
            refreshPredictionAndCandidates()
        } else {
            suppressIdleAssociations = true
            sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            val before = currentInputConnection?.getTextBeforeCursor(4, 0)?.toString().orEmpty()
            syncContextFromExternal(before)
            refreshPredictionAndCandidates()
            refreshInlineCalculator()
        }
    }

    override fun onClearComposing() {
        if (engine.composing.isNotEmpty()) {
            engine.clearComposing()
            currentInputConnection?.setComposingText("", 1)
            refreshPredictionAndCandidates()
        }
    }

    override fun onSpace() {
        if (prefs.englishMode) {
            if (engine.composing.isNotEmpty()) {
                val top = currentCandidates.firstOrNull()?.text ?: engine.rawEnglishComposing
                engine.clearComposing()
                currentInputConnection?.commitText("$top ", 1)
            } else {
                currentInputConnection?.commitText(" ", 1)
            }
            refreshPredictionAndCandidates()
            return
        }

        if (engine.composing.isNotEmpty()) {
            commitTopCandidateOrRaw()
            refreshPredictionAndCandidates()
        } else {
            suppressIdleAssociations = true
            currentInputConnection?.commitText(" ", 1)
            refreshPredictionAndCandidates()
        }
    }

    override fun onMoveCursor(delta: Int) {
        if (engine.composing.isNotEmpty()) {
            if (prefs.englishMode) {
                val raw = engine.rawEnglishComposing
                engine.clearComposing()
                currentInputConnection?.commitText(raw, 1)
            } else {
                commitTopCandidateOrRaw()
            }
            refreshPredictionAndCandidates()
        }
        val keyCode = if (delta < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        repeat(abs(delta).coerceAtMost(8)) {
            sendDownUpKeyEvents(keyCode)
        }
    }

    override fun onEnter() {
        if (engine.composing.isNotEmpty()) {
            val raw = if (prefs.englishMode) engine.rawEnglishComposing else engine.composing
            engine.clearComposing()
            currentInputConnection?.commitText(raw, 1)
            refreshPredictionAndCandidates()
            refreshInlineCalculator()
            return
        }
        performEditorEnterAction()
    }

    override fun onToggleLanguage() {
        if (engine.composing.isNotEmpty()) {
            if (prefs.englishMode) {
                val raw = engine.rawEnglishComposing
                engine.clearComposing()
                currentInputConnection?.commitText(raw, 1)
            } else {
                commitTopCandidateOrRaw()
            }
        }
        prefs.englishMode = !prefs.englishMode
        suppressIdleAssociations = false
        applyPreferencesToViews()
        refreshPredictionAndCandidates()
    }

    override fun onOpenStickers() {
        switchPanel(if (activePanel == ActivePanel.STICKERS) ActivePanel.KEYBOARD else ActivePanel.STICKERS)
    }

    override fun onOneHandModeChanged(mode: OneHandMode) {
        prefs.oneHandMode = mode
        Toast.makeText(this, "已切换：${mode.displayName}", Toast.LENGTH_SHORT).show()
    }

    // ==================== T9KeyboardView.T9ActionListener ====================

    override fun onT9DigitPressed(digit: Char) {
        suppressIdleAssociations = false
        t9Engine.appendDigit(digit)
        refreshPredictionAndCandidates()
    }

    override fun onT9SidebarSyllableClicked(syllable: String) {
        if (t9Engine.lockSidebarSyllable(syllable)) {
            refreshPredictionAndCandidates()
        }
    }

    override fun onT9UnlockSyllable() {
        if (t9Engine.unlockLastSyllable()) {
            refreshPredictionAndCandidates()
        }
    }

    override fun onT9SymbolPressed(text: String) {
        suppressIdleAssociations = true
        if (t9Engine.rawDigits.isNotEmpty()) {
            commitTopCandidateOrRaw()
        }
        currentInputConnection?.commitText(text, 1)
        syncContextFromExternal("")
        refreshPredictionAndCandidates()
        refreshInlineCalculator()
    }

    override fun onT9Backspace() {
        if (t9Engine.backspace()) {
            if (t9Engine.rawDigits.isEmpty()) {
                currentInputConnection?.setComposingText("", 1)
            }
            refreshPredictionAndCandidates()
        } else {
            suppressIdleAssociations = true
            sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            val before = currentInputConnection?.getTextBeforeCursor(4, 0)?.toString().orEmpty()
            syncContextFromExternal(before)
            refreshPredictionAndCandidates()
            refreshInlineCalculator()
        }
    }

    override fun onT9ClearComposing() {
        if (t9Engine.rawDigits.isNotEmpty()) {
            t9Engine.clearComposing()
            currentInputConnection?.setComposingText("", 1)
            refreshPredictionAndCandidates()
        }
    }

    override fun onT9Space() {
        if (t9Engine.rawDigits.isNotEmpty()) {
            commitTopCandidateOrRaw()
            refreshPredictionAndCandidates()
        } else {
            suppressIdleAssociations = true
            currentInputConnection?.commitText(" ", 1)
            refreshPredictionAndCandidates()
        }
    }

    override fun onT9MoveCursor(delta: Int) {
        if (t9Engine.rawDigits.isNotEmpty()) {
            commitTopCandidateOrRaw()
            refreshPredictionAndCandidates()
        }
        val keyCode = if (delta < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        repeat(abs(delta).coerceAtMost(8)) {
            sendDownUpKeyEvents(keyCode)
        }
    }

    override fun onT9Enter() {
        if (t9Engine.rawDigits.isNotEmpty()) {
            commitTopCandidateOrRaw()
            refreshPredictionAndCandidates()
            refreshInlineCalculator()
            return
        }
        performEditorEnterAction()
    }

    override fun onT9SwitchToQwerty() {
        switchInputLayoutMode(InputLayoutMode.QWERTY_26)
    }

    override fun onT9SwitchToHandwriting() {
        switchInputLayoutMode(InputLayoutMode.HANDWRITING)
    }

    override fun onT9OneHandModeChanged(mode: OneHandMode) {
        prefs.oneHandMode = mode
        Toast.makeText(this, "已切换：${mode.displayName}", Toast.LENGTH_SHORT).show()
    }

    // ==================== HandwritingPadView.HandwritingListener ====================

    override fun onHandwritingStrokesUpdated(strokes: List<List<StrokePoint>>) {
        handwritingStrokeCount = strokes.size
        if (strokes.isEmpty()) {
            handwritingCandidates = emptyList()
            refreshPredictionAndCandidates()
            return
        }
        suppressIdleAssociations = false
        val recognizer = SmartImeApp.from(this).getHandwritingRecognizer()
        if (recognizer == null) {
            Toast.makeText(this, "手写字库正在初始化，请稍候…", Toast.LENGTH_SHORT).show()
            return
        }
        val hits = recognizer.recognize(strokes, limit = 18)
        handwritingCandidates = hits.mapIndexed { idx, h ->
            Candidate(
                text = h.text,
                pinyin = engine.lexicon.lookupPinyin(h.text) ?: "",
                consumedComposingLen = 0,
                score = 3000f - idx * 80f,
                source = Candidate.Source.SINGLE_CHAR
            )
        }
        refreshPredictionAndCandidates()
    }

    override fun onHandwritingCommitTopOrSpace() {
        val top = handwritingCandidates.firstOrNull()
        if (top != null) {
            onCandidateSelected(top)
        } else {
            suppressIdleAssociations = true
            currentInputConnection?.commitText(" ", 1)
            refreshPredictionAndCandidates()
        }
    }

    override fun onHandwritingCommitTopOrEnter() {
        val top = handwritingCandidates.firstOrNull()
        if (top != null) {
            onCandidateSelected(top)
            return
        }
        performEditorEnterAction()
    }

    override fun onHandwritingBackspaceWhenEmpty() {
        suppressIdleAssociations = true
        sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
        val before = currentInputConnection?.getTextBeforeCursor(4, 0)?.toString().orEmpty()
        syncContextFromExternal(before)
        refreshPredictionAndCandidates()
        refreshInlineCalculator()
    }

    override fun onHandwritingSymbolPressed(symbol: String) {
        val top = handwritingCandidates.firstOrNull()
        if (top != null) {
            onCandidateSelected(top)
        }
        suppressIdleAssociations = true
        currentInputConnection?.commitText(symbol, 1)
        syncContextFromExternal("")
        refreshPredictionAndCandidates()
        refreshInlineCalculator()
    }

    override fun onHandwritingSwitchToQwerty() {
        switchInputLayoutMode(InputLayoutMode.QWERTY_26)
    }

    override fun onHandwritingSwitchToT9() {
        switchInputLayoutMode(InputLayoutMode.T9_9KEY)
    }

    // ==================== Shared Commit & Enter Logic ====================

    private fun performEditorEnterAction() {
        engine.clearComposing()
        t9Engine.clearComposing()
        suppressIdleAssociations = true
        val info = currentInputEditorInfo
        val action = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val handled = if (action != EditorInfo.IME_ACTION_NONE &&
            action != EditorInfo.IME_ACTION_UNSPECIFIED &&
            (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0
        ) {
            currentInputConnection?.performEditorAction(action) == true
        } else {
            false
        }
        if (!handled) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
        syncContextFromExternal("")
        refreshPredictionAndCandidates()
        refreshInlineCalculator()
    }

    private fun commitTopCandidateOrRaw() {
        val top = currentCandidates.firstOrNull()
        if (top != null) {
            onCandidateSelected(top)
            return
        }
        if (prefs.inputLayoutMode == InputLayoutMode.T9_9KEY && t9Engine.rawDigits.isNotEmpty()) {
            val raw = t9Engine.rawDigits
            t9Engine.clearComposing()
            currentInputConnection?.commitText(raw, 1)
        } else if (engine.composing.isNotEmpty()) {
            val raw = engine.composing
            engine.clearComposing()
            currentInputConnection?.commitText(raw, 1)
        }
    }

    // ==================== CandidateBarView & CandidateExpandPanel ====================

    override fun onCandidateSelected(candidate: Candidate) {
        suppressIdleAssociations = false
        when (prefs.inputLayoutMode) {
            InputLayoutMode.HANDWRITING -> {
                val result = engine.commitCandidate(candidate.copy(consumedComposingLen = 0))
                t9Engine.committedContext = engine.committedContext
                currentInputConnection?.commitText(result.committedText, 1)
                currentInputConnection?.finishComposingText()
                handwritingCandidates = emptyList()
                handwritingStrokeCount = 0
                handwritingPadView?.clearCanvas(notifyEmpty = false)
                if (activePanel == ActivePanel.CANDIDATES_EXPAND) switchPanel(ActivePanel.KEYBOARD)
                refreshPredictionAndCandidates()
                refreshInlineCalculator()
            }
            InputLayoutMode.T9_9KEY -> {
                val result = t9Engine.commitCandidate(candidate)
                engine.setExternalContext(t9Engine.committedContext)
                currentInputConnection?.commitText(result.committedText, 1)
                if (result.remainingComposing.isEmpty()) {
                    currentInputConnection?.finishComposingText()
                    if (activePanel == ActivePanel.CANDIDATES_EXPAND) switchPanel(ActivePanel.KEYBOARD)
                }
                refreshPredictionAndCandidates()
                refreshInlineCalculator()
            }
            InputLayoutMode.QWERTY_26 -> {
                if (prefs.englishMode) {
                    engine.clearComposing()
                    currentInputConnection?.commitText("${candidate.text} ", 1)
                    if (activePanel == ActivePanel.CANDIDATES_EXPAND) switchPanel(ActivePanel.KEYBOARD)
                    refreshPredictionAndCandidates()
                    return
                }
                val result = engine.commitCandidate(candidate)
                t9Engine.committedContext = engine.committedContext
                currentInputConnection?.commitText(result.committedText, 1)
                if (result.remainingComposing.isEmpty()) {
                    currentInputConnection?.finishComposingText()
                    if (activePanel == ActivePanel.CANDIDATES_EXPAND) switchPanel(ActivePanel.KEYBOARD)
                }
                refreshPredictionAndCandidates()
                refreshInlineCalculator()
            }
        }
    }

    override fun onExpandedCandidateSelected(candidate: Candidate) {
        onCandidateSelected(candidate)
    }

    override fun onCloseExpandPanel() {
        switchPanel(ActivePanel.KEYBOARD)
    }

    override fun onToggleExpandCandidates() {
        if (activePanel == ActivePanel.CANDIDATES_EXPAND) {
            switchPanel(ActivePanel.KEYBOARD)
        } else if (currentCandidates.isNotEmpty()) {
            switchPanel(ActivePanel.CANDIDATES_EXPAND)
        }
    }

    override fun onDismissAssociationToToolbar() {
        suppressIdleAssociations = true
        refreshPredictionAndCandidates()
    }

    override fun onToggleFeatureHub() {
        switchPanel(if (activePanel == ActivePanel.FEATURE_HUB) ActivePanel.KEYBOARD else ActivePanel.FEATURE_HUB)
    }

    override fun onToggleQwertyOrT9() {
        val target = when (prefs.inputLayoutMode) {
            InputLayoutMode.QWERTY_26 -> InputLayoutMode.T9_9KEY
            InputLayoutMode.T9_9KEY -> InputLayoutMode.QWERTY_26
            InputLayoutMode.HANDWRITING -> InputLayoutMode.T9_9KEY
        }
        switchInputLayoutMode(target, toast = true)
    }

    override fun onToggleHandwriting() {
        val target = if (prefs.inputLayoutMode == InputLayoutMode.HANDWRITING) {
            lastNonHandwritingMode
        } else {
            InputLayoutMode.HANDWRITING
        }
        switchInputLayoutMode(target, toast = true)
    }

    // ==================== FeatureHubPanel.FeatureHubListener ====================

    override fun onHubCycleInputLayout() {
        val next = prefs.cycleInputLayoutMode()
        clearAllComposingOnModeSwitch()
        applyPreferencesToViews()
        featureHubPanel?.syncState(prefs, prefs.keyboardTheme)
        Toast.makeText(this, "输入模式：${next.displayName}", Toast.LENGTH_SHORT).show()
    }

    override fun onHubCycleMechSound() {
        val next = prefs.cycleMechanicalSoundProfile()
        applyPreferencesToViews()
        featureHubPanel?.syncState(prefs, prefs.keyboardTheme)
        SmartImeApp.from(this).keyFeedbackManager.trigger(
            prefs.vibrationProfile,
            next,
            prefs.soundVolumePercent,
            KeyFeedbackManager.KeyRole.NORMAL,
            ignoreRingerSilent = true
        )
        Toast.makeText(this, "机械音效：${next.displayName}", Toast.LENGTH_SHORT).show()
    }

    override fun onHubCycleVibration() {
        val next = prefs.cycleVibrationProfile()
        applyPreferencesToViews()
        featureHubPanel?.syncState(prefs, prefs.keyboardTheme)
        SmartImeApp.from(this).keyFeedbackManager.performVibration(next, KeyFeedbackManager.KeyRole.NORMAL)
        Toast.makeText(this, "震动反馈：${next.displayName}", Toast.LENGTH_SHORT).show()
    }

    override fun onHubCycleScaleMode() {
        val next = prefs.cycleScaleMode()
        applyPreferencesToViews()
        refreshPredictionAndCandidates()
        featureHubPanel?.syncState(prefs, prefs.keyboardTheme)
        Toast.makeText(this, "26键防误触：${next.displayName}", Toast.LENGTH_SHORT).show()
    }

    override fun onHubCycleTheme() {
        onCycleTheme()
        featureHubPanel?.syncState(prefs, prefs.keyboardTheme)
    }

    override fun onHubCycleOneHand() {
        val next = prefs.cycleOneHandMode()
        applyPreferencesToViews()
        featureHubPanel?.syncState(prefs, prefs.keyboardTheme)
        Toast.makeText(this, "单手模式：${next.displayName}", Toast.LENGTH_SHORT).show()
    }

    override fun onHubLaunchDiy() {
        val intent = Intent(this, DiyStickerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    override fun onHubOpenSettings() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    override fun onCloseFeatureHub() {
        switchPanel(ActivePanel.KEYBOARD)
    }

    override fun onSuggestedStickerClicked(sticker: StickerItem) {
        clearAllComposingOnModeSwitch()
        sendStickerToHostApp(sticker)
        refreshPredictionAndCandidates()
    }

    override fun onOtpFillClicked(otp: OtpSessionManager.ActiveOtp) {
        clearAllComposingOnModeSwitch()
        currentInputConnection?.commitText(otp.code, 1)
        OtpSessionManager.consumeOtp(otp.code)
        refreshOtpBanner()
        refreshPredictionAndCandidates()
    }

    override fun onOtpDismissClicked(otp: OtpSessionManager.ActiveOtp) {
        OtpSessionManager.consumeOtp(otp.code)
        refreshOtpBanner()
    }

    override fun onCalcResultClicked(result: String) {
        currentInputConnection?.commitText(result, 1)
        candidateBar?.updateCalcResult(null)
    }

    override fun onCycleTheme() {
        val themes = KeyboardTheme.entries
        val next = themes[(themes.indexOf(prefs.keyboardTheme) + 1) % themes.size]
        prefs.customSkinPath = ""
        prefs.keyboardTheme = next
        applyPreferencesToViews()
        refreshPredictionAndCandidates()
        Toast.makeText(this, "皮肤已切换：${next.displayName}", Toast.LENGTH_SHORT).show()
    }

    override fun onToggleClipboardPanel() {
        switchPanel(if (activePanel == ActivePanel.CLIPBOARD) ActivePanel.KEYBOARD else ActivePanel.CLIPBOARD)
    }

    override fun onToggleStickerPanel() {
        switchPanel(if (activePanel == ActivePanel.STICKERS) ActivePanel.KEYBOARD else ActivePanel.STICKERS)
    }

    override fun onHideKeyboard() {
        requestHideSelf(0)
    }

    // ==================== Sticker & Clipboard Panel Listeners ====================

    override fun onStickerSelected(sticker: StickerItem) {
        sendStickerToHostApp(sticker)
    }

    override fun onCloseStickerPanel() {
        switchPanel(ActivePanel.KEYBOARD)
    }

    override fun onOpenStickerManager() {
        val intent = Intent(this, StickerManagerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    override fun onOpenDiyFromPanel() {
        onHubLaunchDiy()
    }

    override fun onInsertTextFromPanel(text: String) {
        clearAllComposingOnModeSwitch()
        currentInputConnection?.commitText(text, 1)
        refreshPredictionAndCandidates()
        refreshInlineCalculator()
    }

    override fun onCloseClipboardPanel() {
        switchPanel(ActivePanel.KEYBOARD)
    }

    private fun switchPanel(panel: ActivePanel) {
        val prev = activePanel
        activePanel = panel
        val anim = ::prefs.isInitialized && prefs.enableSmoothMotion && (prev != panel)
        val layoutMode = if (::prefs.isInitialized) prefs.inputLayoutMode else InputLayoutMode.QWERTY_26

        fun toggleView(v: View?, show: Boolean) {
            if (v == null) return
            if (show) MotionEffects.showPanelSmooth(v, animated = anim)
            else MotionEffects.hidePanelSmooth(v, animated = anim)
        }

        val showKb = (panel == ActivePanel.KEYBOARD)
        toggleView(keyboardView, showKb && layoutMode == InputLayoutMode.QWERTY_26)
        toggleView(t9KeyboardView, showKb && layoutMode == InputLayoutMode.T9_9KEY)
        toggleView(handwritingPadView, showKb && layoutMode == InputLayoutMode.HANDWRITING)
        toggleView(featureHubPanel, panel == ActivePanel.FEATURE_HUB)
        toggleView(expandPanel, panel == ActivePanel.CANDIDATES_EXPAND)
        toggleView(stickerPanel, panel == ActivePanel.STICKERS)
        toggleView(clipboardPanel, panel == ActivePanel.CLIPBOARD)

        candidateBar?.setHighlightedTab(
            when (panel) {
                ActivePanel.FEATURE_HUB -> CandidateBarView.HighlightTab.HUB
                ActivePanel.STICKERS -> CandidateBarView.HighlightTab.STICKERS
                ActivePanel.CLIPBOARD -> CandidateBarView.HighlightTab.CLIPBOARD
                else -> CandidateBarView.HighlightTab.NONE
            }
        )

        when (panel) {
            ActivePanel.FEATURE_HUB -> featureHubPanel?.syncState(prefs, prefs.keyboardTheme)
            ActivePanel.CANDIDATES_EXPAND -> {
                val title = when (layoutMode) {
                    InputLayoutMode.HANDWRITING -> "手写识别候选"
                    InputLayoutMode.T9_9KEY -> "九宫格候选 · ${t9Engine.getDisplayComposing(currentCandidates.firstOrNull())}"
                    InputLayoutMode.QWERTY_26 -> if (prefs.englishMode) {
                        "英文候选 · ${engine.rawEnglishComposing}"
                    } else if (engine.composing.isEmpty()) {
                        "词组连续联想（上文：${engine.committedContext}）"
                    } else {
                        "全部候选 · ${engine.getDisplayComposing()}"
                    }
                }
                expandPanel?.submitCandidates(title, currentCandidates)
            }
            ActivePanel.STICKERS -> stickerPanel?.reloadStickers()
            ActivePanel.CLIPBOARD -> {
                captureClipboardSnapshot()
                clipboardPanel?.reload()
            }
            ActivePanel.KEYBOARD -> { }
        }
    }

    private fun sendStickerToHostApp(sticker: StickerItem) {
        val ic = currentInputConnection
        val info = currentInputEditorInfo
        val result = StickerCommitHelper.commitSticker(this, ic, info, sticker)
        SmartImeApp.from(this).stickerRepository.recordUsage(sticker.id)
        when (result) {
            StickerCommitHelper.SendResult.COMMITTED_DIRECT -> { }
            StickerCommitHelper.SendResult.FALLBACK_SHARE -> {
                Toast.makeText(this, R.string.sticker_fallback_share, Toast.LENGTH_SHORT).show()
            }
            StickerCommitHelper.SendResult.FAILED -> {
                Toast.makeText(this, "发送失败，请检查表情包文件是否存在", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
