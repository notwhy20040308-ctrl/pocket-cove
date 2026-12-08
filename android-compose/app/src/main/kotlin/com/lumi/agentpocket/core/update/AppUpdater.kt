package com.lumi.agentpocket

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * In-app signed APK self-update client aligned with gateway/app-releases.mjs:
 * - Manifest check: GET /api/app/updates/current
 * - Resumable APK download: GET /api/app/updates/:versionCode/apk
 * - Strict packageName, versionCode, downloadPath, SHA-256, and signing certificate verification.
 */
object AppUpdater {
    const val MAINLINE_CHANNEL: String = "stable"
    const val MAINLINE_DISPLAY_LABEL: String = "dev"
    const val UPDATES_CURRENT_PATH: String = "/api/app/updates/current"
    const val CACHE_FILE_PREFIX: String = "agent-pocket-"
    private val HEX_SHA256 = Regex("^[a-f0-9]{64}$")
    private val DOWNLOAD_PATH_RE = Regex("^/api/app/updates/([1-9]\\d{0,9})/apk(\\?channel=dev)?$")
    private const val MAX_APK_BYTES = 200L * 1024 * 1024

    internal fun querySuffix(wireChannel: String): String =
        if (wireChannel.trim().lowercase(Locale.ROOT) == "dev") "?channel=dev" else ""

    data class ReleaseManifest(
        val channel: String,
        val packageName: String,
        val versionName: String,
        val versionCode: Long,
        val bytes: Long,
        val sha256: String,
        val signerSha256: String,
        val publishedAt: String,
        val downloadPath: String,
        val notes: String = ""
    )

    enum class CheckVerdict {
        UPDATE_AVAILABLE,
        UP_TO_DATE,
        INVALID_MANIFEST,
        SIGNER_MISMATCH
    }

    data class UpdateEvaluation(
        val verdict: CheckVerdict,
        val release: ReleaseManifest? = null,
        val message: String = ""
    )

    data class AppUpdateUiState(
        val currentVersionName: String = "",
        val currentVersionCode: Long = 0L,
        val checking: Boolean = false,
        val availableRelease: ReleaseManifest? = null,
        val delta: UpdateDelta.Artifact? = null,
        val dismissedVersionCode: Long = 0L,
        val downloading: Boolean = false,
        val downloadedBytes: Long = 0L,
        val totalBytes: Long = 0L,
        val downloadedApkPath: String = "",
        val needsInstallPermission: Boolean = false,
        val statusMessage: String = "",
        val errorMessage: String = ""
    ) {
        val hasUnreadUpdate: Boolean
            get() = availableRelease != null && availableRelease.versionCode > dismissedVersionCode

        val readyToInstall: Boolean
            get() = availableRelease != null && downloadedApkPath.isNotBlank() && File(downloadedApkPath).isFile
    }

    fun parseManifest(json: JSONObject): ReleaseManifest? {
        val map = LinkedHashMap<String, Any?>()
        val it = json.keys()
        while (it.hasNext()) {
            val k = it.next()
            map[k] = if (json.isNull(k)) null else json.opt(k)
        }
        return parseManifestMap(map)
    }

    fun parseManifestMap(map: Map<String, Any?>): ReleaseManifest? {
        fun str(k: String) = map[k]?.toString()?.trim().orEmpty()
        fun lng(k: String): Long = when (val v = map[k]) {
            is Number -> v.toLong()
            is String -> v.trim().toLongOrNull() ?: 0L
            else -> 0L
        }
        val pkg = str("packageName")
        val vName = str("versionName")
        val vCode = lng("versionCode")
        val bytes = lng("bytes")
        val sha = str("sha256").lowercase(Locale.ROOT)
        val signer = str("signerSha256").lowercase(Locale.ROOT)
        val pubAt = str("publishedAt")
        val dlPath = str("downloadPath")
        val channel = str("channel").ifBlank { "stable" }.lowercase(Locale.ROOT)
        if (channel != "stable" && channel != "dev") return null
        if (pkg.isEmpty() || vName.isEmpty() || vCode <= 0L || bytes !in 1..MAX_APK_BYTES) return null
        if (!HEX_SHA256.matches(sha) || !HEX_SHA256.matches(signer)) return null
        val pathMatch = DOWNLOAD_PATH_RE.matchEntire(dlPath) ?: return null
        if (pathMatch.groupValues[1].toLongOrNull() != vCode) return null
        val expectedQuery = querySuffix(channel)
        if (pathMatch.groupValues[2] != expectedQuery) return null
        val notes = str("notes").ifBlank { str("releaseNotes") }
        return ReleaseManifest(
            channel = channel,
            packageName = pkg,
            versionName = vName,
            versionCode = vCode,
            bytes = bytes,
            sha256 = sha,
            signerSha256 = signer,
            publishedAt = pubAt,
            downloadPath = dlPath,
            notes = notes
        )
    }

    fun evaluateRelease(
        release: ReleaseManifest?,
        currentPackageName: String,
        currentVersionCode: Long,
        installedSignerSha256: String?,
        expectedChannel: String = "stable"
    ): UpdateEvaluation {
        if (release == null) {
            return UpdateEvaluation(CheckVerdict.INVALID_MANIFEST, null, "更新清单格式校验未通过")
        }
        val normalizedExpected = expectedChannel.trim().ifBlank { "stable" }.lowercase(Locale.ROOT)
        if (!release.channel.equals(normalizedExpected, ignoreCase = true)) {
            return UpdateEvaluation(CheckVerdict.INVALID_MANIFEST, null, "更新包频道与当前选择不匹配")
        }
        if (release.packageName != currentPackageName) {
            return UpdateEvaluation(CheckVerdict.INVALID_MANIFEST, null, "更新包应用标识不匹配")
        }
        if (!installedSignerSha256.isNullOrBlank() && !installedSignerSha256.equals(release.signerSha256, ignoreCase = true)) {
            return UpdateEvaluation(CheckVerdict.SIGNER_MISMATCH, null, "更新包签名与当前安装版本不一致，已阻止覆盖升级")
        }
        if (release.versionCode <= currentVersionCode) {
            return UpdateEvaluation(CheckVerdict.UP_TO_DATE, release, "当前已是最新版本")
        }
        return UpdateEvaluation(CheckVerdict.UPDATE_AVAILABLE, release, "发现新版本 v${release.versionName}")
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) String.format(Locale.US, "%.1f MB", mb)
        else String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    }

    // ---- Android Runtime Package & Installer Helpers ----

    fun currentAppInfo(context: Context): Triple<String, Long, String?> {
        val pm = context.packageManager
        val pkgName = context.packageName
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(pkgName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkgName, flags)
        }
        val vName = info.versionName.orEmpty()
        val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        val signerHex = extractSignerSha256(info)
        return Triple(vName, vCode, signerHex)
    }

    fun verifyDownloadedApkArchive(context: Context, apkFile: File, expected: ReleaseManifest, installedSigner: String?): String? {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val archive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
        } ?: return "安装包解析失败，文件可能已损坏"

        if (archive.packageName != context.packageName) {
            return "安装包应用标识与当前 App 不一致"
        }
        val apkVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) archive.longVersionCode else @Suppress("DEPRECATION") archive.versionCode.toLong()
        if (apkVersionCode != expected.versionCode) {
            return "安装包版本号与发布记录不符"
        }
        val apkSigner = extractSignerSha256(archive)
            ?: return "无法读取安装包签名证书"
        if (!apkSigner.equals(expected.signerSha256, ignoreCase = true)) {
            return "安装包签名与发布清单不符，已阻止安装"
        }
        if (!installedSigner.isNullOrBlank() && !apkSigner.equals(installedSigner, ignoreCase = true)) {
            return "安装包签名与当前安装应用不一致，无法直接覆盖升级"
        }
        return null
    }

    private fun extractSignerSha256(info: android.content.pm.PackageInfo): String? {
        val certBytes: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return null
            val sigs = if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners else signingInfo.signingCertificateHistory
            sigs?.firstOrNull()?.toByteArray()
        } else {
            @Suppress("DEPRECATION")
            info.signatures?.firstOrNull()?.toByteArray()
        }
        if (certBytes == null) return null
        val digest = MessageDigest.getInstance("SHA-256").digest(certBytes)
        return digest.joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xff) }
    }

    fun canInstallPackages(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.packageManager.canRequestPackageInstalls() else true

    fun openInstallPermissionSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun launchApkInstall(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.attachments", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
