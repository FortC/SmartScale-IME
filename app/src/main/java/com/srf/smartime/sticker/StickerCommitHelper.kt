package com.srf.smartime.sticker

import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import com.srf.smartime.sticker.data.StickerItem
import java.io.File

/**
 * Android 8~15 通用表情包发送适配器：
 * 1. 优先通过 AndroidX `InputConnectionCompat.commitContent` + `FileProvider` 直发给微信/QQ/钉钉/小红书等宿主 App；
 * 2. 若目标输入框声明不支持图片 MIME（例如普通纯文本备注框），自动降级唤起系统分享转发，保证随时都能发出去。
 */
object StickerCommitHelper {

    enum class SendResult {
        COMMITTED_DIRECT,
        FALLBACK_SHARE,
        FAILED
    }

    fun commitSticker(
        context: Context,
        inputConnection: InputConnection?,
        editorInfo: EditorInfo?,
        sticker: StickerItem
    ): SendResult {
        val file = File(sticker.filePath)
        if (!file.exists()) return SendResult.FAILED

        val authority = "${context.packageName}.stickerprovider"
        val contentUri = try {
            FileProvider.getUriForFile(context, authority, file)
        } catch (_: Throwable) {
            return SendResult.FAILED
        }

        // 1. 优先走标准 CommitContent 直发通道
        if (inputConnection != null && editorInfo != null && supportsMimeType(editorInfo, sticker.mimeType)) {
            val targetPkg = editorInfo.packageName
            if (!targetPkg.isNullOrBlank()) {
                try {
                    context.grantUriPermission(
                        targetPkg,
                        contentUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Throwable) {
                    // 某些定制 ROM 由 INPUT_CONTENT_GRANT_READ_URI_PERMISSION 接管权限
                }
            }

            val desc = ClipDescription(
                sticker.tags.ifBlank { "SmartScale Sticker" },
                arrayOf(sticker.mimeType)
            )
            val contentInfo = InputContentInfoCompat(contentUri, desc, null)
            val ok = try {
                InputConnectionCompat.commitContent(
                    inputConnection,
                    editorInfo,
                    contentInfo,
                    InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION,
                    null
                )
            } catch (_: Throwable) {
                false
            }
            if (ok) return SendResult.COMMITTED_DIRECT
        }

        // 2. 兜底：若目标输入框不支持直发图片，拉起系统分享面板发图
        return try {
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = sticker.mimeType
                putExtra(Intent.EXTRA_STREAM, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(shareIntent, "发送表情包").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            SendResult.FALLBACK_SHARE
        } catch (_: Throwable) {
            SendResult.FAILED
        }
    }

    private fun supportsMimeType(editorInfo: EditorInfo, mimeType: String): Boolean {
        val supported = EditorInfoCompat.getContentMimeTypes(editorInfo)
        if (supported.isEmpty()) return false
        for (pattern in supported) {
            if (ClipDescription.compareMimeTypes(mimeType, pattern)) {
                return true
            }
        }
        return false
    }
}
