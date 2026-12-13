package com.oms.browser.ota

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import com.oms.browser.proxy.BrowserStrictProxyGateway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.Proxy
import java.util.UUID
import java.util.concurrent.TimeUnit

sealed class BrowserOtaUiState {
    data object Idle : BrowserOtaUiState()
    data class Checking(val manual: Boolean) : BrowserOtaUiState()
    data class UpToDate(val currentVersion: String) : BrowserOtaUiState()
    data class UpdateAvailable(val meta: OtaReleaseMetadata) : BrowserOtaUiState()
    data class Downloading(
        val meta: OtaReleaseMetadata,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val percent: Int
    ) : BrowserOtaUiState()
    data class ReadyToInstall(val meta: OtaReleaseMetadata, val apkFile: File) : BrowserOtaUiState()
    data class NeedsInstallPermission(val meta: OtaReleaseMetadata, val apkFile: File) : BrowserOtaUiState()
    data class InstallerLaunched(val meta: OtaReleaseMetadata, val apkFile: File) : BrowserOtaUiState()
    data class Error(val message: String, val meta: OtaReleaseMetadata? = null) : BrowserOtaUiState()
}

/**
 * Coordinates dual-source OTA update checks (`Mac LAN` fast dev server + `GitHub Releases` via
 * built-in `BrowserStrictProxyGateway`), background verified pre-download on Wi-Fi, and one-tap
 * system PackageInstaller handoff with automatic resume after granting unknown-sources permission.
 */
class BrowserOtaManager(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val proxyGateway: BrowserStrictProxyGateway
) {
    private val prefs = appContext.getSharedPreferences("oms_browser_ota_cfg", Context.MODE_PRIVATE)
    private val downloadMutex = Mutex()

    var uiState by mutableStateOf<BrowserOtaUiState>(BrowserOtaUiState.Idle)
        private set

    private val pendingInstall = PendingOtaInstall(prefs)
    private var resumed = false
    private var handlingPermission = false

    private val directClient by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    private val fastLanProbeClient by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(900, TimeUnit.MILLISECONDS)
            .readTimeout(2500, TimeUnit.MILLISECONDS)
            .build()
    }

    var githubRepo: String
        get() = prefs.getString("github_repo", BrowserOtaPolicy.DEFAULT_GITHUB_REPO)
            ?.trim()?.ifBlank { BrowserOtaPolicy.DEFAULT_GITHUB_REPO }
            ?: BrowserOtaPolicy.DEFAULT_GITHUB_REPO
        set(value) {
            val clean = value.trim()
                .removePrefix("https://github.com/")
                .trim('/')
                .ifBlank { BrowserOtaPolicy.DEFAULT_GITHUB_REPO }
            prefs.edit().putString("github_repo", clean).apply()
        }

    var macLanManifestUrl: String
        get() = prefs.getString("mac_lan_manifest_url", "").orEmpty().trim()
        set(value) {
            val normalized = normalizeLanUrl(value)
            prefs.edit().putString("mac_lan_manifest_url", normalized).apply()
        }

    val installedVersionSummary: String
        get() {
            val pkg = runCatching { appContext.packageManager.getPackageInfo(appContext.packageName, 0) }.getOrNull()
            return "v${pkg?.versionName ?: "0.4.0"} (${pkg?.longVersionCode ?: 4L})"
        }

    fun canRequestPackageInstalls(): Boolean = appContext.packageManager.canRequestPackageInstalls()

    fun onActivityPaused() {
        resumed = false
    }

    fun onActivityResumed() {
        resumed = true
        if (handlingPermission || !pendingInstall.exists()) return
        handlingPermission = true
        scope.launch {
            try {
                val meta = withContext(Dispatchers.IO) { pendingInstall.take() }
                if (meta == null || !canRequestPackageInstalls()) {
                    if (uiState is BrowserOtaUiState.NeedsInstallPermission) uiState = BrowserOtaUiState.Idle
                    return@launch
                }
                // The cache may have been evicted or replaced while the app was dead.
                val file = downloadMutex.withLock { getValidCachedApkOrNull(meta) }
                if (file == null) {
                    uiState = BrowserOtaUiState.Error("安装包已失效，请重新检查更新")
                    return@launch
                }
                if (resumed && canRequestPackageInstalls()) {
                    openInstaller(meta, file)
                } else {
                    uiState = BrowserOtaUiState.ReadyToInstall(meta, file)
                }
            } catch (e: Exception) {
                uiState = BrowserOtaUiState.Error(e.message ?: "无法继续安装，请重新检查更新")
            } finally {
                handlingPermission = false
            }
        }
    }

    /**
     * Checks Mac LAN first (if configured), then GitHub Releases (`dqrcsc/oms-browser` by default).
     */
    fun checkForUpdates(manual: Boolean = false) {
        if (handlingPermission || pendingInstall.exists()) return
        if (!manual) {
            val lastCheck = prefs.getLong("last_auto_check_ms", 0L)
            val now = System.currentTimeMillis()
            // Throttle silent background checks to every 2 hours unless Mac LAN dev URL is configured
            if (macLanManifestUrl.isBlank() && now - lastCheck < 2L * 3600_000L) {
                return
            }
            prefs.edit().putLong("last_auto_check_ms", now).apply()
        }

        scope.launch {
            if (uiState is BrowserOtaUiState.Downloading) return@launch
            uiState = BrowserOtaUiState.Checking(manual)

            val (installedVerName, installedVerCode, installedApkHash) = readInstalledIdentity()

            // 1. Fast probe Mac LAN manifest if configured
            val lanCandidate = macLanManifestUrl.takeIf { it.isNotBlank() }?.let { lanUrl ->
                withContext(Dispatchers.IO) {
                    runCatching {
                        val req = Request.Builder().url(lanUrl).header("Cache-Control", "no-cache").build()
                        fastLanProbeClient.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) error("LAN HTTP ${resp.code}")
                            val body = resp.body?.string().orEmpty()
                            BrowserOtaPolicy.parseManifestJson(body, OtaSource.MAC_LAN, lanUrl)
                        }
                    }.getOrNull()
                }
            }

            if (lanCandidate != null && BrowserOtaPolicy.isUpdateNewer(lanCandidate, installedVerName, installedVerCode, installedApkHash)) {
                handleDiscoveredUpdate(lanCandidate, autoPreDownload = true)
                return@launch
            }

            // 2. Check GitHub Releases via built-in strict proxy gateway (with direct HTTPS fallback)
            val ghResult = withContext(Dispatchers.IO) {
                runCatching { fetchGitHubLatestMetadata(githubRepo) }
            }

            val ghCandidate = ghResult.getOrNull()
            if (ghCandidate != null) {
                if (BrowserOtaPolicy.isUpdateNewer(ghCandidate, installedVerName, installedVerCode, null)) {
                    handleDiscoveredUpdate(ghCandidate, autoPreDownload = isUnmeteredWifiConnected() || manual)
                } else {
                    uiState = if (manual) BrowserOtaUiState.UpToDate(installedVerName) else BrowserOtaUiState.Idle
                }
            } else {
                val err = ghResult.exceptionOrNull()
                uiState = if (manual) {
                    val msg = err?.message ?: "暂未发现可用的远端发布版本"
                    if (msg.contains("404")) {
                        BrowserOtaUiState.UpToDate("$installedVerName (远端仓库暂未创建 Release)")
                    } else {
                        BrowserOtaUiState.Error(msg)
                    }
                } else {
                    BrowserOtaUiState.Idle
                }
            }
        }
    }

    /**
     * Primary user action when tapping the OTA card/button:
     * - If `UpdateAvailable` or `Error(meta != null)` -> downloads, verifies, and launches installer;
     * - If `ReadyToInstall` / `NeedsInstallPermission` / `InstallerLaunched` -> launches installer or permission screen.
     */
    fun triggerDownloadOrInstall() {
        if (handlingPermission || pendingInstall.exists()) return
        val snapshot = uiState
        scope.launch {
            when (snapshot) {
                is BrowserOtaUiState.UpdateAvailable -> downloadVerifyAndInstall(snapshot.meta, autoLaunchInstaller = true)
                is BrowserOtaUiState.Error -> {
                    if (snapshot.meta != null) {
                        downloadVerifyAndInstall(snapshot.meta, autoLaunchInstaller = true)
                    } else {
                        checkForUpdates(manual = true)
                    }
                }
                is BrowserOtaUiState.ReadyToInstall -> launchSystemInstaller(snapshot.meta, snapshot.apkFile)
                is BrowserOtaUiState.NeedsInstallPermission -> launchSystemInstaller(snapshot.meta, snapshot.apkFile)
                is BrowserOtaUiState.InstallerLaunched -> launchSystemInstaller(snapshot.meta, snapshot.apkFile)
                else -> checkForUpdates(manual = true)
            }
        }
    }

    private suspend fun handleDiscoveredUpdate(meta: OtaReleaseMetadata, autoPreDownload: Boolean) {
        val cached = getValidCachedApkOrNull(meta)
        if (cached != null) {
            uiState = BrowserOtaUiState.ReadyToInstall(meta, cached)
            return
        }
        if (autoPreDownload) {
            downloadVerifyAndInstall(meta, autoLaunchInstaller = false)
        } else {
            uiState = BrowserOtaUiState.UpdateAvailable(meta)
        }
    }

    private suspend fun downloadVerifyAndInstall(meta: OtaReleaseMetadata, autoLaunchInstaller: Boolean) {
        runCatching {
            val verifiedFile = prepareVerifiedApk(meta)
            if (autoLaunchInstaller) {
                launchSystemInstaller(meta, verifiedFile)
            } else {
                uiState = BrowserOtaUiState.ReadyToInstall(meta, verifiedFile)
            }
        }.onFailure { err ->
            uiState = BrowserOtaUiState.Error(err.message ?: "下载或验签失败", meta = meta)
        }
    }

    private suspend fun prepareVerifiedApk(meta: OtaReleaseMetadata): File = downloadMutex.withLock {
        meta.validate()
        withContext(Dispatchers.IO) {
            val otaDir = File(appContext.cacheDir, "verified_ota").apply { mkdirs() }
            val safeKey = meta.sha256.lowercase().take(16)
            val target = File(otaDir, "OmsBrowser_${safeKey}.apk")

            getValidCachedApkOrNull(meta)?.let { valid ->
                pruneOtherApks(otaDir, keepName = valid.name)
                return@withContext valid
            }

            withContext(Dispatchers.Main) {
                uiState = BrowserOtaUiState.Downloading(meta, 0L, meta.sizeBytes, 0)
            }

            val proxyClient = proxyGateway.createAuthenticatedGatewayClient(connectTimeoutSec = 15, readTimeoutSec = 45)
            val primaryClient = if (meta.source == OtaSource.MAC_LAN) directClient else proxyClient

            fun executeAttempt(client: OkHttpClient): File {
                val part = File(otaDir, "${UUID.randomUUID()}.part.apk")
                var committed = false
                try {
                    openValidatedStream(meta, client).use { resp ->
                        check(resp.isSuccessful) { "APK 下载失败 (HTTP ${resp.code})" }
                        val body = checkNotNull(resp.body) { "APK 响应体为空" }
                        val contentLen = body.contentLength()
                        val effectiveTotal = if (meta.sizeBytes > 0L) meta.sizeBytes else contentLen.coerceAtLeast(0L)
                        var lastUiMs = 0L
                        var lastPct = -1

                        body.byteStream().use { input ->
                            FileOutputStream(part).use { output ->
                                BrowserOtaPolicy.copyAndVerifySha256(input, output, meta) { dl, _ ->
                                    val now = System.currentTimeMillis()
                                    val pct = if (effectiveTotal > 0L) ((dl * 100L) / effectiveTotal).toInt().coerceIn(0, 100) else 0
                                    if (dl == effectiveTotal || pct != lastPct || now - lastUiMs >= 120L) {
                                        lastUiMs = now
                                        lastPct = pct
                                        scope.launch(Dispatchers.Main) {
                                            uiState = BrowserOtaUiState.Downloading(meta, dl, effectiveTotal, pct)
                                        }
                                    }
                                }
                                output.fd.sync()
                            }
                        }
                    }

                    verifyArchivePackageAndSigners(part, meta)
                    if (target.exists()) target.delete()
                    check(part.renameTo(target)) { "写入已验签安装包失败" }
                    committed = true
                    pruneOtherApks(otaDir, keepName = target.name)
                    return target
                } finally {
                    if (!committed) part.delete()
                }
            }

            try {
                executeAttempt(primaryClient)
            } catch (firstErr: Exception) {
                if (primaryClient !== directClient && meta.source == OtaSource.GITHUB_RELEASE) {
                    executeAttempt(directClient)
                } else {
                    throw firstErr
                }
            }
        }
    }

    private suspend fun launchSystemInstaller(meta: OtaReleaseMetadata, apkFile: File) {
        if (!apkFile.isFile || apkFile.length() == 0L) {
            uiState = BrowserOtaUiState.Error("安装包缓存已清理，请重新检查更新")
            return
        }
        if (!resumed) {
            uiState = BrowserOtaUiState.ReadyToInstall(meta, apkFile)
            return
        }
        if (canRequestPackageInstalls()) {
            openInstaller(meta, apkFile)
            return
        }

        handlingPermission = true
        try {
            withContext(Dispatchers.IO) { pendingInstall.save(meta) }
            if (!resumed) {
                withContext(Dispatchers.IO) { pendingInstall.take() }
                uiState = BrowserOtaUiState.ReadyToInstall(meta, apkFile)
                return
            }
            uiState = BrowserOtaUiState.NeedsInstallPermission(meta, apkFile)
            val permission = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${appContext.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(permission)
        } catch (e: Exception) {
            withContext(Dispatchers.IO) { runCatching { pendingInstall.take() } }
            uiState = BrowserOtaUiState.Error(e.message ?: "无法打开安装权限设置")
        } finally {
            handlingPermission = false
        }
    }

    private fun openInstaller(meta: OtaReleaseMetadata, apkFile: File) {
        try {
            val contentUri = FileProvider.getUriForFile(
                appContext, "${appContext.packageName}.fileprovider", apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            appContext.startActivity(installIntent)
            uiState = BrowserOtaUiState.InstallerLaunched(meta, apkFile)
        } catch (e: Exception) {
            uiState = BrowserOtaUiState.Error(e.message ?: "无法打开系统安装器")
        }
    }

    private fun fetchGitHubLatestMetadata(repo: String): OtaReleaseMetadata {
        val apiUrl = "https://api.github.com/repos/$repo/releases/latest"
        val proxyClient = proxyGateway.createAuthenticatedGatewayClient(connectTimeoutSec = 12, readTimeoutSec = 20)

        fun getJsonWithFallback(url: String): String {
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "OmsBrowser-OTA/0.4")
                .build()
            return try {
                proxyClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("GitHub HTTP ${resp.code}")
                    resp.body?.string().orEmpty()
                }
            } catch (e: Exception) {
                directClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw e
                    resp.body?.string().orEmpty()
                }
            }
        }

        val releaseJson = getJsonWithFallback(apiUrl)
        val inspection = BrowserOtaPolicy.inspectGitHubLatestReleaseJson(releaseJson)
        if (inspection.companionManifestUrl != null) {
            val manifestResult = runCatching {
                val manifestRaw = getJsonWithFallback(inspection.companionManifestUrl)
                BrowserOtaPolicy.parseManifestJson(manifestRaw, OtaSource.GITHUB_RELEASE, inspection.companionManifestUrl)
            }.getOrNull()
            if (manifestResult != null) return manifestResult
        }
        return inspection.metadata ?: throw IllegalStateException("GitHub 最新 Release 未包含带 SHA-256 校验值的 APK 资产")
    }

    private fun openValidatedStream(meta: OtaReleaseMetadata, baseClient: OkHttpClient): Response {
        var currentUrl = meta.downloadUrl
        for (hop in 0..BrowserOtaPolicy.MAX_REDIRECT_HOPS) {
            val hopClient = baseClient.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
            val req = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", "OmsBrowser-OTA/0.4")
                .get()
                .build()
            val resp = hopClient.newCall(req).execute()
            if (resp.code in setOf(301, 302, 303, 307, 308)) {
                val loc = resp.header("Location")
                resp.close()
                check(!loc.isNullOrBlank()) { "更新下载重定向缺少目标地址" }
                check(hop < BrowserOtaPolicy.MAX_REDIRECT_HOPS) { "更新下载重定向次数过多" }
                currentUrl = BrowserOtaPolicy.validateRedirectTarget(meta, currentUrl, loc)
                continue
            }
            return resp
        }
        throw IllegalStateException("更新下载重定向次数超限")
    }

    private suspend fun getValidCachedApkOrNull(meta: OtaReleaseMetadata): File? = withContext(Dispatchers.IO) {
        val otaDir = File(appContext.cacheDir, "verified_ota")
        val target = File(otaDir, "OmsBrowser_${meta.sha256.lowercase().take(16)}.apk")
        if (!target.exists() || !target.isFile || target.length() <= 0L) return@withContext null
        val ok = runCatching {
            target.inputStream().use { input ->
                BrowserOtaPolicy.copyAndVerifySha256(input, NullOut, meta)
            }
            verifyArchivePackageAndSigners(target, meta)
            true
        }.getOrDefault(false)
        if (ok) target else {
            target.delete()
            null
        }
    }

    private fun verifyArchivePackageAndSigners(apkFile: File, meta: OtaReleaseMetadata) {
        val pm = appContext.packageManager
        val archiveInfo = checkNotNull(
            pm.getPackageArchiveInfo(apkFile.path, PackageManager.GET_SIGNING_CERTIFICATES)
        ) { "无法解析下载的 APK 签名信息" }
        val installedInfo = pm.getPackageInfo(appContext.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        BrowserOtaPolicy.validateArchiveIdentity(
            metadata = meta,
            archivePackageName = archiveInfo.packageName,
            installedPackageName = appContext.packageName,
            archiveVersionName = archiveInfo.versionName,
            archiveVersionCode = archiveInfo.longVersionCode,
            installedVersionName = installedInfo.versionName,
            installedVersionCode = installedInfo.longVersionCode,
            archiveSignersHex = extractSignersHex(archiveInfo),
            installedSignersHex = extractSignersHex(installedInfo)
        )
    }

    private fun readInstalledIdentity(): Triple<String, Long, String?> {
        return runCatching {
            val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            val srcApk = info.applicationInfo?.sourceDir?.let { File(it) }
            val installedHash = if (srcApk != null && srcApk.exists() && macLanManifestUrl.isNotBlank()) {
                runCatching { BrowserOtaPolicy.sha256Hex(srcApk.readBytes()) }.getOrNull()
            } else null
            Triple(info.versionName ?: "0.4.0", info.longVersionCode, installedHash)
        }.getOrDefault(Triple("0.4.0", 4L, null))
    }

    private fun extractSignersHex(info: PackageInfo): Set<String> {
        val signers = info.signingInfo?.let { si ->
            if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        }
        return signers?.map { BrowserOtaPolicy.sha256Hex(it.toByteArray()) }?.toSet().orEmpty()
    }

    private fun isUnmeteredWifiConnected(): Boolean {
        return runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        }.getOrDefault(false)
    }

    private fun normalizeLanUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "http://$trimmed"
        }
        return if (withScheme.endsWith(".json", ignoreCase = true)) {
            withScheme
        } else {
            withScheme.trimEnd('/') + "/ota-manifest.json"
        }
    }

    private fun pruneOtherApks(dir: File, keepName: String) {
        runCatching {
            dir.listFiles()?.forEach { f ->
                if (f.isFile && f.name != keepName) f.delete()
            }
        }
    }

    private object NullOut : OutputStream() {
        override fun write(b: Int) {}
        override fun write(b: ByteArray, off: Int, len: Int) {}
    }
}
