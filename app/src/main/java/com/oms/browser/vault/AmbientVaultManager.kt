package com.oms.browser.vault

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.mutableStateListOf
import androidx.core.content.FileProvider
import com.oms.browser.ai.BrowserAiClient
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.UaAndUrlSanitizer
import com.oms.browser.settings.BrowserSettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class VaultSourceKind(val badge: String) {
    ARTICLE("📄 文章"),
    PAPER("🎓 论文"),
    VIDEO("🎬 视频")
}

enum class VaultTriageChoice(val wireValue: String, val label: String) {
    KEEP_RAW("keep_raw", "仅存原文"),
    REFERENCE("reference", "资料备查"),
    PROCESS_LATER("process_later", "待深读"),
    PROCESS_NOW("process_now", "立即深读");

    companion object {
        fun fromWire(raw: String?): VaultTriageChoice {
            return entries.firstOrNull { it.wireValue.equals(raw, ignoreCase = true) } ?: PROCESS_LATER
        }
    }
}

enum class VaultReviewStatus {
    PENDING_REVIEW,
    APPROVED_DEPOSITED,
    DISMISSED
}

data class WebVideoTelemetry(
    val url: String,
    val title: String,
    val channelName: String,
    val durationSec: Int,
    val watchedSec: Int,
    val description: String,
    val captionLang: String,
    val captionTranscript: String
)

data class PendingVaultReviewItem(
    val captureId: String,
    val sourceKind: VaultSourceKind,
    val canonicalUrl: String,
    val title: String,
    val authorOrChannel: String,
    val englishSlug: String,
    val rawBodyMarkdown: String,
    val takeaways: List<String>,
    val triage: VaultTriageChoice = VaultTriageChoice.PROCESS_LATER,
    val personalThought: String = "",
    val videoDurationSec: Int = 0,
    val videoWatchedSec: Int = 0,
    val captionStatus: String = "",
    val capturedAtMs: Long = System.currentTimeMillis(),
    val status: VaultReviewStatus = VaultReviewStatus.PENDING_REVIEW,
    val usedAiDigest: Boolean = false
)

data class BuiltVaultPackage(
    val dir: File,
    val manifestFile: File,
    val rawSourceFile: File,
    val companionNoteFile: File?,
    val personalSeedFile: File?,
    val summaryMarkdown: String
)

/**
 * Manages zero-disruption ambient capture of web articles, academic papers, and online videos,
 * persists the in-browser human review queue (`✦ 待审沉淀箱`), and packages approved items
 * into Vault-compliant Markdown bundles transmitted via `com.oms.client` -> Mac `omsd` -> `/Users/dqrcsc/entropy/thoughts`.
 */
class AmbientVaultManager(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val settings: BrowserSettingsStore,
    private val aiClient: BrowserAiClient,
    private val onRecordLocalCuratedNote: (title: String, url: String, summaryMd: String) -> Unit
) {
    private val storageFile = File(File(appContext.filesDir, "state").apply { mkdirs() }, "ambient_vault_queue.json")
    val items = mutableStateListOf<PendingVaultReviewItem>()
    private val dismissedCanonicalUrls = LinkedHashSet<String>()
    private val inFlightUrls = HashSet<String>()

    val pendingItems: List<PendingVaultReviewItem>
        get() = items.filter { it.status == VaultReviewStatus.PENDING_REVIEW }

    val pendingCount: Int
        get() = items.count { it.status == VaultReviewStatus.PENDING_REVIEW }

    val approvedHistoryItems: List<PendingVaultReviewItem>
        get() = items.filter { it.status == VaultReviewStatus.APPROVED_DEPOSITED }

    init {
        loadFromDisk()
    }

    companion object {
        private val NOISE_PATH_PREFIXES = listOf(
            "/search", "/login", "/signin", "/signup", "/auth", "/oauth", "/checkout", "/cart"
        )
        private val PAPER_HOSTS = listOf(
            "arxiv.org", "openreview.net", "aclanthology.org", "dl.acm.org", "neurips.cc", "icml.cc"
        )
        private val VIDEO_HOSTS = listOf(
            "youtube.com", "youtu.be", "bilibili.com"
        )

        fun normalizeCanonicalUrl(rawUrl: String): String {
            return UaAndUrlSanitizer.redactShareableUrl(rawUrl.trim()).trimEnd('/')
        }

        /**
         * Classifies whether a URL is eligible for ambient capture (`ARTICLE | PAPER | VIDEO`)
         * or should be ignored (`null` for search result pages, auth walls, blank/local pages).
         */
        fun classifyCandidateUrl(rawUrl: String, hasVideoTelemetry: Boolean = false): VaultSourceKind? {
            if (rawUrl.isBlank() || (!rawUrl.startsWith("http://") && !rawUrl.startsWith("https://"))) return null
            val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return null
            val host = uri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return null
            val path = uri.path?.lowercase().orEmpty()

            if (host == "localhost" || host == "127.0.0.1" || host.startsWith("192.168.")) return null
            if (host.startsWith("accounts.") || host.startsWith("sso.") || host.startsWith("id.")) return null
            if (NOISE_PATH_PREFIXES.any { path == it || path.startsWith("$it/") || path.startsWith("$it?") }) return null
            if (host == "scholar.google.com" && path.startsWith("/scholar")) return null
            if (host in setOf("google.com", "bing.com", "cn.bing.com", "baidu.com") && (path.isEmpty() || path == "/")) return null

            if (hasVideoTelemetry) return VaultSourceKind.VIDEO
            if (VIDEO_HOSTS.any { host == it || host.endsWith(".$it") }) {
                return if (path.contains("/watch") || path.contains("/shorts/") || path.contains("/video/") || host == "youtu.be") {
                    VaultSourceKind.VIDEO
                } else null
            }
            if (PAPER_HOSTS.any { host == it || host.endsWith(".$it") } ||
                (host == "huggingface.co" && path.startsWith("/papers/"))
            ) {
                return if (path.isNotEmpty() && path != "/" && !path.startsWith("/list")) VaultSourceKind.PAPER else null
            }
            return VaultSourceKind.ARTICLE
        }

        fun generateFallbackEnglishSlug(title: String, url: String, kind: VaultSourceKind): String {
            val asciiFromTitle = title.lowercase()
                .replace(Regex("""[^a-z0-9]+"""), "_")
                .trim('_')
            if (asciiFromTitle.length >= 6) {
                return asciiFromTitle.take(48).trimEnd('_')
            }
            val uri = runCatching { Uri.parse(url) }.getOrNull()
            val seg = uri?.lastPathSegment?.lowercase()
                ?.substringBefore('.')
                ?.replace(Regex("""[^a-z0-9]+"""), "_")
                ?.trim('_')
                .orEmpty()
            val prefix = when (kind) {
                VaultSourceKind.PAPER -> "paper"
                VaultSourceKind.VIDEO -> "video"
                VaultSourceKind.ARTICLE -> "article"
            }
            val shortHash = MessageDigest.getInstance("SHA-256")
                .digest(url.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
                .take(8)
            return if (seg.length >= 4 && !seg.all { it.isDigit() }) {
                "${prefix}_${seg.take(36)}_$shortHash"
            } else {
                "${prefix}_$shortHash"
            }
        }

        fun formatSecondsClock(sec: Int): String {
            val s = sec.coerceAtLeast(0)
            return "%02d:%02d".format(s / 60, s % 60)
        }

        fun deriveArxivPdfUrl(url: String): String? {
            val m = Regex("""arxiv\.org/(?:abs|html)/([0-9]{4}\.[0-9]{4,5}(?:v\d+)?)""", RegexOption.IGNORE_CASE)
                .find(url) ?: return null
            return "https://arxiv.org/pdf/${m.groupValues[1]}"
        }

        /**
         * Builds the exact Vault-compliant Markdown files & `oms_browser_vault_v1.json` manifest
         * inside [outDir] without mutating raw source text or mixing personal thoughts into raw evidence.
         */
        fun buildVaultPackageInDir(item: PendingVaultReviewItem, outDir: File): BuiltVaultPackage {
            outDir.mkdirs()
            val zone = ZoneId.systemDefault()
            val instant = Instant.ofEpochMilli(item.capturedAtMs)
            val dateIso = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(zone).format(instant)
            val datePrefix = DateTimeFormatter.ofPattern("yyyy_MM_dd").withZone(zone).format(instant)
            val cleanSlug = item.englishSlug.lowercase()
                .replace(Regex("""[^a-z0-9]+"""), "_")
                .trim('_')
                .ifBlank { generateFallbackEnglishSlug(item.title, item.canonicalUrl, item.sourceKind) }

            val rawFileName = "${datePrefix}_${cleanSlug}.md"
            val rawFile = File(outDir, rawFileName)
            val arxivPdf = if (item.sourceKind == VaultSourceKind.PAPER) deriveArxivPdfUrl(item.canonicalUrl) else null

            val rawContent = buildString {
                appendLine("---")
                appendLine("type: source")
                appendLine("source_kind: ${item.sourceKind.name.lowercase()}")
                appendLine("source_url: \"${item.canonicalUrl.replace("\"", "\\\"")}\"")
                if (arxivPdf != null) {
                    appendLine("pdf_url: \"$arxivPdf\"")
                }
                if (item.authorOrChannel.isNotBlank()) {
                    appendLine("author: \"${item.authorOrChannel.replace("\"", "\\\"")}\"")
                }
                appendLine("captured_date: $dateIso")
                appendLine("triage: ${item.triage.wireValue}")
                if (item.sourceKind == VaultSourceKind.VIDEO) {
                    appendLine("watched_position: \"${formatSecondsClock(item.videoWatchedSec)}\"")
                    if (item.captionStatus.isNotBlank()) {
                        appendLine("caption_status: \"${item.captionStatus}\"")
                    }
                }
                appendLine("---")
                appendLine()
                appendLine("# ${item.title}")
                appendLine()
                appendLine("- **原始链接**：${item.canonicalUrl}")
                if (arxivPdf != null) appendLine("- **在线 PDF**：$arxivPdf")
                if (item.authorOrChannel.isNotBlank()) appendLine("- **作者 / 频道**：${item.authorOrChannel}")
                if (item.sourceKind == VaultSourceKind.VIDEO && item.videoDurationSec > 0) {
                    appendLine("- **观看进度**：${formatSecondsClock(item.videoWatchedSec)} / ${formatSecondsClock(item.videoDurationSec)}")
                }
                appendLine()
                appendLine("## 原文与采集证据")
                appendLine()
                appendLine(item.rawBodyMarkdown.trim())
            }
            rawFile.writeText(rawContent, Charsets.UTF_8)

            val companionNoteFile = if (item.triage != VaultTriageChoice.KEEP_RAW && item.takeaways.isNotEmpty()) {
                val noteName = "${datePrefix}_${cleanSlug}_note.md"
                File(outDir, noteName).also { nf ->
                    val noteMd = buildString {
                        appendLine("---")
                        appendLine("type: source_note")
                        appendLine("source_path: \"PLACEHOLDER\"")
                        appendLine("source_url: \"${item.canonicalUrl.replace("\"", "\\\"")}\"")
                        if (arxivPdf != null) appendLine("pdf_url: \"$arxivPdf\"")
                        appendLine("created: $dateIso")
                        appendLine("updated: $dateIso")
                        appendLine("process_level: light")
                        appendLine("triage: ${item.triage.wireValue}")
                        appendLine("---")
                        appendLine()
                        appendLine("# ${item.title}（导读伴读）")
                        appendLine()
                        appendLine("## 核心要点提炼")
                        appendLine()
                        item.takeaways.forEach { b ->
                            appendLine("- $b")
                        }
                    }
                    nf.writeText(noteMd, Charsets.UTF_8)
                }
            } else null

            val personalSeedFile = if (item.personalThought.isNotBlank()) {
                val seedName = "${datePrefix}_${cleanSlug}_seed.md"
                File(outDir, seedName).also { sf ->
                    val seedMd = buildString {
                        appendLine("---")
                        appendLine("type: idea")
                        appendLine("status: seed")
                        appendLine("source_path: \"PLACEHOLDER\"")
                        appendLine("source_url: \"${item.canonicalUrl.replace("\"", "\\\"")}\"")
                        appendLine("created: $dateIso")
                        appendLine("---")
                        appendLine()
                        appendLine("# 关于《${item.title}》的想法种子")
                        appendLine()
                        appendLine(item.personalThought.trim())
                        appendLine()
                        appendLine("## 触发来源")
                        appendLine("- [${item.title}](${item.canonicalUrl})")
                    }
                    sf.writeText(seedMd, Charsets.UTF_8)
                }
            } else null

            val manifestJson = JSONObject()
                .put("schema", "oms_browser_vault_v1")
                .put("approvedByUser", true)
                .put("captureId", item.captureId)
                .put("sourceKind", item.sourceKind.name)
                .put("canonicalUrl", item.canonicalUrl)
                .put("title", item.title)
                .put("author", item.authorOrChannel)
                .put("datePrefix", datePrefix)
                .put("createdDateIso", dateIso)
                .put("englishSlug", cleanSlug)
                .put("triage", item.triage.wireValue)
                .put("processLevel", if (companionNoteFile != null) "light" else "raw")
                .put("rawSourceFileName", rawFile.name)
                .apply {
                    if (companionNoteFile != null) put("companionNoteFileName", companionNoteFile.name)
                    if (personalSeedFile != null) put("personalThoughtSeedFileName", personalSeedFile.name)
                }
            val manifestFile = File(outDir, "oms_browser_vault_v1.json")
            manifestFile.writeText(manifestJson.toString(2), Charsets.UTF_8)

            val summaryMd = buildString {
                item.takeaways.forEach { appendLine("• $it") }
                if (item.personalThought.isNotBlank()) {
                    appendLine("💭 我的想法：${item.personalThought}")
                }
            }.trim()

            return BuiltVaultPackage(
                dir = outDir,
                manifestFile = manifestFile,
                rawSourceFile = rawFile,
                companionNoteFile = companionNoteFile,
                personalSeedFile = personalSeedFile,
                summaryMarkdown = summaryMd
            )
        }
    }

    fun isAlreadyTrackedOrDismissed(rawUrl: String): Boolean {
        val norm = normalizeCanonicalUrl(rawUrl)
        if (norm.isEmpty()) return true
        if (norm in dismissedCanonicalUrls || norm in inFlightUrls) return true
        return items.any { it.canonicalUrl == norm }
    }

    /**
     * Triggered silently after user dwells on an article/paper tab or explicitly taps "加入待审箱".
     */
    fun captureArticleOrPaperSnapshot(
        snapshot: LReadSnapshot,
        rawTabUrl: String,
        forceManual: Boolean = false
    ) {
        if (!forceManual && !settings.ambientCaptureEnabled) return
        val canonical = normalizeCanonicalUrl(snapshot.canonicalUrl.ifBlank { rawTabUrl })
        val kind = classifyCandidateUrl(canonical, hasVideoTelemetry = false) ?: return
        if (!forceManual && isAlreadyTrackedOrDismissed(canonical)) return

        val bodyText = snapshot.blocks.joinToString("\n\n") { it.markdown }
        if (!forceManual && bodyText.length < 180) return
        if (!inFlightUrls.add(canonical)) return

        scope.launch {
            try {
                val aiDigest = if (settings.ambientAiPreDigestEnabled) {
                    withContext(Dispatchers.IO) {
                        aiClient.generateAmbientPreDigestBlocking(
                            title = snapshot.title,
                            url = canonical,
                            sourceKind = kind.name,
                            excerpt = bodyText
                        )
                    }
                } else null

                val fallbackTakeaways = snapshot.blocks
                    .map { it.plainText.trim() }
                    .filter { it.length >= 24 }
                    .take(3)
                    .map { it.take(72) }
                    .ifEmpty { listOf("已捕获正文共 ${bodyText.length} 字") }

                val slug = aiDigest?.englishSlug?.takeIf { it.isNotBlank() }
                    ?: generateFallbackEnglishSlug(snapshot.title, canonical, kind)
                val triage = aiDigest?.suggestedTriage?.let { VaultTriageChoice.fromWire(it) }
                    ?: VaultTriageChoice.PROCESS_LATER

                val newItem = PendingVaultReviewItem(
                    captureId = "cap_${System.currentTimeMillis()}",
                    sourceKind = kind,
                    canonicalUrl = canonical,
                    title = snapshot.title.ifBlank { canonical },
                    authorOrChannel = snapshot.author,
                    englishSlug = slug,
                    rawBodyMarkdown = bodyText.take(48_000),
                    takeaways = aiDigest?.takeaways ?: fallbackTakeaways,
                    triage = triage,
                    status = VaultReviewStatus.PENDING_REVIEW,
                    usedAiDigest = aiDigest != null
                )

                val existingIdx = items.indexOfFirst { it.canonicalUrl == canonical }
                if (existingIdx >= 0) {
                    if (forceManual) items[existingIdx] = newItem
                } else {
                    items.add(0, newItem)
                }
                persistToDisk()
            } finally {
                inFlightUrls.remove(canonical)
            }
        }
    }

    /**
     * Triggered passively when `<video>` telemetry or YouTube CC transcript arrives from WebView.
     */
    fun onVideoTelemetryReceived(telemetry: WebVideoTelemetry, forceManual: Boolean = false) {
        if (!forceManual && (!settings.ambientCaptureEnabled || !settings.ambientVideoCaptureEnabled)) return
        val canonical = normalizeCanonicalUrl(telemetry.url)
        if (canonical.isEmpty() || canonical in dismissedCanonicalUrls) return

        val existingIdx = items.indexOfFirst { it.canonicalUrl == canonical }
        if (existingIdx >= 0) {
            val prev = items[existingIdx]
            if (prev.status == VaultReviewStatus.PENDING_REVIEW) {
                val upgradedTranscript = telemetry.captionTranscript.isNotBlank() && prev.captionStatus != "available"
                val progressedFurther = telemetry.watchedSec > prev.videoWatchedSec + 5
                if (upgradedTranscript || progressedFurther) {
                    val updatedRaw = formatVideoRawEvidence(telemetry)
                    items[existingIdx] = prev.copy(
                        videoDurationSec = maxOf(prev.videoDurationSec, telemetry.durationSec),
                        videoWatchedSec = maxOf(prev.videoWatchedSec, telemetry.watchedSec),
                        captionStatus = if (telemetry.captionTranscript.isNotBlank()) "available (${telemetry.captionLang})" else prev.captionStatus,
                        rawBodyMarkdown = if (upgradedTranscript) updatedRaw else prev.rawBodyMarkdown
                    )
                    persistToDisk()
                }
            }
            return
        }

        if (!forceManual && telemetry.watchedSec < 10 && telemetry.captionTranscript.isBlank()) return
        if (!inFlightUrls.add(canonical)) return

        scope.launch {
            try {
                val rawVideoMd = formatVideoRawEvidence(telemetry)
                val aiDigest = if (settings.ambientAiPreDigestEnabled) {
                    withContext(Dispatchers.IO) {
                        aiClient.generateAmbientPreDigestBlocking(
                            title = telemetry.title,
                            url = canonical,
                            sourceKind = VaultSourceKind.VIDEO.name,
                            excerpt = rawVideoMd
                        )
                    }
                } else null

                val fallbackBullets = buildList {
                    if (telemetry.channelName.isNotBlank()) add("频道 / UP主：${telemetry.channelName}")
                    if (telemetry.captionTranscript.isNotBlank()) {
                        add("已自动捕获网页内嵌字幕（${telemetry.captionTranscript.length} 字）")
                    } else if (telemetry.description.isNotBlank()) {
                        add("简介摘录：${telemetry.description.take(65)}")
                    } else {
                        add("已记录视频观看锚点 ${formatSecondsClock(telemetry.watchedSec)}")
                    }
                }

                val item = PendingVaultReviewItem(
                    captureId = "vid_${System.currentTimeMillis()}",
                    sourceKind = VaultSourceKind.VIDEO,
                    canonicalUrl = canonical,
                    title = telemetry.title.ifBlank { canonical },
                    authorOrChannel = telemetry.channelName,
                    englishSlug = aiDigest?.englishSlug?.takeIf { it.isNotBlank() }
                        ?: generateFallbackEnglishSlug(telemetry.title, canonical, VaultSourceKind.VIDEO),
                    rawBodyMarkdown = rawVideoMd,
                    takeaways = aiDigest?.takeaways ?: fallbackBullets,
                    triage = aiDigest?.suggestedTriage?.let { VaultTriageChoice.fromWire(it) } ?: VaultTriageChoice.PROCESS_LATER,
                    videoDurationSec = telemetry.durationSec,
                    videoWatchedSec = telemetry.watchedSec,
                    captionStatus = if (telemetry.captionTranscript.isNotBlank()) "available (${telemetry.captionLang})" else "web_caption_unavailable",
                    usedAiDigest = aiDigest != null
                )
                items.add(0, item)
                persistToDisk()
            } finally {
                inFlightUrls.remove(canonical)
            }
        }
    }

    fun updateDraftReviewFields(
        captureId: String,
        triage: VaultTriageChoice? = null,
        personalThought: String? = null
    ) {
        val idx = items.indexOfFirst { it.captureId == captureId }
        if (idx < 0) return
        val cur = items[idx]
        items[idx] = cur.copy(
            triage = triage ?: cur.triage,
            personalThought = personalThought ?: cur.personalThought
        )
        persistToDisk()
    }

    fun dismissReviewItem(captureId: String) {
        val idx = items.indexOfFirst { it.captureId == captureId }
        if (idx < 0) return
        val removed = items.removeAt(idx)
        dismissedCanonicalUrls.add(removed.canonicalUrl)
        persistToDisk()
    }

    /**
     * Packages the reviewed item and silently hands it off to `com.oms.client/.share.ShareReceiverActivity`
     * (`oms_intent_tag = "pkb_vault"`), which streams it to Mac `omsd` for automatic Vault deposition!
     */
    suspend fun approveAndDeposit(captureId: String): Boolean {
        val idx = items.indexOfFirst { it.captureId == captureId }
        if (idx < 0) return false
        val item = items[idx]

        val pkg = withContext(Dispatchers.IO) {
            val outDir = File(File(appContext.cacheDir, "vault_packages"), item.captureId)
            buildVaultPackageInDir(item, outDir)
        }

        val sentToQingJian = withContext(Dispatchers.Main) {
            dispatchSilentQingJianVaultShare(item, pkg)
        }

        val updated = item.copy(status = VaultReviewStatus.APPROVED_DEPOSITED)
        items[idx] = updated
        persistToDisk()
        onRecordLocalCuratedNote(item.title, item.canonicalUrl, pkg.summaryMarkdown)
        return sentToQingJian
    }

    suspend fun approveAllPending(): Int {
        val ids = pendingItems.map { it.captureId }
        var count = 0
        for (id in ids) {
            approveAndDeposit(id)
            count++
        }
        return count
    }

    private fun dispatchSilentQingJianVaultShare(item: PendingVaultReviewItem, pkg: BuiltVaultPackage): Boolean {
        val authority = "${appContext.packageName}.fileprovider"
        val filesToShare = buildList {
            add(pkg.manifestFile)
            add(pkg.rawSourceFile)
            if (pkg.companionNoteFile != null) add(pkg.companionNoteFile)
            if (pkg.personalSeedFile != null) add(pkg.personalSeedFile)
        }
        val uris = ArrayList<Uri>(filesToShare.map { FileProvider.getUriForFile(appContext, authority, it) })

        var clip: ClipData? = null
        for (u in uris) {
            if (clip == null) {
                clip = ClipData.newRawUri("vault_pkg", u)
            } else {
                clip.addItem(ClipData.Item(u))
            }
        }

        val directShareIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            component = ComponentName("com.oms.client", "com.oms.client.share.ShareReceiverActivity")
            type = "text/markdown"
            putExtra("oms_intent_tag", "pkb_vault")
            putExtra(Intent.EXTRA_SUBJECT, "📚 [青简浏览器过审入库] ${item.title}")
            putExtra(
                Intent.EXTRA_TEXT,
                "来源：${item.canonicalUrl}\n分类：${item.sourceKind.name} (${item.triage.wireValue})\n${pkg.summaryMarkdown}"
            )
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            clipData = clip
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        // Explicitly grant URI read permission to com.oms.client as well
        uris.forEach { u ->
            runCatching {
                appContext.grantUriPermission("com.oms.client", u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }

        return runCatching {
            appContext.startActivity(directShareIntent)
            true
        }.getOrDefault(false)
    }

    private fun formatVideoRawEvidence(t: WebVideoTelemetry): String {
        return buildString {
            if (t.description.isNotBlank()) {
                appendLine("### 视频简介")
                appendLine(t.description.trim())
                appendLine()
            }
            appendLine("### 字幕与时间轴记录")
            if (t.captionTranscript.isNotBlank()) {
                appendLine("（字幕语种：${t.captionLang.ifBlank { "auto" }}）")
                appendLine()
                appendLine(t.captionTranscript.trim())
            } else {
                appendLine("当前网页未暴露公开内嵌 CC 字幕轨（已记录观看时间锚点 `${formatSecondsClock(t.watchedSec)}`；如需完整口播逐字稿，可在 Mac 端对原始链接运行音轨 ASR）。")
            }
        }
    }

    private fun persistToDisk() {
        runCatching {
            val arr = JSONArray()
            items.take(80).forEach { it ->
                val bullets = JSONArray().apply { it.takeaways.forEach { b -> put(b) } }
                arr.put(
                    JSONObject()
                        .put("captureId", it.captureId)
                        .put("sourceKind", it.sourceKind.name)
                        .put("canonicalUrl", it.canonicalUrl)
                        .put("title", it.title)
                        .put("author", it.authorOrChannel)
                        .put("englishSlug", it.englishSlug)
                        .put("rawBodyMarkdown", it.rawBodyMarkdown)
                        .put("takeaways", bullets)
                        .put("triage", it.triage.wireValue)
                        .put("personalThought", it.personalThought)
                        .put("videoDurationSec", it.videoDurationSec)
                        .put("videoWatchedSec", it.videoWatchedSec)
                        .put("captionStatus", it.captionStatus)
                        .put("capturedAtMs", it.capturedAtMs)
                        .put("status", it.status.name)
                        .put("usedAiDigest", it.usedAiDigest)
                )
            }
            val dismissedArr = JSONArray().apply { dismissedCanonicalUrls.take(200).forEach { put(it) } }
            val root = JSONObject()
                .put("items", arr)
                .put("dismissed", dismissedArr)
            val tmp = File(storageFile.parentFile, "${storageFile.name}.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(storageFile)) {
                storageFile.writeText(root.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun loadFromDisk() {
        if (!storageFile.exists()) return
        runCatching {
            val root = JSONObject(storageFile.readText(Charsets.UTF_8))
            val dArr = root.optJSONArray("dismissed")
            if (dArr != null) {
                for (i in 0 until dArr.length()) {
                    val u = dArr.optString(i)
                    if (u.isNotBlank()) dismissedCanonicalUrls.add(u)
                }
            }
            val arr = root.optJSONArray("items") ?: return
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val bArr = o.optJSONArray("takeaways") ?: JSONArray()
                val bullets = (0 until bArr.length()).mapNotNull { idx -> bArr.optString(idx).takeIf { it.isNotBlank() } }
                items.add(
                    PendingVaultReviewItem(
                        captureId = o.optString("captureId"),
                        sourceKind = runCatching { VaultSourceKind.valueOf(o.optString("sourceKind")) }.getOrDefault(VaultSourceKind.ARTICLE),
                        canonicalUrl = o.optString("canonicalUrl"),
                        title = o.optString("title"),
                        authorOrChannel = o.optString("author"),
                        englishSlug = o.optString("englishSlug"),
                        rawBodyMarkdown = o.optString("rawBodyMarkdown"),
                        takeaways = bullets,
                        triage = VaultTriageChoice.fromWire(o.optString("triage")),
                        personalThought = o.optString("personalThought"),
                        videoDurationSec = o.optInt("videoDurationSec", 0),
                        videoWatchedSec = o.optInt("videoWatchedSec", 0),
                        captionStatus = o.optString("captionStatus"),
                        capturedAtMs = o.optLong("capturedAtMs", System.currentTimeMillis()),
                        status = runCatching { VaultReviewStatus.valueOf(o.optString("status")) }.getOrDefault(VaultReviewStatus.PENDING_REVIEW),
                        usedAiDigest = o.optBoolean("usedAiDigest", false)
                    )
                )
            }
        }
    }
}
