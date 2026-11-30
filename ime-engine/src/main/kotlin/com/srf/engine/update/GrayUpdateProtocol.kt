package com.srf.engine.update

import java.security.MessageDigest

/**
 * DownloadCenter v0.2 灰度检查返回结果模型。
 */
data class UpdateCheckResult(
    val app: String,
    val platform: String,
    val channel: String,
    val latestVersion: String,
    val rolloutPercent: Int,
    val bucket: Int,
    val eligible: Boolean,
    val hasUpdate: Boolean,
    val notes: String,
    val publishedAt: String,
    val totalSizeBytes: Long,
    val installerPath: String?
)

/**
 * 自建应用发布服务（DownloadCenter v0.2）纯 Kotlin 客户端灰度协议实现：
 * - 与服务端 `downloadcenter/protocol.py` 的 `cohort_bucket` / `version_key` 算法逐位一致
 * - 零第三方依赖，可在 JVM 单元测试与 Android 客户端复用
 */
object GrayUpdateProtocol {

    const val DEFAULT_BASE_URL = "https://www.clblog.online/dl"
    const val APP_ID = "smartscale-ime"
    const val PLATFORM = "android"
    const val DEFAULT_CHANNEL = "stable"

    /**
     * 确定性匿名灰度分桶 [0..99]，与服务端 `cohort_bucket(app, client_id)` 逐位一致：
     * `int.from_bytes(sha256(f"{app}:{client_id}")[:4], 'big') % 100`
     */
    fun computeCohortBucket(appId: String, clientId: String): Int {
        val md = MessageDigest.getInstance("SHA-256")
        val raw = md.digest("$appId:$clientId".toByteArray(Charsets.UTF_8))
        val unsigned32 = ((raw[0].toLong() and 0xFFL) shl 24) or
            ((raw[1].toLong() and 0xFFL) shl 16) or
            ((raw[2].toLong() and 0xFFL) shl 8) or
            (raw[3].toLong() and 0xFFL)
        return (unsigned32 % 100L).toInt()
    }

    fun isRolloutEligible(rolloutPercent: Int, bucket: Int): Boolean {
        if (rolloutPercent <= 0) return false
        if (rolloutPercent >= 100) return true
        return bucket in 0 until rolloutPercent
    }

    /**
     * 语义化版本比较（兼容 1.2.3、v1.2.3、1.1fix2 等格式）。
     * 返回 > 0 表示 a > b，< 0 表示 a < b，0 表示相等。
     */
    fun compareVersions(a: String, b: String): Int {
        val ka = parseVersionKey(a)
        val kb = parseVersionKey(b)
        for (i in 0 until 4) {
            if (ka[i] != kb[i]) return ka[i].compareTo(kb[i])
        }
        return 0
    }

    private val VER_REGEX = Regex(
        """^\s*v?(\d+)(?:\.(\d+))?(?:\.(\d+))?(?:fix(\d*))?(?:[-+].*)?\s*$""",
        RegexOption.IGNORE_CASE
    )

    private fun parseVersionKey(v: String): IntArray {
        val m = VER_REGEX.matchEntire(v) ?: return intArrayOf(0, 0, 0, 0)
        val major = m.groupValues[1].toIntOrNull() ?: 0
        val minor = m.groupValues[2].toIntOrNull() ?: 0
        val patch = m.groupValues[3].toIntOrNull() ?: 0
        val fixGroup = m.groups[4]
        val fix = when {
            fixGroup == null -> 0
            fixGroup.value.isEmpty() -> 1
            else -> fixGroup.value.toIntOrNull() ?: 1
        }
        return intArrayOf(major, minor, patch, fix)
    }

    fun buildCheckUrl(
        baseUrl: String = DEFAULT_BASE_URL,
        appId: String = APP_ID,
        platform: String = PLATFORM,
        channel: String = DEFAULT_CHANNEL,
        currentVersion: String,
        cohort: Int
    ): String {
        val cleanBase = baseUrl.trimEnd('/')
        val cleanVer = currentVersion.trim()
        val safeCohort = cohort.coerceIn(0, 99)
        return "$cleanBase/v1/check/$appId/$platform/$channel?current_version=$cleanVer&cohort=$safeCohort"
    }

    /**
     * 构造灰度通道对应版本的原始 APK 下载直链（直接从目标 channel 的指定版本流式下发，
     * 避免灰度期间误下到 installer 通道里的旧版本）。
     */
    fun buildChannelApkDownloadUrl(
        baseUrl: String = DEFAULT_BASE_URL,
        appId: String = APP_ID,
        platform: String = PLATFORM,
        channel: String = DEFAULT_CHANNEL,
        version: String
    ): String {
        val cleanBase = baseUrl.trimEnd('/')
        return "$cleanBase/v1/installer/$appId/$platform/$version?channel=$channel"
    }

    fun buildChannelMetaUrl(
        baseUrl: String = DEFAULT_BASE_URL,
        appId: String = APP_ID,
        platform: String = PLATFORM,
        channel: String = DEFAULT_CHANNEL,
        version: String
    ): String {
        val cleanBase = baseUrl.trimEnd('/')
        return "$cleanBase/v1/installer/$appId/$platform/$version/meta?channel=$channel"
    }

    /**
     * 零依赖轻量解析 `/v1/check/...` 返回的扁平 JSON 对象。
     */
    fun parseCheckResponse(json: String, fallbackBucket: Int = 0): UpdateCheckResult? {
        val latest = extractJsonString(json, "latest_version") ?: return null
        val app = extractJsonString(json, "app") ?: APP_ID
        val platform = extractJsonString(json, "platform") ?: PLATFORM
        val channel = extractJsonString(json, "channel") ?: DEFAULT_CHANNEL
        val rollout = extractJsonInt(json, "rollout_percent") ?: 100
        val bucket = extractJsonInt(json, "bucket") ?: fallbackBucket
        val eligible = extractJsonBoolean(json, "eligible") ?: isRolloutEligible(rollout, bucket)
        val hasUpdate = extractJsonBoolean(json, "has_update") ?: false
        val notes = extractJsonString(json, "notes") ?: ""
        val publishedAt = extractJsonString(json, "published_at") ?: ""
        val totalSize = extractJsonLong(json, "total_size") ?: 0L
        val installerPath = extractJsonString(json, "installer_path")
        return UpdateCheckResult(
            app = app,
            platform = platform,
            channel = channel,
            latestVersion = latest,
            rolloutPercent = rollout,
            bucket = bucket,
            eligible = eligible,
            hasUpdate = hasUpdate,
            notes = notes,
            publishedAt = publishedAt,
            totalSizeBytes = totalSize,
            installerPath = installerPath
        )
    }

    fun parseMetaSha256(json: String): String? = extractJsonString(json, "sha256")

    fun formatSizeHuman(bytes: Long): String {
        if (bytes < 1024L) return "${bytes}B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format("%.1fKB", kb)
        val mb = kb / 1024.0
        return String.format("%.1fMB", mb)
    }

    fun bytesToHexLower(bytes: ByteArray): String {
        val hexChars = "0123456789abcdef"
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = hexChars[v ushr 4]
            out[i * 2 + 1] = hexChars[v and 0x0F]
        }
        return String(out)
    }

    private fun extractJsonString(json: String, key: String): String? {
        val pat = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
        val m = pat.find(json) ?: return null
        return unescapeJsonString(m.groupValues[1])
    }

    private fun extractJsonInt(json: String, key: String): Int? {
        val pat = Regex("\"${Regex.escape(key)}\"\\s*:\\s*(-?\\d+)")
        return pat.find(json)?.groupValues?.get(1)?.toIntOrNull()
    }

    private fun extractJsonLong(json: String, key: String): Long? {
        val pat = Regex("\"${Regex.escape(key)}\"\\s*:\\s*(-?\\d+)")
        return pat.find(json)?.groupValues?.get(1)?.toLongOrNull()
    }

    private fun extractJsonBoolean(json: String, key: String): Boolean? {
        val pat = Regex("\"${Regex.escape(key)}\"\\s*:\\s*(true|false)")
        return when (pat.find(json)?.groupValues?.get(1)) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }

    private fun unescapeJsonString(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (val n = raw[i + 1]) {
                    '"' -> { sb.append('"'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    '/' -> { sb.append('/'); i += 2 }
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'u' -> {
                        if (i + 5 < raw.length) {
                            val code = raw.substring(i + 2, i + 6).toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 6
                            } else {
                                sb.append(c); i++
                            }
                        } else {
                            sb.append(c); i++
                        }
                    }
                    else -> { sb.append(n); i += 2 }
                }
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }
}
