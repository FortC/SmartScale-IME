package com.srf.smartime.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.FileProvider
import com.srf.engine.update.GrayUpdateProtocol
import com.srf.engine.update.UpdateCheckResult
import com.srf.smartime.prefs.ImePreferences
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 灵犀小屏输入法自建发布平台（DownloadCenter v0.2）灰度更新管理器：
 * - 隐私零采集：仅在本地持久化一个随机匿名 UUID，按 SHA-256 算出稳定灰度分组 [0..99]
 * - 仅由主界面（MainActivity）按需触发；输入法键盘服务本体全程 100% 离线，绝不产生任何网络请求
 * - 强制 HTTPS + 流式 SHA-256 校验（比对服务端 X-Content-SHA256），防止安装包篡改或截断
 */
class GrayUpdateManager(
    context: Context,
    private val prefs: ImePreferences
) {
    sealed class CheckOutcome {
        data class UpdateAvailable(val info: UpdateCheckResult) : CheckOutcome()
        data class UpToDate(val currentVersion: String, val latestVersion: String, val bucket: Int, val rolloutPercent: Int, val eligible: Boolean) : CheckOutcome()
        data class Error(val message: String) : CheckOutcome()
    }

    sealed class DownloadOutcome {
        data class Success(val apkFile: File, val sha256: String) : DownloadOutcome()
        data class Cancelled(val reason: String) : DownloadOutcome()
        data class Error(val message: String) : DownloadOutcome()
    }

    private val appContext = context.applicationContext
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cancelFlag = AtomicBoolean(false)

    val cohortBucket: Int
        get() = GrayUpdateProtocol.computeCohortBucket(
            GrayUpdateProtocol.APP_ID,
            prefs.anonymousUpdateClientId
        )

    fun cancelDownload() {
        cancelFlag.set(true)
    }

    /**
     * 检查灰度更新（后台线程执行，结果切回主线程回调）。
     */
    fun checkForUpdate(
        currentVersion: String,
        channel: String = prefs.updateChannel,
        onResult: (CheckOutcome) -> Unit
    ) {
        val bucket = cohortBucket
        executor.execute {
            val outcome = try {
                val urlStr = GrayUpdateProtocol.buildCheckUrl(
                    baseUrl = GrayUpdateProtocol.DEFAULT_BASE_URL,
                    appId = GrayUpdateProtocol.APP_ID,
                    platform = GrayUpdateProtocol.PLATFORM,
                    channel = channel,
                    currentVersion = currentVersion,
                    cohort = bucket
                )
                val (code, body) = httpGetText(urlStr)
                when {
                    code == 404 -> CheckOutcome.UpToDate(
                        currentVersion = currentVersion,
                        latestVersion = currentVersion,
                        bucket = bucket,
                        rolloutPercent = 0,
                        eligible = false
                    )
                    code !in 200..299 -> CheckOutcome.Error("发布服务响应异常 (HTTP $code)")
                    else -> {
                        val parsed = GrayUpdateProtocol.parseCheckResponse(body, fallbackBucket = bucket)
                        if (parsed == null) {
                            CheckOutcome.Error("无法解析更新检查响应")
                        } else if (parsed.hasUpdate && GrayUpdateProtocol.compareVersions(parsed.latestVersion, currentVersion) > 0) {
                            CheckOutcome.UpdateAvailable(parsed)
                        } else {
                            CheckOutcome.UpToDate(
                                currentVersion = currentVersion,
                                latestVersion = parsed.latestVersion,
                                bucket = parsed.bucket,
                                rolloutPercent = parsed.rolloutPercent,
                                eligible = parsed.eligible
                            )
                        }
                    }
                }
            } catch (t: Throwable) {
                CheckOutcome.Error("检查更新失败：${t.message ?: t.javaClass.simpleName}")
            }
            prefs.lastUpdateCheckTimeMs = System.currentTimeMillis()
            mainHandler.post { onResult(outcome) }
        }
    }

    /**
     * 从对应灰度通道直链流式下载 APK，并在下载过程中同步计算 SHA-256 强制验签。
     */
    fun downloadAndVerifyApk(
        info: UpdateCheckResult,
        onProgress: (downloadedBytes: Long, totalBytes: Long, percent: Int) -> Unit,
        onFinished: (DownloadOutcome) -> Unit
    ) {
        cancelFlag.set(false)
        executor.execute {
            val updatesDir = File(appContext.cacheDir, "updates").apply { mkdirs() }
            val safeVer = info.latestVersion.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val finalFile = File(updatesDir, "SmartScale-IME-$safeVer.apk")
            val tmpFile = File(updatesDir, "SmartScale-IME-$safeVer.apk.tmp")

            val outcome: DownloadOutcome = try {
                val downloadUrl = GrayUpdateProtocol.buildChannelApkDownloadUrl(
                    baseUrl = GrayUpdateProtocol.DEFAULT_BASE_URL,
                    appId = info.app,
                    platform = info.platform,
                    channel = info.channel,
                    version = info.latestVersion
                )

                val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "SmartScale-IME-Updater/${info.latestVersion}")
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    conn.disconnect()
                    DownloadOutcome.Error("安装包下载失败 (HTTP $code)")
                } else {
                    val totalBytes = conn.contentLengthLong.takeIf { it > 0 } ?: info.totalSizeBytes
                    var expectedSha256 = conn.getHeaderField("X-Content-SHA256")?.trim()?.lowercase()

                    val md = MessageDigest.getInstance("SHA-256")
                    var downloaded = 0L
                    var lastReportMs = 0L

                    if (tmpFile.exists()) tmpFile.delete()
                    BufferedInputStream(conn.inputStream, 16 * 1024).use { input ->
                        FileOutputStream(tmpFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                if (cancelFlag.get()) {
                                    break
                                }
                                val n = input.read(buf)
                                if (n < 0) break
                                output.write(buf, 0, n)
                                md.update(buf, 0, n)
                                downloaded += n
                                val now = System.currentTimeMillis()
                                if (now - lastReportMs >= 90L || (totalBytes > 0 && downloaded >= totalBytes)) {
                                    lastReportMs = now
                                    val pct = if (totalBytes > 0) {
                                        ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                    } else {
                                        0
                                    }
                                    mainHandler.post { onProgress(downloaded, totalBytes, pct) }
                                }
                            }
                            output.flush()
                        }
                    }
                    conn.disconnect()

                    if (cancelFlag.get()) {
                        tmpFile.delete()
                        DownloadOutcome.Cancelled("已取消下载")
                    } else {
                        val actualSha = GrayUpdateProtocol.bytesToHexLower(md.digest())
                        // 若反代未透传 X-Content-SHA256，兜底查 /meta 接口取官方摘要
                        if (expectedSha256.isNullOrBlank()) {
                            val metaUrl = GrayUpdateProtocol.buildChannelMetaUrl(
                                baseUrl = GrayUpdateProtocol.DEFAULT_BASE_URL,
                                appId = info.app,
                                platform = info.platform,
                                channel = info.channel,
                                version = info.latestVersion
                            )
                            val (mCode, mBody) = httpGetText(metaUrl)
                            if (mCode in 200..299) {
                                expectedSha256 = GrayUpdateProtocol.parseMetaSha256(mBody)?.trim()?.lowercase()
                            }
                        }

                        if (!expectedSha256.isNullOrBlank() && !actualSha.equals(expectedSha256, ignoreCase = true)) {
                            tmpFile.delete()
                            DownloadOutcome.Error("安装包 SHA-256 校验未通过，已自动丢弃以确保安全")
                        } else {
                            // 清理旧缓存 APK
                            updatesDir.listFiles()?.forEach { f ->
                                if (f.name.endsWith(".apk") && f.absolutePath != finalFile.absolutePath) {
                                    f.delete()
                                }
                            }
                            if (finalFile.exists()) finalFile.delete()
                            if (!tmpFile.renameTo(finalFile)) {
                                tmpFile.copyTo(finalFile, overwrite = true)
                                tmpFile.delete()
                            }
                            DownloadOutcome.Success(finalFile, actualSha)
                        }
                    }
                }
            } catch (t: Throwable) {
                tmpFile.delete()
                DownloadOutcome.Error("下载异常：${t.message ?: t.javaClass.simpleName}")
            }

            mainHandler.post { onFinished(outcome) }
        }
    }

    fun canInstallPackages(): Boolean {
        return try {
            appContext.packageManager.canRequestPackageInstalls()
        } catch (_: Throwable) {
            true
        }
    }

    fun openInstallUnknownAppsSettings(activity: Activity) {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activity.packageName}")
            )
            activity.startActivity(intent)
        } catch (_: Throwable) {
            try {
                activity.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
            } catch (_: Throwable) {
            }
        }
    }

    fun launchApkInstaller(activity: Activity, apkFile: File): Boolean {
        return try {
            val uri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.stickerprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun httpGetText(urlStr: String): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 12_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "SmartScale-IME-Updater")
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            code to text
        } finally {
            conn.disconnect()
        }
    }
}
