package com.oms.browser.ota

import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest

enum class OtaSource(val label: String) {
    MAC_LAN("Mac 局域网直连"),
    GITHUB_RELEASE("GitHub Releases")
}

data class OtaReleaseMetadata(
    val versionName: String,
    val versionCode: Long,
    val downloadUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val releaseNotes: String = "",
    val source: OtaSource
) {
    fun validate() {
        require(versionName.isNotBlank() && BrowserOtaPolicy.parseSemVer(versionName) != null) {
            "更新版本号格式无效：$versionName"
        }
        require(BrowserOtaPolicy.SHA256_HEX_REGEX.matches(sha256)) {
            "更新包缺少有效 64 位 SHA-256 校验值，已拒绝下载"
        }
        val uri = URI(downloadUrl)
        require(uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.userInfo == null) {
            "更新包下载地址无效"
        }
        if (source == OtaSource.GITHUB_RELEASE) {
            require(uri.scheme.equals("https", ignoreCase = true) && BrowserOtaPolicy.isTrustedGitHubHost(uri.host)) {
                "GitHub 更新仅允许可信 HTTPS 域名"
            }
        }
        require(sizeBytes in 0L..BrowserOtaPolicy.MAX_APK_BYTES) {
            "更新包体积超过 128 MiB 安全上限"
        }
    }
}

data class GitHubReleaseInspection(
    val metadata: OtaReleaseMetadata?,
    val companionManifestUrl: String?,
    val tagVersionName: String
)

/**
 * Cryptographic & metadata policy for in-app OTA updates:
 * - Parses `ota-manifest.json` (Mac LAN or GitHub Release asset) and GitHub Releases REST API JSON;
 * - Enforces HTTPS redirect safety for GitHub Releases;
 * - Verifies streaming SHA-256 digest, package name, signing certificate equality (`com.oms.browser`),
 *   and anti-downgrade version checks before handing any APK to the system installer.
 */
object BrowserOtaPolicy {
    const val DEFAULT_GITHUB_REPO = "dqrcsc/oms-browser"
    const val MAX_APK_BYTES = 128L * 1024L * 1024L
    const val MAX_REDIRECT_HOPS = 5

    val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private val BODY_SHA256_REGEX = Regex("""(?:sha-?256\s*[:=]\s*|`?)([0-9a-fA-F]{64})(?:`|\b)""", RegexOption.IGNORE_CASE)

    fun isTrustedGitHubHost(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        return h == "github.com" || h == "api.github.com" || h == "githubusercontent.com" || h.endsWith(".githubusercontent.com")
    }

    fun parseSemVer(raw: String?): List<Int>? {
        val clean = raw?.trim()?.removePrefix("v")?.removePrefix("V")?.substringBefore('-')?.substringBefore('+') ?: return null
        if (clean.isEmpty()) return null
        val parts = clean.split('.')
        if (parts.size !in 2..4) return null
        val nums = parts.map { it.toIntOrNull() ?: return null }
        return nums
    }

    fun compareSemVer(a: String?, b: String?): Int? {
        val va = parseSemVer(a) ?: return null
        val vb = parseSemVer(b) ?: return null
        val maxLen = maxOf(va.size, vb.size)
        for (i in 0 until maxLen) {
            val na = va.getOrElse(i) { 0 }
            val nb = vb.getOrElse(i) { 0 }
            if (na != nb) return na.compareTo(nb)
        }
        return 0
    }

    fun isUpdateNewer(
        candidate: OtaReleaseMetadata,
        installedVersionName: String,
        installedVersionCode: Long,
        installedApkSha256: String? = null
    ): Boolean {
        if (candidate.versionCode > 0L && installedVersionCode > 0L) {
            if (candidate.versionCode > installedVersionCode) return true
            if (candidate.versionCode < installedVersionCode) return false
        }
        val semCmp = compareSemVer(candidate.versionName, installedVersionName) ?: 0
        if (semCmp > 0) return true
        if (semCmp < 0) return false

        // For Mac LAN iterative builds at the same versionCode, treat a different APK SHA-256 as hot-updatable
        if (candidate.source == OtaSource.MAC_LAN && !installedApkSha256.isNullOrBlank()) {
            return !candidate.sha256.equals(installedApkSha256, ignoreCase = true)
        }
        return false
    }

    /**
     * Parses `ota-manifest.json` from either Mac LAN server or a GitHub Release asset.
     */
    fun parseManifestJson(
        rawJson: String,
        source: OtaSource,
        manifestRequestUrl: String? = null
    ): OtaReleaseMetadata {
        val obj = JSONObject(rawJson)
        val verName = obj.optString("versionName").trim().removePrefix("v")
        val verCode = obj.optLong("versionCode", 0L)
        val rawDownload = obj.optString("downloadUrl").trim()
        val resolvedDownload = if (rawDownload.startsWith("http://") || rawDownload.startsWith("https://")) {
            rawDownload
        } else {
            check(!manifestRequestUrl.isNullOrBlank() && rawDownload.isNotBlank()) { "manifest 缺少有效 downloadUrl" }
            URI(manifestRequestUrl).resolve(rawDownload).toString()
        }
        val sha256 = obj.optString("sha256").trim().removePrefix("sha256:").lowercase()
        val sizeBytes = obj.optLong("sizeBytes", obj.optLong("size", 0L))
        val notes = obj.optString("releaseNotes", obj.optString("notes", "")).trim()
        return OtaReleaseMetadata(
            versionName = verName,
            versionCode = verCode,
            downloadUrl = resolvedDownload,
            sha256 = sha256,
            sizeBytes = sizeBytes,
            releaseNotes = notes,
            source = source
        ).also { it.validate() }
    }

    /**
     * Inspects GitHub `/repos/<owner>/<repo>/releases/latest` payload:
     * 1. Extracts `.apk` asset + native GitHub `digest` (`"sha256:..."`) or release-body `SHA-256`;
     * 2. Also discovers `ota-manifest.json` asset URL if uploaded alongside the APK.
     */
    fun inspectGitHubLatestReleaseJson(rawReleaseJson: String): GitHubReleaseInspection {
        val root = JSONObject(rawReleaseJson)
        val tagName = root.optString("tag_name").trim().removePrefix("v").removePrefix("V")
        val body = root.optString("body").orEmpty().trim()
        val assets = root.optJSONArray("assets")

        var apkUrl = ""
        var apkSize = 0L
        var apkDigestHex = ""
        var manifestAssetUrl: String? = null

        if (assets != null) {
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                val name = a.optString("name").trim()
                val dl = a.optString("browser_download_url").trim()
                if (name.equals("ota-manifest.json", ignoreCase = true) && dl.isNotBlank()) {
                    manifestAssetUrl = dl
                }
                if (name.endsWith(".apk", ignoreCase = true) && dl.isNotBlank()) {
                    val isPreferred = apkUrl.isEmpty() || name.startsWith("OmsBrowser", ignoreCase = true)
                    if (isPreferred) {
                        apkUrl = dl
                        apkSize = a.optLong("size", 0L)
                        val rawDigest = a.optString("digest").trim().removePrefix("sha256:")
                        if (SHA256_HEX_REGEX.matches(rawDigest)) {
                            apkDigestHex = rawDigest.lowercase()
                        }
                    }
                }
            }
        }

        if (apkDigestHex.isEmpty() && body.isNotEmpty()) {
            val m = BODY_SHA256_REGEX.find(body)
            if (m != null) {
                apkDigestHex = m.groupValues[1].lowercase()
            }
        }

        val directMeta = if (tagName.isNotBlank() && apkUrl.isNotBlank() && SHA256_HEX_REGEX.matches(apkDigestHex)) {
            runCatching {
                OtaReleaseMetadata(
                    versionName = tagName,
                    versionCode = 0L,
                    downloadUrl = apkUrl,
                    sha256 = apkDigestHex,
                    sizeBytes = apkSize,
                    releaseNotes = body.take(400),
                    source = OtaSource.GITHUB_RELEASE
                ).also { it.validate() }
            }.getOrNull()
        } else null

        return GitHubReleaseInspection(
            metadata = directMeta,
            companionManifestUrl = manifestAssetUrl,
            tagVersionName = tagName
        )
    }

    fun validateRedirectTarget(metadata: OtaReleaseMetadata, currentUrl: String, locationHeader: String): String {
        metadata.validate()
        require(locationHeader.isNotBlank()) { "更新下载重定向缺少 Location" }
        val currentUri = URI(currentUrl)
        val targetUri = currentUri.resolve(locationHeader)
        require(targetUri.scheme in setOf("http", "https") && !targetUri.host.isNullOrBlank() && targetUri.userInfo == null) {
            "更新下载重定向地址无效"
        }
        if (currentUri.scheme.equals("https", ignoreCase = true)) {
            require(targetUri.scheme.equals("https", ignoreCase = true)) { "拒绝从 HTTPS 降级至明文 HTTP 下载 APK" }
        }
        if (metadata.source == OtaSource.GITHUB_RELEASE) {
            require(targetUri.scheme.equals("https", ignoreCase = true) && isTrustedGitHubHost(targetUri.host)) {
                "GitHub 更新重定向仅允许可信 GitHub / GitHubUserContent 节点"
            }
        }
        return targetUri.toString()
    }

    fun copyAndVerifySha256(
        input: InputStream,
        output: OutputStream,
        metadata: OtaReleaseMetadata,
        onProgress: ((downloadedBytes: Long, totalBytes: Long) -> Unit)? = null
    ): Long {
        metadata.validate()
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        onProgress?.invoke(0L, metadata.sizeBytes)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            require(total <= MAX_APK_BYTES && (metadata.sizeBytes == 0L || total <= metadata.sizeBytes)) {
                "APK 下载大小超出预期上限"
            }
            digest.update(buffer, 0, n)
            output.write(buffer, 0, n)
            onProgress?.invoke(total, metadata.sizeBytes)
        }
        require(total > 0L && (metadata.sizeBytes == 0L || total == metadata.sizeBytes)) {
            "APK 下载不完整（已收 $total 字节）"
        }
        val actualHex = digest.digest().joinToString("") { "%02x".format(it) }
        require(actualHex.equals(metadata.sha256, ignoreCase = true)) {
            "APK SHA-256 校验不匹配，已拦截安装"
        }
        return total
    }

    fun validateArchiveIdentity(
        metadata: OtaReleaseMetadata,
        archivePackageName: String,
        installedPackageName: String,
        archiveVersionName: String?,
        archiveVersionCode: Long,
        installedVersionName: String?,
        installedVersionCode: Long,
        archiveSignersHex: Set<String>,
        installedSignersHex: Set<String>
    ) {
        metadata.validate()
        require(archivePackageName == installedPackageName) {
            "APK 包名不匹配（预期 $installedPackageName，实际 $archivePackageName）"
        }
        val cleanArchiveVer = archiveVersionName?.removePrefix("v")
        val cleanMetaVer = metadata.versionName.removePrefix("v")
        require(cleanArchiveVer == cleanMetaVer) {
            "APK 内置版本号 ($archiveVersionName) 与发布清单 ($cleanMetaVer) 不一致"
        }
        if (metadata.versionCode > 0L) {
            require(archiveVersionCode == metadata.versionCode) {
                "APK versionCode ($archiveVersionCode) 与发布清单 (${metadata.versionCode}) 不一致"
            }
        }
        require(
            archiveVersionCode >= installedVersionCode &&
                (compareSemVer(archiveVersionName, installedVersionName) ?: -1) >= 0
        ) {
            "拒绝降级安装旧版本 APK"
        }
        require(archiveSignersHex.isNotEmpty() && archiveSignersHex == installedSignersHex) {
            "APK 签名证书与当前已安装青简浏览器不一致，已拦截安装以保护同签名权限"
        }
    }

    fun sha256Hex(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }
}
