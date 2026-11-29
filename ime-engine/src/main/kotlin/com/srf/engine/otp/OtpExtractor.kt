package com.srf.engine.otp

/**
 * 提取出的验证码结果。
 * - [code] 验证码正文（通常 4~8 位数字，或明确紧跟令牌关键词的 5~6 位字母数字）
 * - [sender] 识别出的发送方签名（如「微信」「支付宝」「招商银行」）
 * - [confidence] 置信度 [0, 1]
 */
data class OtpMatch(
    val code: String,
    val sender: String,
    val confidence: Float
)

/**
 * 主流输入法级短信/通知验证码语义提取器（纯 Kotlin，零正则回溯风险）：
 *
 * 核心能力：
 * 1. 支持中英文常见验证码触发词（验证码、校验码、动态码、动态密码、确认码、安全码、登录码、令牌、code、OTP、PIN 等）
 * 2. 精准排除干扰数字（银行卡尾号、消费/余额金额、手机号、快递单号、客服热线、日期时间、分钟/小时时长）
 * 3. 支持双模式：
 *    - `extractFromMessage(text)`：严格要求包含验证码语义关键词，避免误把普通账单/快递/通知数字识别为验证码
 *    - `extractFromClipboard(text)`：既支持整条短信，也支持系统“复制验证码”按钮复制的纯 4~8 位独立数字
 */
object OtpExtractor {

    private val OTP_KEYWORDS = listOf(
        "验证码", "校验码", "动态码", "动态密码", "确认码", "安全码",
        "登录码", "激活码", "取件码", "授权码", "口令", "令牌", "短信码",
        "verification code", "security code", "passcode", "login code",
        "auth code", "one-time", "otp", "code", "pin"
    )

    // 出现在数字紧前方时，说明该数字是干扰项而非验证码
    private val NEGATIVE_PREFIXES = listOf(
        "尾号", "卡号", "账号", "账户", "订单号", "订单", "单号", "运单",
        "编号", "金额", "消费", "支出", "收入", "余额", "人民币", "￥", "$",
        "热线", "客服", "电话", "致电", "联系", "拨打", "退订", "回复",
        "满", "减", "约", "共", "第", "房间", "会议室", "年", "月", "日"
    )

    // 出现在数字紧后方时，说明该数字是金额/时间/数量等干扰项
    private val NEGATIVE_SUFFIXES = listOf(
        "元", "块", "角", "分", "分钟", "小时", "秒", "天", "日", "月", "年",
        "折", "倍", "%", "％", "万", "千", "百", "次", "条", "个", "点", "时"
    )

    private val SENDER_REGEX = Regex("""[【\[]([^【】\[\]]{1,16})[】\]]""")
    private val DIGIT_SPAN_REGEX = Regex("""(?<![0-9A-Za-z])\d{4,8}(?![0-9A-Za-z])""")
    private val ALNUM_TOKEN_REGEX = Regex("""(?<![0-9A-Za-z])(?=[A-Z0-9]{5,6}(?![0-9A-Za-z]))(?=.*[A-Z])(?=.*\d)[A-Z0-9]{5,6}""")
    private val PURE_CLIPBOARD_DIGITS = Regex("""^\s*(\d{4,8})\s*$""")

    /**
     * 从短信或系统通知文本中提取验证码（严格语义校验，杜绝账单/快递误报）。
     */
    fun extractFromMessage(rawText: String, title: String = ""): OtpMatch? {
        val combined = if (title.isNotBlank() && !rawText.contains(title)) {
            "$title $rawText"
        } else {
            rawText
        }.trim()
        if (combined.length < 4) return null

        val lower = combined.lowercase()
        val keywordPositions = findKeywordPositions(lower)
        if (keywordPositions.isEmpty()) return null

        val sender = extractSender(combined, title)

        // 1. 优先搜索 4~8 位纯数字候选并按上下文语境打分
        var bestCode: String? = null
        var bestScore = Float.NEGATIVE_INFINITY

        for (m in DIGIT_SPAN_REGEX.findAll(combined)) {
            val code = m.value
            val start = m.range.first
            val end = m.range.last + 1

            // 过滤明显年份（如 2024/2025/2026 且紧跟“年”或横杠）
            if (isLikelyDateOrPhone(combined, code, end)) continue

            val score = scoreCandidate(combined, start, end, keywordPositions)
            if (score > bestScore) {
                bestScore = score
                bestCode = code
            }
        }

        if (bestCode != null && bestScore > 0f) {
            val conf = (0.65f + (bestScore / 40f).coerceIn(0f, 0.34f)).coerceIn(0.6f, 0.99f)
            return OtpMatch(code = bestCode, sender = sender, confidence = conf)
        }

        // 2. 兜底匹配字母+数字令牌（如 Steam 令牌 K9M4P，仅当紧邻“令牌/code/验证码”等关键词时）
        for (m in ALNUM_TOKEN_REGEX.findAll(combined)) {
            val start = m.range.first
            val nearest = minKeywordDistance(start, keywordPositions)
            if (nearest in -3..12) {
                return OtpMatch(code = m.value, sender = sender, confidence = 0.82f)
            }
        }

        return null
    }

    /**
     * 从剪贴板文本提取验证码（支持完整短信，也支持系统一键复制的纯 4~8 位数字）。
     */
    fun extractFromClipboard(clipText: String): OtpMatch? {
        val trimmed = clipText.trim()
        if (trimmed.isEmpty() || trimmed.length > 400) return null

        // 1. 先按完整短信语义提取
        extractFromMessage(trimmed)?.let { return it }

        // 2. 若是纯 4~6 位独立数字（常见于国产 ROM“复制验证码”按钮），允许提取（排除明显年份如 2026）
        val pure = PURE_CLIPBOARD_DIGITS.matchEntire(trimmed)
        if (pure != null) {
            val digits = pure.groupValues[1]
            if (digits.length in 4..6 && !(digits.length == 4 && digits.startsWith("20"))) {
                return OtpMatch(code = digits, sender = "剪贴板", confidence = 0.72f)
            }
        }
        return null
    }

    private fun findKeywordPositions(lowerText: String): List<IntRange> {
        val list = ArrayList<IntRange>()
        for (kw in OTP_KEYWORDS) {
            var idx = lowerText.indexOf(kw)
            while (idx >= 0) {
                // 避免把英文单词中间的子串误判为 "code" / "pin"（例如 "decode"、"shopping"）
                val asciiKw = kw.all { it.code < 128 }
                val validBoundary = if (!asciiKw) {
                    true
                } else {
                    val leftOk = idx == 0 || !lowerText[idx - 1].isLetter()
                    val rightPos = idx + kw.length
                    val rightOk = rightPos >= lowerText.length || !lowerText[rightPos].isLetter()
                    leftOk && rightOk
                }
                if (validBoundary) {
                    list.add(idx until (idx + kw.length))
                }
                idx = lowerText.indexOf(kw, idx + kw.length)
            }
        }
        return list
    }

    private fun scoreCandidate(
        text: String,
        start: Int,
        end: Int,
        keywordRanges: List<IntRange>
    ): Float {
        val prefixWindow = text.substring(maxOf(0, start - 10), start)
        val immediatePrefix = text.substring(maxOf(0, start - 6), start)
        val suffixWindow = text.substring(end, minOf(text.length, end + 6))

        // 强负向过滤：紧跟在“尾号/卡号/金额/客服”等词之后，或紧接“元/分钟/小时/折/%”之前
        for (neg in NEGATIVE_PREFIXES) {
            if (immediatePrefix.contains(neg)) return -50f
        }
        for (suf in NEGATIVE_SUFFIXES) {
            if (suffixWindow.startsWith(suf)) return -50f
        }
        // 排除真正的小数金额（如 128.00 中的 128 或 00），但不误杀句末英文句号（如 "code is 739201."）
        val precededByDecimal = start >= 2 && text[start - 1] == '.' && text[start - 2].isDigit()
        val followedByDecimal = end + 1 < text.length && text[end] == '.' && text[end + 1].isDigit()
        if (precededByDecimal || followedByDecimal) {
            return -50f
        }
        // 排除时间格式（如 14:30）
        if ((start > 0 && text[start - 1] == ':') && start >= 2 && text[start - 2].isDigit()) {
            return -40f
        }
        if (end < text.length && text[end] == ':' && end + 1 < text.length && text[end + 1].isDigit()) {
            return -40f
        }

        // 计算与最近验证码关键词的距离：紧跟在关键词后（如“验证码为：482916”）得分最高！
        var bestProximity = -100f
        for (kr in keywordRanges) {
            val afterGap = start - (kr.last + 1)
            val beforeGap = kr.first - end
            val prox = when {
                afterGap in 0..8 -> 30f - afterGap * 1.5f
                afterGap in 9..20 -> 18f - (afterGap - 8) * 0.8f
                beforeGap in 0..8 -> 24f - beforeGap * 1.5f // 如 "482916 是您的验证码"
                beforeGap in 9..18 -> 12f - (beforeGap - 8) * 0.7f
                else -> 2f
            }
            if (prox > bestProximity) bestProximity = prox
        }

        var score = bestProximity
        val len = end - start
        // 6 位和 4 位是最主流短信验证码长度
        score += when (len) {
            6 -> 8f
            4 -> 6f
            5 -> 4f
            else -> 1f
        }
        // 若紧挨冒号/引号/括号，通常就是目标验证码（例如 验证码：482916 / [8392]）
        if (prefixWindow.endsWith(":") || prefixWindow.endsWith("：") ||
            prefixWindow.endsWith("为") || prefixWindow.endsWith("是") ||
            prefixWindow.endsWith("「") || prefixWindow.endsWith(" ")
        ) {
            score += 4f
        }
        return score
    }

    private fun minKeywordDistance(pos: Int, ranges: List<IntRange>): Int {
        var best = Int.MAX_VALUE
        for (r in ranges) {
            val d = pos - (r.last + 1)
            if (kotlin.math.abs(d) < kotlin.math.abs(best)) best = d
        }
        return best
    }

    private fun isLikelyDateOrPhone(text: String, code: String, end: Int): Boolean {
        if (code.length == 4 && (code.startsWith("19") || code.startsWith("20"))) {
            val next = text.getOrNull(end)
            if (next == '年' || next == '-' || next == '/' || next == '.') return true
        }
        // 常见运营商/银行客服号（10086, 10010, 10000, 955xx, 12306）
        if (code == "10086" || code == "10010" || code == "10000" || code == "12306") return true
        if (code.length == 5 && code.startsWith("955")) return true
        return false
    }

    private fun extractSender(combined: String, title: String): String {
        SENDER_REGEX.find(combined)?.let { m ->
            return m.groupValues[1].trim()
        }
        val cleanTitle = title.trim()
        return if (cleanTitle.isNotEmpty() && cleanTitle.length <= 12) cleanTitle else "短信验证码"
    }
}
