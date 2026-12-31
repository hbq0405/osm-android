package com.onestopmedia.osm.android.update

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.onestopmedia.osm.core.model.AppUpdateRelease
import com.onestopmedia.osm.core.update.AppUpdateException
import com.onestopmedia.osm.core.update.AppUpdateUrlPolicy
import com.onestopmedia.osm.core.update.OsmAppUpdater
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * Android package signature validation, unknown-sources permission check, and FileProvider APK installation
 * aligned with `OSM-TV`'s `Updater.validatePackage` and `SettingsActivity.install`.
 */
object OsmUpdateInstaller {

    fun canRequestPackageInstalls(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }

    fun openUnknownSourcesSettings(context: Context): Result<Unit> = runCatching {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            "package:${context.packageName}".toUri(),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun launchApkInstaller(context: Context, apkFile: File): Result<Unit> = runCatching {
        if (!apkFile.isFile) {
            throw AppUpdateException("安装包文件不存在，请重新下载")
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun openReleaseUrlInBrowser(context: Context, url: String): Result<Unit> = runCatching {
        if (!AppUpdateUrlPolicy.Production.isAllowedReleaseDownloadUrl(url)) {
            throw AppUpdateException("更新下载链接不受信任")
        }
        val intent = Intent(Intent.ACTION_VIEW, url.toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    @Suppress("DEPRECATION")
    fun validateApkPackage(context: Context, apkFile: File, release: AppUpdateRelease) {
        validateApkPackage(
            packageManager = context.packageManager,
            packageName = context.packageName,
            apkFile = apkFile,
            release = release,
            sdkInt = Build.VERSION.SDK_INT,
        )
    }

    @SuppressLint("InlinedApi")
    @Suppress("DEPRECATION")
    internal fun validateApkPackage(
        packageManager: PackageManager,
        packageName: String,
        apkFile: File,
        release: AppUpdateRelease,
        sdkInt: Int,
    ) {
        val flags = PackageManager.GET_SIGNATURES or
            if (sdkInt >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else 0

        val installed = runCatching {
            packageManager.getPackageInfo(packageName, flags)
        }.getOrElse {
            throw AppUpdateException("无法读取当前应用签名信息", it)
        }

        val candidate = packageManager.getPackageArchiveInfo(apkFile.absolutePath, flags)
            ?: throw AppUpdateException("更新包解析失败，请重新下载")

        val installedVersion = versionCodeOf(installed, sdkInt)
        val candidateVersion = versionCodeOf(candidate, sdkInt)
        if (
            candidate.packageName != packageName ||
            candidateVersion != release.versionCode.toLong() ||
            candidateVersion <= installedVersion
        ) {
            throw AppUpdateException("更新包版本或应用标识不符，已阻止安装")
        }

        val currentSigners = extractSigners(installed, sdkInt)
        val candidateSigners = extractSigners(candidate, sdkInt)
        if (currentSigners.isEmpty() || candidateSigners.isEmpty()) {
            throw AppUpdateException("无法读取更新包签名，请重新下载或通过浏览器手动安装")
        }

        val currentDigests = signerSha256Set(currentSigners)
        val candidateDigests = signerSha256Set(candidateSigners)
        if (currentDigests != candidateDigests) {
            throw AppUpdateException("更新包签名与当前应用不一致，已阻止安装")
        }
    }

    @SuppressLint("NewApi")
    @Suppress("DEPRECATION")
    private fun versionCodeOf(info: PackageInfo, sdkInt: Int): Long =
        if (sdkInt >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()

    @SuppressLint("NewApi")
    @Suppress("DEPRECATION")
    private fun extractSigners(info: PackageInfo, sdkInt: Int): Array<Signature> {
        if (sdkInt >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo
            if (signingInfo != null) {
                val signers = if (signingInfo.hasMultipleSigners()) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo.signingCertificateHistory ?: signingInfo.apkContentsSigners
                }
                if (!signers.isNullOrEmpty()) return signers
            }
        }
        return info.signatures ?: emptyArray()
    }

    private fun signerSha256Set(signers: Array<Signature>): Set<String> {
        val digest = MessageDigest.getInstance("SHA-256")
        return signers.map { sig ->
            digest.reset()
            OsmAppUpdater.toLowerHex(digest.digest(sig.toByteArray()))
        }.toSet()
    }

    fun formatBytesMb(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        val mb = safe / (1024.0 * 1024.0)
        return String.format(Locale.ROOT, "%.1f MB", mb)
    }
}
