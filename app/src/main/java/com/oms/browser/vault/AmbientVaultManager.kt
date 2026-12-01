package com.oms.browser.vault

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.mutableStateListOf
import androidx.core.content.FileProvider
import com.oms.browser.ai.BrowserAiClient
import com.oms.browser.data.OmsBrowserDb
import com.oms.browser.ipc.OmsHostBridgeClient
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.UaAndUrlSanitizer
import com.oms.browser.settings.BrowserSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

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
    val usedAiDigest: Boolean = false,
    val deliveryState: String = "",
    val depositedPaths: List<String> = emptyList()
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
    private val onRecordLocalCuratedNote: (title: String, url: String, summaryMd: String) -> Unit,
    private val db: OmsBrowserDb = OmsBrowserDb(appContext),
    private val bridgeCall: (suspend (method: String, params: JSONObject) -> JSONObject)? = null,
    loadOnInit: Boolean = true
) {
    val items = mutableStateListOf<PendingVaultReviewItem>()
    private val dismissedCanonicalUrls = LinkedHashSet<String>()
    private val inFlightUrls = HashSet<String>()
    private val draftSaveJobs = ConcurrentHashMap<String, Job>()
    private val flushMutex = Mutex()

    /**
     * Single ordered writer for ambient rows. Writes run one at a time in the order they were
     * issued, so a delete can never overtake an earlier upsert (resurrecting a dismissed item)
     * and a stale draft save can never land after the approved state.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val dbWriter = Dispatchers.IO.limitedParallelism(1)

    private fun enqueueDbWrite(block: () -> Unit): Job =
        scope.launch(dbWriter) { runCatching(block) }

    /** Suspends until every write issued before it has been applied. */
    internal suspend fun awaitPendingDbWrites() {
        withContext(dbWriter) { }
    }

    val pendingItems: List<PendingVaultReviewItem>
        get() = items.filter { it.status == VaultReviewStatus.PENDING_REVIEW }

    val pendingCount: Int
        get() = items.count { it.status == VaultReviewStatus.PENDING_REVIEW }

    val approvedHistoryItems: List<PendingVaultReviewItem>
        get() = items.filter { it.status == VaultReviewStatus.APPROVED_DEPOSITED }

    val queuedForMacCount: Int
        get() = items.count {
            it.status == VaultReviewStatus.APPROVED_DEPOSITED && it.deliveryState == DELIVERY_QUEUED_FOR_MAC
        }

    init {
        if (loadOnInit) {
            reloadFromDb()
        }
    }

    companion object {
        const val METHOD_VAULT_DEPOSIT = "mac.vault.deposit"
        const val DELIVERY_DEPOSITED = "DEPOSITED"
        const val DELIVERY_QUEUED_FOR_MAC = "QUEUED_FOR_MAC"
        const val DELIVERY_SHARE_FALLBACK = "SHARE_FALLBACK"
        const val MIN_ENGAGEMENT_SCROLL_PX = 120

        private val OFFLINE_QUEUE_CODES = setOf(
            "MAC_OFFLINE",
            "TIMEOUT",
            "TRANSPORT_DISCONNECTED"
        )
        private val SHARE_FALLBACK_CODES = setOf(
            "HOST_UNAVAILABLE",
            "METHOD_NOT_ALLOWED",
            "SCOPE_DENIED"
        )

        private val NOISE_PATH_PREFIXES = listOf(
            "/search", "/login", "/signin", "/signup", "/auth", "/oauth", "/checkout", "/cart"
        )
        private val PAPER_HOSTS = listOf(
            "arxiv.org", "openreview.net", "aclanthology.org", "dl.acm.org", "neurips.cc", "icml.cc"
        )
        private val VIDEO_HOSTS = listOf(
            "youtube.com", "youtu.be", "bilibili.com"
        )

        fun shouldTriggerAmbientDwell(
            scrollDeltaPx: Int,
            isAppInForeground: Boolean,
            hasVideoProgress: Boolean
        ): Boolean {
            if (!isAppInForeground) return false
            return scrollDeltaPx >= MIN_ENGAGEMENT_SCROLL_PX || hasVideoProgress
        }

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

        private data class RenderedVaultArtifacts(
            val dateIso: String,
            val datePrefix: String,
            val cleanSlug: String,
            val rawFileName: String,
            val rawContent: String,
            val companionNoteFileName: String?,
            val companionNoteMarkdown: String?,
            val personalSeedFileName: String?,
            val personalSeedMarkdown: String?,
            val summaryMarkdown: String
        )

        private fun renderVaultArtifacts(item: PendingVaultReviewItem): RenderedVaultArtifacts {
            val zone = ZoneId.systemDefault()
            val instant = Instant.ofEpochMilli(item.capturedAtMs)
            val dateIso = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(zone).format(instant)
            val datePrefix = DateTimeFormatter.ofPattern("yyyy_MM_dd").withZone(zone).format(instant)
            val cleanSlug = item.englishSlug.lowercase()
                .replace(Regex("""[^a-z0-9]+"""), "_")
                .trim('_')
                .ifBlank { generateFallbackEnglishSlug(item.title, item.canonicalUrl, item.sourceKind) }

            val rawFileName = "${datePrefix}_${cleanSlug}.md"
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

            val companionNoteFileName: String?
            val companionNoteMarkdown: String?
            if (item.triage != VaultTriageChoice.KEEP_RAW && item.takeaways.isNotEmpty()) {
                companionNoteFileName = "${datePrefix}_${cleanSlug}_note.md"
                companionNoteMarkdown = buildString {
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
            } else {
                companionNoteFileName = null
                companionNoteMarkdown = null
            }

            val personalSeedFileName: String?
            val personalSeedMarkdown: String?
            if (item.personalThought.isNotBlank()) {
                personalSeedFileName = "${datePrefix}_${cleanSlug}_seed.md"
                personalSeedMarkdown = buildString {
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
            } else {
                personalSeedFileName = null
                personalSeedMarkdown = null
            }

            val summaryMd = buildString {
                item.takeaways.forEach { appendLine("• $it") }
                if (item.personalThought.isNotBlank()) {
                    appendLine("💭 我的想法：${item.personalThought}")
                }
            }.trim()

            return RenderedVaultArtifacts(
                dateIso = dateIso,
                datePrefix = datePrefix,
                cleanSlug = cleanSlug,
                rawFileName = rawFileName,
                rawContent = rawContent,
                companionNoteFileName = companionNoteFileName,
                companionNoteMarkdown = companionNoteMarkdown,
                personalSeedFileName = personalSeedFileName,
                personalSeedMarkdown = personalSeedMarkdown,
                summaryMarkdown = summaryMd
            )
        }

        /**
         * Builds the JSON RPC payload for `mac.vault.deposit` matching `mac-host`'s
         * `BrowserVaultRpcDepositPayload` contract (`depositBrowserVaultPayload`).
         */
        fun buildRpcDepositPayload(item: PendingVaultReviewItem): JSONObject {
            val art = renderVaultArtifacts(item)
            return JSONObject()
                .put("approvedByUser", true)
                .put("captureId", item.captureId)
                .put("sourceKind", item.sourceKind.name)
                .put("canonicalUrl", item.canonicalUrl)
                .put("title", item.title)
                .put("author", item.authorOrChannel)
                .put("datePrefix", art.datePrefix)
                .put("createdDateIso", art.dateIso)
                .put("englishSlug", art.cleanSlug)
                .put("triage", item.triage.wireValue)
                .put("processLevel", if (art.companionNoteMarkdown != null) "light" else "raw")
                .put("rawSourceMarkdown", art.rawContent)
                .apply {
                    if (art.companionNoteMarkdown != null) {
                        put("companionNoteMarkdown", art.companionNoteMarkdown)
                    }
                    if (art.personalSeedMarkdown != null) {
                        put("personalThoughtSeedMarkdown", art.personalSeedMarkdown)
                    }
                }
        }

        /**
         * Builds the exact Vault-compliant Markdown files & `oms_browser_vault_v1.json` manifest
         * inside [outDir] without mutating raw source text or mixing personal thoughts into raw evidence.
         */
        fun buildVaultPackageInDir(item: PendingVaultReviewItem, outDir: File): BuiltVaultPackage {
            outDir.mkdirs()
            val art = renderVaultArtifacts(item)

            val rawFile = File(outDir, art.rawFileName)
            rawFile.writeText(art.rawContent, Charsets.UTF_8)

            val companionNoteFile = if (art.companionNoteFileName != null && art.companionNoteMarkdown != null) {
                File(outDir, art.companionNoteFileName).also { nf ->
                    nf.writeText(art.companionNoteMarkdown, Charsets.UTF_8)
                }
            } else null

            val personalSeedFile = if (art.personalSeedFileName != null && art.personalSeedMarkdown != null) {
                File(outDir, art.personalSeedFileName).also { sf ->
                    sf.writeText(art.personalSeedMarkdown, Charsets.UTF_8)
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
                .put("datePrefix", art.datePrefix)
                .put("createdDateIso", art.dateIso)
                .put("englishSlug", art.cleanSlug)
                .put("triage", item.triage.wireValue)
                .put("processLevel", if (companionNoteFile != null) "light" else "raw")
                .put("rawSourceFileName", rawFile.name)
                .apply {
                    if (companionNoteFile != null) put("companionNoteFileName", companionNoteFile.name)
                    if (personalSeedFile != null) put("personalThoughtSeedFileName", personalSeedFile.name)
                }
            val manifestFile = File(outDir, "oms_browser_vault_v1.json")
            manifestFile.writeText(manifestJson.toString(2), Charsets.UTF_8)

            return BuiltVaultPackage(
                dir = outDir,
                manifestFile = manifestFile,
                rawSourceFile = rawFile,
                companionNoteFile = companionNoteFile,
                personalSeedFile = personalSeedFile,
                summaryMarkdown = art.summaryMarkdown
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
                    if (forceManual) {
                        val oldId = items[existingIdx].captureId
                        items[existingIdx] = newItem
                        if (oldId != newItem.captureId) {
                            enqueueDbWrite { db.deleteAmbientItem(oldId) }
                        }
                        persistItemAsync(newItem)
                    }
                } else {
                    items.add(0, newItem)
                    persistItemAsync(newItem)
                }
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
                    val updated = prev.copy(
                        videoDurationSec = maxOf(prev.videoDurationSec, telemetry.durationSec),
                        videoWatchedSec = maxOf(prev.videoWatchedSec, telemetry.watchedSec),
                        captionStatus = if (telemetry.captionTranscript.isNotBlank()) "available (${telemetry.captionLang})" else prev.captionStatus,
                        rawBodyMarkdown = if (upgradedTranscript) updatedRaw else prev.rawBodyMarkdown
                    )
                    items[existingIdx] = updated
                    persistItemAsync(updated)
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
                persistItemAsync(item)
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
        val updated = cur.copy(
            triage = triage ?: cur.triage,
            personalThought = personalThought ?: cur.personalThought
        )
        items[idx] = updated
        scheduleDebouncedItemPersist(updated)
    }

    fun dismissReviewItem(captureId: String) {
        val idx = items.indexOfFirst { it.captureId == captureId }
        if (idx < 0) return
        val removed = items.removeAt(idx)
        dismissedCanonicalUrls.add(removed.canonicalUrl)
        draftSaveJobs.remove(removed.captureId)?.cancel()
        enqueueDbWrite {
            db.deleteAmbientItem(removed.captureId)
            db.addDismissedAmbientUrl(removed.canonicalUrl)
        }
    }

    /**
     * Deposits the reviewed item silently via `mac.vault.deposit` IPC bridge (recording real Mac Vault
     * relative path receipts or queuing offline as `QUEUED_FOR_MAC`), falling back to
     * `ShareReceiverActivity` ONLY when no host bridge is available or the method/scope is denied.
     */
    suspend fun approveAndDeposit(captureId: String): Boolean {
        val idx = items.indexOfFirst { it.captureId == captureId }
        if (idx < 0) return false
        val item = items[idx]
        draftSaveJobs.remove(captureId)?.cancel()

        val art = renderVaultArtifacts(item)
        var shouldFallbackToShare = bridgeCall == null

        if (bridgeCall != null) {
            val payload = buildRpcDepositPayload(item)
            val resp = invokeBridgeSafe(METHOD_VAULT_DEPOSIT, payload)
            val ok = resp.optBoolean("ok", false)
            val deposited = resp.optBoolean("deposited", false)
            val code = resp.optString("code", "").uppercase()

            when {
                ok && deposited -> {
                    val paths = parseStringArray(resp.optJSONArray("depositedRelativePaths"))
                    val updated = item.copy(
                        status = VaultReviewStatus.APPROVED_DEPOSITED,
                        deliveryState = DELIVERY_DEPOSITED,
                        depositedPaths = paths
                    )
                    applyAndPersistApprovedItem(updated, art.summaryMarkdown)
                    return true
                }
                code in OFFLINE_QUEUE_CODES -> {
                    val updated = item.copy(
                        status = VaultReviewStatus.APPROVED_DEPOSITED,
                        deliveryState = DELIVERY_QUEUED_FOR_MAC,
                        depositedPaths = emptyList()
                    )
                    applyAndPersistApprovedItem(updated, art.summaryMarkdown)
                    return true
                }
                code in SHARE_FALLBACK_CODES -> {
                    shouldFallbackToShare = true
                }
                else -> {
                    return false
                }
            }
        }

        if (!shouldFallbackToShare) return false

        val pkg = withContext(Dispatchers.IO) {
            val outDir = File(File(appContext.cacheDir, "vault_packages"), item.captureId)
            buildVaultPackageInDir(item, outDir)
        }

        val sentToQingJian = withContext(Dispatchers.Main) {
            dispatchSilentQingJianVaultShare(item, pkg)
        }

        val updated = item.copy(
            status = VaultReviewStatus.APPROVED_DEPOSITED,
            deliveryState = if (sentToQingJian) DELIVERY_SHARE_FALLBACK else ""
        )
        applyAndPersistApprovedItem(updated, pkg.summaryMarkdown)
        return sentToQingJian
    }

    /**
     * Silently flushes all approved items queued in `QUEUED_FOR_MAC` state once Mac reconnects,
     * updating their `deliveryState` to `DEPOSITED` and recording exact Vault relative paths.
     */
    suspend fun flushPendingVaultDeposits(): Int = flushMutex.withLock {
        val bridge = bridgeCall ?: return@withLock 0
        val queued = items.filter {
            it.status == VaultReviewStatus.APPROVED_DEPOSITED && it.deliveryState == DELIVERY_QUEUED_FOR_MAC
        }
        if (queued.isEmpty()) return@withLock 0

        var flushed = 0
        for (item in queued) {
            val resp = invokeBridgeSafe(METHOD_VAULT_DEPOSIT, buildRpcDepositPayload(item), bridge)
            if (resp.optBoolean("ok", false) && resp.optBoolean("deposited", false)) {
                val paths = parseStringArray(resp.optJSONArray("depositedRelativePaths"))
                val updated = item.copy(
                    deliveryState = DELIVERY_DEPOSITED,
                    depositedPaths = paths
                )
                val curIdx = items.indexOfFirst { it.captureId == item.captureId }
                if (curIdx >= 0) {
                    items[curIdx] = updated
                }
                withContext(dbWriter) {
                    runCatching { db.upsertAmbientItem(updated) }
                }
                flushed++
            } else {
                val code = resp.optString("code", "").uppercase()
                if (code in OFFLINE_QUEUE_CODES || code in SHARE_FALLBACK_CODES) {
                    break
                }
            }
        }
        flushed
    }

    private suspend fun applyAndPersistApprovedItem(
        updated: PendingVaultReviewItem,
        summaryMarkdown: String
    ) {
        val curIdx = items.indexOfFirst { it.captureId == updated.captureId }
        if (curIdx >= 0) {
            items[curIdx] = updated
        }
        withContext(dbWriter) {
            runCatching { db.upsertAmbientItem(updated) }
        }
        onRecordLocalCuratedNote(updated.title, updated.canonicalUrl, summaryMarkdown)
    }

    private suspend fun invokeBridgeSafe(
        method: String,
        params: JSONObject,
        bridge: suspend (String, JSONObject) -> JSONObject = bridgeCall!!
    ): JSONObject {
        return try {
            bridge(method, params)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            OmsHostBridgeClient.errorJson("HOST_UNAVAILABLE", retryable = true, message = t.message)
        }
    }

    private fun parseStringArray(arr: JSONArray?): List<String> {
        if (arr == null || arr.length() == 0) return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optString(i).trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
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

    fun reloadFromDb() {
        runCatching {
            val loadedItems = db.listAmbientItems()
            val loadedDismissed = db.listDismissedAmbientUrls()
            applyLoadedFromDb(loadedItems, loadedDismissed)
        }
    }

    /**
     * Applies DB-loaded records on the Main thread without clobbering items that were already
     * captured or dismissed while asynchronous cold-start loading was in flight.
     */
    fun applyLoadedFromDb(
        loadedItems: List<PendingVaultReviewItem>,
        loadedDismissed: Collection<String>
    ) {
        val existingById = items.associateBy { it.captureId }
        val merged = ArrayList<PendingVaultReviewItem>(items.size + loadedItems.size)
        merged.addAll(items)
        loadedItems.forEach { loaded ->
            if (loaded.captureId !in existingById) {
                merged.add(loaded)
            }
        }
        items.clear()
        items.addAll(merged)
        dismissedCanonicalUrls.addAll(loadedDismissed)
    }

    private fun persistItemAsync(item: PendingVaultReviewItem) {
        draftSaveJobs.remove(item.captureId)?.cancel()
        enqueueDbWrite { db.upsertAmbientItem(item) }
    }

    private fun scheduleDebouncedItemPersist(item: PendingVaultReviewItem) {
        // Debounce on the caller's dispatcher, then hand the write to the ordered writer. Once a
        // write is enqueued it stays ahead of any later approve/dismiss write for the same item.
        val job = scope.launch {
            delay(300L)
            enqueueDbWrite { db.upsertAmbientItem(item) }
        }
        draftSaveJobs.put(item.captureId, job)?.cancel()
        // Remove only our own handle; a newer debounced save for the same item must stay cancellable.
        job.invokeOnCompletion { draftSaveJobs.remove(item.captureId, job) }
    }
}
