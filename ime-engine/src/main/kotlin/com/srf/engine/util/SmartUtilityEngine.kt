package com.srf.engine.util

import java.text.DecimalFormat
import java.util.Calendar
import java.util.Locale

/**
 * 主流输入法效率小工具引擎（纯 Kotlin，零外部依赖）：
 * 1. 拼音快捷输入实时日期/时间/星期（rq/riqi、sj/shijian、xq/xingqi）
 * 2. 聊天算账内联计算器（检测到光标前刚输入 "128+356=" 或 "(15+5)*3=" 时，直接算出结果一键上屏！）
 */
object SmartUtilityEngine {

    private val WEEKDAYS_ZH = arrayOf("", "日", "一", "二", "三", "四", "五", "六")
    private val TRAILING_EXPR_REGEX = Regex("""([0-9]+(?:\.[0-9]+)?(?:\s*[+\-*/×÷]\s*\(?-?[0-9]+(?:\.[0-9]+)?\)?)+|\([0-9+\-*/×÷.\s()]+\)(?:\s*[+\-*/×÷]\s*\(?-?[0-9]+(?:\.[0-9]+)?\)?)*)\s*[=＝]$""")
    private val DECIMAL_FMT = DecimalFormat("0.######")

    /**
     * 根据当前拼音生成实时日期/时间/星期快捷候选。
     */
    fun getDateTimeCandidates(rawPinyin: String, nowMillis: Long = System.currentTimeMillis()): List<String> {
        val clean = rawPinyin.lowercase()
        if (clean.isEmpty()) return emptyList()

        val cal = Calendar.getInstance(Locale.CHINA).apply { timeInMillis = nowMillis }
        val y = cal.get(Calendar.YEAR)
        val m = cal.get(Calendar.MONTH) + 1
        val d = cal.get(Calendar.DAY_OF_MONTH)
        val hh = cal.get(Calendar.HOUR_OF_DAY)
        val mm = cal.get(Calendar.MINUTE)
        val dow = WEEKDAYS_ZH[cal.get(Calendar.DAY_OF_WEEK).coerceIn(1, 7)]

        return when (clean) {
            "rq", "riqi" -> listOf(
                "${y}年${m}月${d}日",
                String.format(Locale.US, "%04d-%02d-%02d", y, m, d),
                "${m}月${d}日 星期$dow"
            )
            "sj", "shijian" -> listOf(
                String.format(Locale.US, "%02d:%02d", hh, mm),
                String.format(Locale.US, "%02d点%02d分", hh, mm)
            )
            "xq", "xingqi" -> listOf(
                "星期$dow",
                "周$dow"
            )
            "jt", "jintian" -> listOf(
                "${m}月${d}日"
            )
            else -> emptyList()
        }
    }

    /**
     * 解析光标前以 `=` 或 `＝` 结尾的四则运算表达式并返回格式化计算结果（如 "合计 128+356=" -> "484"）。
     */
    fun evaluateTrailingEquation(textBeforeCursor: String): String? {
        if (textBeforeCursor.length < 4) return null
        val tail = textBeforeCursor.takeLast(48)
        val lastCh = tail.last()
        if (lastCh != '=' && lastCh != '＝') return null

        val match = TRAILING_EXPR_REGEX.find(tail) ?: return null
        val expr = match.groupValues[1]
            .replace('×', '*')
            .replace('÷', '/')
            .replace(" ", "")
        if (!expr.any { it == '+' || it == '-' || it == '*' || it == '/' }) return null

        val value = try {
            ExpressionParser(expr).parse()
        } catch (_: Throwable) {
            return null
        }
        if (value.isNaN() || value.isInfinite()) return null
        return DECIMAL_FMT.format(value)
    }

    /**
     * 安全的递归下降四则运算解析器（支持括号、小数、一元正负号与标准乘除优先）。
     */
    private class ExpressionParser(private val s: String) {
        private var pos = 0

        fun parse(): Double {
            val res = parseAddSub()
            require(pos == s.length) { "Unexpected trailing char at $pos" }
            return res
        }

        private fun parseAddSub(): Double {
            var left = parseMulDiv()
            while (pos < s.length) {
                when (s[pos]) {
                    '+' -> { pos++; left += parseMulDiv() }
                    '-' -> { pos++; left -= parseMulDiv() }
                    else -> return left
                }
            }
            return left
        }

        private fun parseMulDiv(): Double {
            var left = parseUnary()
            while (pos < s.length) {
                when (s[pos]) {
                    '*' -> { pos++; left *= parseUnary() }
                    '/' -> {
                        pos++
                        val right = parseUnary()
                        require(right != 0.0) { "Division by zero" }
                        left /= right
                    }
                    else -> return left
                }
            }
            return left
        }

        private fun parseUnary(): Double {
            if (pos < s.length && s[pos] == '+') {
                pos++
                return parseUnary()
            }
            if (pos < s.length && s[pos] == '-') {
                pos++
                return -parseUnary()
            }
            return parsePrimary()
        }

        private fun parsePrimary(): Double {
            if (pos < s.length && s[pos] == '(') {
                pos++
                val v = parseAddSub()
                require(pos < s.length && s[pos] == ')') { "Missing ')'" }
                pos++
                return v
            }
            val start = pos
            var hasDot = false
            while (pos < s.length) {
                val ch = s[pos]
                if (ch.isDigit()) {
                    pos++
                } else if (ch == '.' && !hasDot) {
                    hasDot = true
                    pos++
                } else {
                    break
                }
            }
            require(pos > start) { "Expected number at $pos" }
            return s.substring(start, pos).toDouble()
        }
    }
}
