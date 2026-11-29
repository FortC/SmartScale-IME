package com.srf.smartime.otp

import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.srf.engine.otp.OtpExtractor
import com.srf.smartime.prefs.ImePreferences
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 短信/通知/剪贴板验证码会话管理器：
 * - 统一汇总三通道捕获到的最新验证码（通知监听 / 剪贴板零权限 / 可选短信广播）
 * - 自动去重、防重复弹出已填充验证码、默认 3 分钟自动过期
 * - 通过监听器实时通知输入法候选栏弹出「一键填充验证码」胶囊
 */
object OtpSessionManager {

    data class ActiveOtp(
        val code: String,
        val sender: String,
        val source: String,
        val receivedAtMs: Long
    ) {
        fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean {
            return nowMs - receivedAtMs > OTP_TTL_MS
        }
    }

    interface OtpListener {
        fun onActiveOtpChanged(otp: ActiveOtp?)
    }

    private const val OTP_TTL_MS = 180_000L // 3 分钟有效期
    private const val DEDUP_WINDOW_MS = 20_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<OtpListener>()

    @Volatile
    private var currentOtp: ActiveOtp? = null

    private val consumedMap = HashMap<String, Long>()

    @Synchronized
    fun getActiveOtp(): ActiveOtp? {
        val cur = currentOtp ?: return null
        if (cur.isExpired()) {
            currentOtp = null
            return null
        }
        return cur
    }

    @Synchronized
    fun publishOtp(code: String, sender: String, source: String) {
        val clean = code.trim()
        if (clean.isEmpty()) return
        val now = System.currentTimeMillis()

        // 清理过期的已消费记录
        val iter = consumedMap.entries.iterator()
        while (iter.hasNext()) {
            if (now - iter.next().value > OTP_TTL_MS) iter.remove()
        }

        // 如果用户刚填充过同一验证码，避免剪贴板二次触发重复弹窗
        val consumedAt = consumedMap[clean]
        if (consumedAt != null && now - consumedAt < OTP_TTL_MS) {
            return
        }

        // 同一验证码短时间内通过多通道（如短信广播+通知监听）同时到达，做去重保留优先信息
        val existing = currentOtp
        if (existing != null && existing.code == clean && now - existing.receivedAtMs < DEDUP_WINDOW_MS) {
            return
        }

        val next = ActiveOtp(
            code = clean,
            sender = sender.ifBlank { "验证码" },
            source = source,
            receivedAtMs = now
        )
        currentOtp = next
        notifyListeners(next)
    }

    @Synchronized
    fun consumeOtp(code: String? = null) {
        val cur = currentOtp
        if (code == null || cur?.code == code) {
            if (cur != null) {
                consumedMap[cur.code] = System.currentTimeMillis()
            }
            currentOtp = null
            notifyListeners(null)
        } else {
            consumedMap[code] = System.currentTimeMillis()
        }
    }

    /**
     * 免权限通道：扫描剪贴板最新文本（支持完整验证码短信或系统“复制验证码”按钮复制的纯数字）。
     */
    fun scanClipboard(context: Context): ActiveOtp? {
        val prefs = ImePreferences(context)
        if (!prefs.enableOtpAutofill) return null

        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val text = try {
            val clip = cm.primaryClip
            if (clip != null && clip.itemCount > 0) {
                clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
            } else {
                ""
            }
        } catch (_: Throwable) {
            ""
        }
        if (text.isBlank()) return getActiveOtp()

        val match = OtpExtractor.extractFromClipboard(text)
        if (match != null) {
            publishOtp(match.code, match.sender, source = "剪贴板")
        }
        return getActiveOtp()
    }

    /** 检查是否已授予系统「通知使用权」（推荐主通道，无需敏感短信权限） */
    fun isNotificationListenerEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        val flat = ComponentName(context, OtpNotificationListenerService::class.java).flattenToString()
        return enabled.split(':').any { it.equals(flat, ignoreCase = true) }
    }

    fun registerListener(listener: OtpListener) {
        listeners.add(listener)
    }

    fun unregisterListener(listener: OtpListener) {
        listeners.remove(listener)
    }

    private fun notifyListeners(otp: ActiveOtp?) {
        mainHandler.post {
            for (l in listeners) {
                l.onActiveOtpChanged(otp)
            }
        }
    }
}
