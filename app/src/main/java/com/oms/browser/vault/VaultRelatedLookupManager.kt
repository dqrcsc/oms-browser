package com.oms.browser.vault

import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

data class VaultRelatedHit(
    val relativePath: String,
    val title: String,
    val kind: String,
    val excerpt: String,
    val score: Double
)

/**
 * Passively queries Mac `omsd`'s `mac.vault.search_related` RPC for the current reading tab,
 * caching results per normalized URL and degrading silently when Mac / bridge is offline.
 */
class VaultRelatedLookupManager(
    private val scope: CoroutineScope,
    private val bridgeCall: suspend (method: String, params: JSONObject) -> JSONObject
) {
    companion object {
        const val METHOD_SEARCH_RELATED = "mac.vault.search_related"
        const val DEFAULT_LIMIT = 4

        private val TRACKING_QUERY_KEYS = setOf(
            "fbclid", "gclid", "spm", "vd_source", "ref", "from", "source", "share_source"
        )

        fun normalizeLookupUrl(rawUrl: String): String {
            val redacted = AmbientVaultManager.normalizeCanonicalUrl(rawUrl)
            if (redacted.isEmpty()) return ""
            return runCatching {
                val uri = URI(redacted)
                val scheme = uri.scheme?.lowercase() ?: return@runCatching redacted
                val host = uri.host?.lowercase() ?: return@runCatching redacted
                val path = (uri.rawPath ?: "").trimEnd('/')
                val cleanQuery = uri.rawQuery
                    ?.split('&')
                    ?.filter { it.isNotBlank() }
                    ?.filterNot { pair ->
                        val key = pair.substringBefore('=').lowercase()
                        key.startsWith("utm_") || key in TRACKING_QUERY_KEYS
                    }
                    ?.joinToString("&")
                    ?.ifEmpty { null }
                URI(scheme, null, host, uri.port, path.ifEmpty { null }, cleanQuery, null)
                    .toString()
                    .trimEnd('/')
            }.getOrDefault(redacted)
        }
    }

    val relatedHitsByUrl = mutableStateMapOf<String, List<VaultRelatedHit>>()
    private val cache = ConcurrentHashMap<String, List<VaultRelatedHit>>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    fun getCachedHitsForUrl(url: String): List<VaultRelatedHit> {
        val key = normalizeLookupUrl(url)
        if (key.isEmpty()) return emptyList()
        return relatedHitsByUrl[key] ?: cache[key].orEmpty()
    }

    suspend fun lookupRelated(
        title: String,
        url: String,
        limit: Int = DEFAULT_LIMIT
    ): List<VaultRelatedHit> {
        val normUrl = normalizeLookupUrl(url)
        if (normUrl.isEmpty() && title.isBlank()) return emptyList()
        if (normUrl.isNotEmpty()) {
            cache[normUrl]?.let { cached ->
                relatedHitsByUrl[normUrl] = cached
                return cached
            }
        }

        val params = JSONObject().apply {
            if (title.isNotBlank()) put("title", title.trim().take(240))
            if (normUrl.isNotEmpty()) put("url", normUrl)
            put("limit", limit.coerceIn(1, 10))
        }

        val resp = try {
            bridgeCall(METHOD_SEARCH_RELATED, params)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return emptyList()
        }

        if (!resp.optBoolean("ok", false)) {
            return emptyList()
        }

        val hits = parseHits(resp.optJSONArray("items"))
        if (normUrl.isNotEmpty()) {
            cache[normUrl] = hits
            relatedHitsByUrl[normUrl] = hits
        }
        return hits
    }

    fun prefetchForTab(title: String, url: String) {
        val normUrl = normalizeLookupUrl(url)
        if (normUrl.isEmpty()) return
        val kind = AmbientVaultManager.classifyCandidateUrl(normUrl) ?: return
        if (kind != VaultSourceKind.ARTICLE && kind != VaultSourceKind.PAPER) return
        if (cache.containsKey(normUrl)) {
            relatedHitsByUrl[normUrl] = cache[normUrl].orEmpty()
            return
        }
        if (!inFlight.add(normUrl)) return
        scope.launch {
            try {
                lookupRelated(title = title, url = normUrl)
            } finally {
                inFlight.remove(normUrl)
            }
        }
    }

    private fun parseHits(arr: JSONArray?): List<VaultRelatedHit> {
        if (arr == null || arr.length() == 0) return emptyList()
        val out = ArrayList<VaultRelatedHit>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val relPath = obj.optString("relativePath").trim()
            if (relPath.isEmpty()) continue
            out.add(
                VaultRelatedHit(
                    relativePath = relPath,
                    title = obj.optString("title").trim().ifBlank { relPath.substringAfterLast('/') },
                    kind = obj.optString("kind").trim().ifBlank { "note" },
                    excerpt = obj.optString("excerpt").trim(),
                    score = obj.optDouble("score", 0.0)
                )
            )
        }
        return out
    }
}
