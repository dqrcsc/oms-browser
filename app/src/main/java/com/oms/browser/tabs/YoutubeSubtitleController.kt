package com.oms.browser.tabs

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.oms.browser.ai.AiEndpointConfig
import com.oms.browser.ai.BrowserAiClient
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** One explicit grant for one visible watch document and its selected model. Called on Main. */
class YoutubeSubtitleController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val pool: BrowserTabPool,
    private val client: BrowserAiClient
) {
    private class Session(val tab: BrowserTabItem, val video: String, val config: AiEndpointConfig?) {
        val id = JSONObject.quote(UUID.randomUUID().toString())
        val document = tab.documentId
        var track = ""
        var seekSerial = 0
        var poll: Job? = null
        var signal: CancellationSignal? = null
        var request: Job? = null
        fun cancelRequest() {
            signal?.cancel()
            signal = null
            request?.cancel()
            request = null
        }
    }

    private data class PausedSession(
        val tabId: String,
        val document: String,
        val video: String,
        val config: AiEndpointConfig?
    )

    private var session by mutableStateOf<Session?>(null)
    private var pausedSession: PausedSession? = null
    var original by mutableStateOf("")
        private set
    var translation by mutableStateOf("")
        private set
    var status by mutableStateOf("")
        private set
    var canRetry by mutableStateOf(false)
        private set

    private val script by lazy { context.assets.open("youtube-subtitles.js").bufferedReader().use { it.readText() } }
    private val videoId = Regex("[a-zA-Z0-9_-]{11}")

    private fun video(url: String?): String? {
        val uri = url?.let(Uri::parse) ?: return null
        if (uri.scheme != "https" || uri.encodedAuthority !in setOf("m.youtube.com", "www.youtube.com", "youtube.com") ||
            uri.encodedPath != "/watch") return null
        return uri.getQueryParameters("v").singleOrNull()?.takeIf(videoId::matches)
    }

    fun supports(tab: BrowserTabItem?) = tab?.plane == TabPlane.HUMAN && video(tab.url) != null
    fun isEnabled(tab: BrowserTabItem?) = tab != null && session?.tab === tab
    private fun current(s: Session) = session === s && pool.activeTab === s.tab &&
        s.tab.documentId == s.document && video(s.tab.url) == s.video && video(s.tab.webView?.url) == s.video

    fun start(tab: BrowserTabItem, config: AiEndpointConfig?) {
        val source = video(tab.url) ?: return
        if (!supports(tab) || pool.activeTab !== tab || video(tab.webView?.url) != source) return
        pausedSession = null
        stop()
        val s = Session(tab, source, config?.takeIf { it.isLiveModelConfigured })
        session = s
        status = "正在读取字幕"
        s.poll = scope.launch {
            try {
                val asset = withContext(Dispatchers.IO) { script }
                if (!current(s)) return@launch
                val guard = "location.protocol === 'https:' && ['m.youtube.com','www.youtube.com','youtube.com'].includes(location.host) && location.pathname === '/watch' && new URL(location.href).searchParams.get('v') === '${s.video}'"
                val installed = pool.evaluateJs(tab, "(function(){ if (!($guard)) return false;\n$asset\nreturn window.__omsYoutubeSubtitles.start(${s.id}, '${s.video}'); })()")
                if (installed != "true") return@launch
                while (current(s)) {
                    val raw = pool.evaluateJs(tab, "window.__omsYoutubeSubtitles && window.__omsYoutubeSubtitles.poll(${s.id}, ${pool.fullscreenCustomView != null})")
                    if (!current(s)) break
                    val state = JSONObject(raw)
                    if (state.optString("videoId") != s.video || state.optString("status") == "ended") break
                    update(s, state)
                    delay(220)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Navigation can destroy the WebView between two evaluations.
            } finally {
                if (session === s) stop()
            }
        }
    }

    private fun update(s: Session, state: JSONObject) {
        val track = state.optString("trackKey")
        if (track != s.track) {
            s.cancelRequest()
            canRetry = false
            s.track = track
        }
        val seekSerial = state.optInt("seekSerial", s.seekSerial)
        if (s.seekSerial != seekSerial) {
            s.cancelRequest()
            s.seekSerial = seekSerial
        }
        original = state.optString("text").take(2000)
        translation = state.optString("translation").take(3000)
        if (canRetry) return
        status = when {
            state.optString("status") == "none" -> "暂无可读字幕，可尝试打开播放器 CC"
            state.optString("status") == "waiting" -> "正在等待播放器字幕"
            state.optString("languageCode").substringBefore('-').equals("zh", true) -> "当前为中文字幕"
            s.config == null -> "只看原文"
            state.optString("status") == "live" -> "跟随当前字幕"
            else -> "双语字幕已开启"
        }
        if (s.config == null || track.isEmpty() || s.request?.isActive == true) return
        val batch = state.optJSONArray("batch") ?: return
        val blocks = mutableMapOf<String, String>()
        for (index in 0 until minOf(batch.length(), 10)) {
            val cue = batch.optJSONObject(index) ?: continue
            val id = cue.optString("id")
            val text = cue.optString("text").take(2000)
            if (id.length in 1..128 && text.isNotBlank()) blocks[id] = text
        }
        if (blocks.isEmpty()) return
        val signal = CancellationSignal()
        s.signal = signal
        s.request = scope.launch {
            try {
                val translated = withContext(Dispatchers.IO) {
                    client.translateBlocksBlocking(blocks.toList(), signal = signal, config = s.config, subtitleMode = true)
                }
                if (!current(s) || s.track != track || signal.isCanceled) return@launch
                val apply = "window.__omsYoutubeSubtitles && window.__omsYoutubeSubtitles.apply(${s.id}, ${JSONObject.quote(track)}, ${JSONObject(translated)})"
                pool.evaluateJs(s.tab, apply)
                if (translated.keys != blocks.keys && current(s) && s.track == track) markError()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (current(s) && s.track == track && !signal.isCanceled) markError()
            } finally {
                if (s.signal === signal) s.signal = null
            }
        }
    }

    private fun markError() {
        canRetry = true
        status = "字幕翻译失败，可重试。原文仍随播放显示"
    }

    fun retry() {
        if (canRetry) canRetry = false
    }

    fun pauseForBackground() {
        val s = session ?: return
        if (!current(s)) {
            stop()
            return
        }
        pausedSession = PausedSession(s.tab.tabId, s.document, s.video, s.config)
        stopInternal(clearPaused = false)
    }

    fun resumeFromBackground(): Boolean {
        val paused = pausedSession ?: return false
        pausedSession = null
        val tab = pool.activeTab ?: return false
        if (tab.tabId != paused.tabId || tab.documentId != paused.document) return false
        if (video(tab.url) != paused.video || video(tab.webView?.url) != paused.video) return false
        start(tab, paused.config)
        return isEnabled(tab)
    }

    fun stopFor(tabId: String) {
        if (pausedSession?.tabId == tabId) pausedSession = null
        if (session?.tab?.tabId == tabId) stopInternal(clearPaused = true)
    }

    fun stop() {
        stopInternal(clearPaused = true)
    }

    private fun stopInternal(clearPaused: Boolean) {
        if (clearPaused) pausedSession = null
        val s = session ?: return
        session = null
        s.poll?.cancel()
        s.cancelRequest()
        s.tab.webView?.evaluateJavascript("window.__omsYoutubeSubtitles && window.__omsYoutubeSubtitles.stop(${s.id})", null)
        original = ""
        translation = ""
        status = ""
        canRetry = false
    }
}
