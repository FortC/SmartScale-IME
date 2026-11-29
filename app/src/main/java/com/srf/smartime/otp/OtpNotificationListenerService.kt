package com.srf.smartime.otp

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.srf.engine.otp.OtpExtractor
import com.srf.smartime.prefs.ImePreferences

/**
 * 通道 1（主流输入法推荐主通道）：系统通知监听服务。
 * - Android 8~15 全版本通用，无需敏感 READ_SMS 权限
 * - 自动覆盖系统短信、5G/RCS消息、银行 App、微信/邮箱推送的验证码通知
 * - 全部识别均在本地离线完成，绝不上传任何通知内容
 */
class OtpNotificationListenerService : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val prefs = ImePreferences(this)
        if (!prefs.enableOtpAutofill) return

        // 忽略输入法自身通知
        if (sbn.packageName == packageName) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()

        val body = when {
            bigText.isNotBlank() -> bigText
            text.isNotBlank() -> text
            else -> subText
        }
        if (body.isBlank()) return

        val match = OtpExtractor.extractFromMessage(body, title)
        if (match != null) {
            OtpSessionManager.publishOtp(
                code = match.code,
                sender = match.sender,
                source = "通知"
            )
        }
    }
}
