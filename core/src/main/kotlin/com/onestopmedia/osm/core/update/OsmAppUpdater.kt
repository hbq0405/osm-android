package com.onestopmedia.osm.core.update

import com.onestopmedia.osm.core.model.AppUpdateRelease
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

class AppUpdateException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

data class AppUpdateProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
) {
    val progressFraction: Float
        get() = if (totalBytes > 0L) {
            (downloadedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }

    val percent: Int
        get() = if (totalBytes > 0L) {
            ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
        } else {
            0
        }
}

interface AppUpdateUrlPolicy {
    fun isAllowedReleaseDownloadUrl(rawUrl: String): Boolean
    fun isAllowedManifestOrRedirectUrl(rawUrl: String): Boolean

    object Production : AppUpdateUrlPolicy {
        private const val ALLOWED_DOWNLOAD_PREFIX = "/hbq0405/osm-android/releases/download/"

        override fun isAllowedReleaseDownloadUrl(rawUrl: String): Boolean {
            val uri = parseStrictUri(rawUrl) ?: return false
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            if (!uri.host.equals("github.com", ignoreCase = true)) return false
            if (uri.rawUserInfo != null) return false
            if (uri.port != -1) return false
            if (uri.rawQuery != null || uri.rawFragment != null) return false

            val path = uri.rawPath ?: return false
            if (!path.startsWith(ALLOWED_DOWNLOAD_PREFIX)) return false
            if (!path.endsWith(".apk")) return false
            if (path.contains("..") || path.contains("\\") || path.contains("//")) return false

            val tail = path.removePrefix(ALLOWED_DOWNLOAD_PREFIX)
            val slash = tail.indexOf('/')
            // Require at least "<tag>/<file>.apk"
            return slash in 1 until (tail.length - ".apk".length)
        }

        override fun isAllowedManifestOrRedirectUrl(rawUrl: String): Boolean {
            val uri = parseStrictUri(rawUrl) ?: return false
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            if (uri.rawUserInfo != null) return false
            if (uri.port != -1 && uri.port != 443) return false

            val host = uri.host?.lowercase(Locale.ROOT) ?: return false
            if (host == "github.com") return true
            if (host.endsWith(".githubusercontent.com") && host.length > ".githubusercontent.com".length) {
                val prefix = host.removeSuffix(".githubusercontent.com")
                if (prefix.isNotEmpty() && !prefix.startsWith(".") && !prefix.endsWith(".")) {
                    return true
                }
            }
            return false
        }

        private fun parseStrictUri(rawUrl: String): URI? {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return null
            return runCatching { URI(trimmed) }.getOrNull()
        }
    }
}

/**
 * Secure in-app OTA updater aligned with `OSM-TV`'s `Updater.java`:
 * - Strict manifest & release URL validation (`https://github.com/hbq0405/osm-android/releases/download/...`)
 * - Manual redirect chain restricted to HTTPS on `github.com` / `*.githubusercontent.com` with zero auth/cookie headers
 * - Streaming APK download with real-time progress and on-the-fly SHA-256 verification
 * - Atomic rename to `cacheDir/updates/osm-android-<version>.apk` and automatic cleanup of old/corrupt files
 */
class OsmAppUpdater(
    private val userAgent: String,
    private val client: OkHttpClient = defaultHttpClient(),
    private val urlPolicy: AppUpdateUrlPolicy = AppUpdateUrlPolicy.Production,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
) {
    suspend fun checkForUpdate(manifestUrl: String): AppUpdateRelease = withContext(Dispatchers.IO) {
        if (!urlPolicy.isAllowedManifestOrRedirectUrl(manifestUrl)) {
            throw AppUpdateException("更新清单地址不受信任")
        }
        val (activeCall, response) = openFollowingTrustedRedirects(
            initialUrl = manifestUrl,
            acceptHeader = "application/json",
            isInitialReleaseUrl = false,
        )
        val bodyCancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause is CancellationException) activeCall.cancel()
        }
        try {
            response.use { resp ->
                val body = resp.body ?: throw AppUpdateException("更新清单内容为空")
                val contentLength = body.contentLength()
                if (contentLength > MAX_MANIFEST_BYTES) {
                    throw AppUpdateException("更新清单体积异常")
                }
                val bytes = body.source().use { source ->
                    val raw = source.readByteArray()
                    if (raw.size > MAX_MANIFEST_BYTES) {
                        throw AppUpdateException("更新清单体积异常")
                    }
                    raw
                }
                val release = runCatching {
                    json.decodeFromString<AppUpdateRelease>(bytes.decodeToString())
                }.getOrElse {
                    throw AppUpdateException("更新清单解析失败", it)
                }
                validateRelease(release, urlPolicy)
                release
            }
        } finally {
            bodyCancelHandle.dispose()
        }
    }

    suspend fun downloadApk(
        release: AppUpdateRelease,
        cacheDir: File,
        onProgress: (AppUpdateProgress) -> Unit = {},
        verifyPackage: ((File, AppUpdateRelease) -> Unit)? = null,
    ): File = withContext(Dispatchers.IO) {
        validateRelease(release, urlPolicy)

        val updatesDir = File(cacheDir, UPDATES_DIR_NAME)
        if (!updatesDir.exists() && !updatesDir.mkdirs()) {
            throw AppUpdateException("无法创建更新缓存目录")
        }

        val safeVersion = sanitizeVersionForFilename(release.version, release.versionCode)
        val finalFile = File(updatesDir, "osm-android-$safeVersion.apk")
        val tempFile = File(updatesDir, "osm-android-$safeVersion.apk.tmp")

        // Reuse already downloaded & fully verified APK if intact
        if (finalFile.isFile && finalFile.length() == release.size) {
            val cachedOk = runCatching {
                val cachedHash = sha256OfFile(finalFile)
                if (cachedHash != release.sha256) {
                    false
                } else {
                    verifyPackage?.invoke(finalFile, release)
                    true
                }
            }.getOrDefault(false)
            if (cachedOk) {
                cleanupOtherFiles(updatesDir, keepFile = finalFile)
                onProgress(AppUpdateProgress(release.size, release.size))
                return@withContext finalFile
            } else {
                finalFile.delete()
            }
        }

        if (tempFile.exists()) {
            tempFile.delete()
        }

        val (activeCall, response) = openFollowingTrustedRedirects(
            initialUrl = release.url,
            acceptHeader = "application/vnd.android.package-archive, application/octet-stream, */*",
            isInitialReleaseUrl = true,
        )
        val bodyCancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause is CancellationException) activeCall.cancel()
        }

        var renamed = false
        try {
            response.use { resp ->
                val body = resp.body ?: throw AppUpdateException("更新包响应内容为空")
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(STREAM_BUFFER_BYTES)
                var downloaded = 0L
                var lastReportedBytes = -1L
                var lastReportedPercent = -1

                onProgress(AppUpdateProgress(0L, release.size))

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            downloaded += read
                            if (downloaded > release.size) {
                                throw AppUpdateException("更新包大小不符，请重新下载")
                            }
                            digest.update(buffer, 0, read)
                            output.write(buffer, 0, read)

                            val pct = ((downloaded * 100L) / release.size).toInt().coerceIn(0, 100)
                            if (
                                pct != lastReportedPercent ||
                                downloaded - lastReportedBytes >= PROGRESS_BYTE_STEP ||
                                downloaded == release.size
                            ) {
                                lastReportedPercent = pct
                                lastReportedBytes = downloaded
                                onProgress(AppUpdateProgress(downloaded, release.size))
                            }
                        }
                        output.flush()
                    }
                }

                currentCoroutineContext().ensureActive()

                if (downloaded != release.size) {
                    throw AppUpdateException("更新包大小不符，请重新下载")
                }
                val actualSha256 = toLowerHex(digest.digest())
                if (actualSha256 != release.sha256) {
                    throw AppUpdateException("更新包校验失败，请重新下载")
                }
            }

            currentCoroutineContext().ensureActive()
            verifyPackage?.invoke(tempFile, release)
            currentCoroutineContext().ensureActive()

            moveAtomically(tempFile, finalFile)
            renamed = true
            cleanupOtherFiles(updatesDir, keepFile = finalFile)
            finalFile
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: AppUpdateException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw AppUpdateException(e.message ?: "下载更新失败，请重试", e)
        } finally {
            bodyCancelHandle.dispose()
            if (!renamed && tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    private suspend fun openFollowingTrustedRedirects(
        initialUrl: String,
        acceptHeader: String,
        isInitialReleaseUrl: Boolean,
    ): Pair<okhttp3.Call, okhttp3.Response> {
        var currentUrl = initialUrl
        for (hop in 0 until MAX_REDIRECT_HOPS) {
            currentCoroutineContext().ensureActive()
            val allowed = if (hop == 0 && isInitialReleaseUrl) {
                urlPolicy.isAllowedReleaseDownloadUrl(currentUrl)
            } else {
                urlPolicy.isAllowedManifestOrRedirectUrl(currentUrl)
            }
            if (!allowed) {
                throw AppUpdateException("更新下载地址不受信任")
            }

            val req = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", userAgent)
                .header("Accept", acceptHeader)
                .build()

            val call = client.newCall(req)
            val completionHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
                if (cause is CancellationException) {
                    call.cancel()
                }
            }

            val resp = try {
                call.execute()
            } catch (e: Exception) {
                completionHandle.dispose()
                currentCoroutineContext().ensureActive()
                throw AppUpdateException("网络连接失败，请稍后重试", e)
            }
            completionHandle.dispose()

            when (resp.code) {
                in 300..399 -> {
                    val location = resp.header("Location")
                    val resolved = location?.let { resp.request.url.resolve(it)?.toString() }
                    resp.close()
                    if (resolved.isNullOrBlank()) {
                        throw AppUpdateException("更新跳转地址无效")
                    }
                    if (!urlPolicy.isAllowedManifestOrRedirectUrl(resolved)) {
                        throw AppUpdateException("更新跳转目标不受信任")
                    }
                    currentUrl = resolved
                }
                404 -> {
                    resp.close()
                    throw AppUpdateException("发行仓库尚未提供正式版本")
                }
                in 200..299 -> return call to resp
                else -> {
                    val code = resp.code
                    resp.close()
                    throw AppUpdateException("更新服务暂不可用（HTTP $code）")
                }
            }
        }
        throw AppUpdateException("更新服务跳转过多")
    }

    private fun moveAtomically(source: File, target: File) {
        val moved = runCatching {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            true
        }.getOrElse {
            runCatching {
                Files.move(
                    source.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
                true
            }.getOrDefault(false)
        }
        if (moved) return

        if (target.exists() && !target.delete()) {
            throw AppUpdateException("无法替换旧更新包")
        }
        if (!source.renameTo(target)) {
            throw AppUpdateException("无法保存更新包")
        }
    }

    private fun cleanupOtherFiles(updatesDir: File, keepFile: File) {
        updatesDir.listFiles()?.forEach { child ->
            if (child.name != keepFile.name) {
                child.delete()
            }
        }
    }

    companion object {
        const val UPDATES_DIR_NAME = "updates"
        const val MIN_APK_BYTES = 100L * 1024L
        const val MAX_APK_BYTES = 300L * 1024L * 1024L
        private const val MAX_MANIFEST_BYTES = 1024 * 1024
        private const val MAX_REDIRECT_HOPS = 6
        private const val STREAM_BUFFER_BYTES = 32 * 1024
        private const val PROGRESS_BYTE_STEP = 64L * 1024L
        private val SHA256_LOWERCASE_HEX_REGEX = Regex("^[0-9a-f]{64}$")
        private val SAFE_FILENAME_CHARS = Regex("[^A-Za-z0-9._-]")

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        fun validateRelease(
            release: AppUpdateRelease,
            urlPolicy: AppUpdateUrlPolicy = AppUpdateUrlPolicy.Production,
        ) {
            if (release.version.isBlank()) {
                throw AppUpdateException("更新版本号无效")
            }
            if (release.versionCode <= 0) {
                throw AppUpdateException("更新版本序号无效")
            }
            if (release.size !in MIN_APK_BYTES..MAX_APK_BYTES) {
                throw AppUpdateException("更新包大小超出允许范围")
            }
            if (!SHA256_LOWERCASE_HEX_REGEX.matches(release.sha256)) {
                throw AppUpdateException("更新包 SHA-256 校验值格式无效")
            }
            if (!urlPolicy.isAllowedReleaseDownloadUrl(release.url)) {
                throw AppUpdateException("更新包下载地址不受信任")
            }
        }

        fun isUpdateAvailable(release: AppUpdateRelease, currentVersionCode: Int): Boolean =
            release.versionCode > currentVersionCode

        fun shouldPromptOnStartup(
            release: AppUpdateRelease,
            currentVersionCode: Int,
            ignoredVersionCode: Int?,
        ): Boolean {
            if (!isUpdateAvailable(release, currentVersionCode)) return false
            if (ignoredVersionCode != null && release.versionCode <= ignoredVersionCode) return false
            return true
        }

        fun sanitizeVersionForFilename(version: String, versionCode: Int): String {
            val cleaned = version.trim().removePrefix("v").replace(SAFE_FILENAME_CHARS, "_").trim('_', '.')
            return cleaned.ifEmpty { "code-$versionCode" }
        }

        fun sha256OfFile(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    digest.update(buffer, 0, read)
                }
            }
            return toLowerHex(digest.digest())
        }

        fun toLowerHex(bytes: ByteArray): String {
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                sb.append(String.format(Locale.ROOT, "%02x", b.toInt() and 0xFF))
            }
            return sb.toString()
        }
    }
}
