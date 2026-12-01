package com.oms.browser

import android.test.ActivityInstrumentationTestCase2
import android.view.accessibility.AccessibilityNodeInfo
import com.oms.browser.ai.AiEndpointConfig
import com.oms.browser.ai.AiProviderKind
import com.oms.browser.tabs.BrowserTabItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.Closeable
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Runs the actual controller and installed WebView against an entirely local player and model. */
@Suppress("DEPRECATION")
class YoutubeSubtitleWebViewTest : ActivityInstrumentationTestCase2<MainActivity>(MainActivity::class.java) {
    private var priorAmbientCapture = false

    override fun setUp() {
        super.setUp()
        val settings = (activity.application as OmsBrowserApplication).runtime.settings
        priorAmbientCapture = settings.ambientCaptureEnabled
        settings.updateAmbientCaptureEnabled(false)
    }

    override fun tearDown() {
        try {
            (activity.application as OmsBrowserApplication).runtime.settings.updateAmbientCaptureEnabled(priorAmbientCapture)
        } finally {
            super.tearDown()
        }
    }

    private suspend fun until(description: String, ready: suspend () -> Boolean) {
        val passed = withTimeoutOrNull(20_000) {
            while (!ready()) delay(100)
            true
        } == true
        if (!passed) {
            val diagnostic = withContext(Dispatchers.Main) {
                val rt = (activity.application as OmsBrowserApplication).runtime
                val tab = rt.tabPool.activeTab
                val sub = rt.youtubeSubtitles
                val player = if (tab?.url?.contains("v=fixture") == true) rt.tabPool.evaluateJs(tab,
                    """[location.protocol,location.pathname,typeof window.__omsYoutubeSubtitles,
                       !!document.querySelector('video'),document.querySelector('video')?.currentTime,
                       document.querySelector('.oms-subtitle-source')?.textContent].join('|')""") else "no fixture"
                "enabled=${sub.isEnabled(tab)} status=${sub.status} source=${sub.original} player=$player"
            }
            fail("$description ($diagnostic)")
        }
    }

    private suspend fun clickLabel(label: String) = withContext(Dispatchers.IO) {
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (label in node.text?.toString().orEmpty().lines() || node.contentDescription?.toString() == label) return node
            for (i in 0 until node.childCount) node.getChild(i)?.let { find(it) }?.let { return it }
            return null
        }
        until("可点击的界面项 $label") {
            var node = instrumentation.uiAutomation.rootInActiveWindow?.let(::find)
            while (node != null && !node.isClickable) node = node.parent
            node?.isEnabled == true && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
    }

    private suspend fun load(
        runtime: BrowserRuntimeHub, tab: BrowserTabItem, videoId: String,
        tracks: Boolean = true, xml: String? = null
    ) {
        val url = "https://m.youtube.com/watch?v=$videoId"
        val available = if (tracks) "[track]" else "[]"
        val html = """
            <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'none'">
            <title>$videoId</title><style>#movie_player {position:relative;width:100%;height:220px} video {width:100%;height:100%}</style></head>
            <body><div id="movie_player" class="html5-video-player"><video class="html5-main-video" playsinline></video>
            <div class="ytp-caption-window-container"><span class="ytp-caption-segment"></span></div></div>
            <p>PRIVATE_PAGE_SENTINEL</p>
            <script>
              const player = document.getElementById('movie_player'), video = player.querySelector('video');
              let clock = 1;
              Object.defineProperty(video, 'currentTime', {get: () => clock});
              window.fixtureSeek = (t) => {
                video.dispatchEvent(new Event('seeking')); clock = t;
                video.dispatchEvent(new Event('timeupdate')); video.dispatchEvent(new Event('seeked'));
              };
              const track = {baseUrl:'https://m.youtube.com/api/timedtext?v=$videoId&lang=en',languageCode:'en',vssId:'.en',name:{simpleText:'English'}};
              window.ytInitialPlayerResponse = {
                videoDetails:{videoId:'$videoId'}, captions:{playerCaptionsTracklistRenderer:{captionTracks:$available}}
              };
              player.getPlayerResponse = () => window.ytInitialPlayerResponse;
              player.getVideoData = () => ({video_id:'$videoId'});
              player.getOption = () => null;
              window.fetch = async (input) => {
                const endpoint = new URL(input.url || input, location.href);
                if (endpoint.pathname !== '/api/timedtext') return new Response('', {status:404});
                const xml = ${xml?.let(JSONObject::quote) ?: "null"};
                if (xml) return new Response(xml, {headers:{'Content-Type':'text/xml'}});
                return new Response(JSON.stringify({events:[
                  {tStartMs:0,dDurationMs:2500,segs:[{utf8:'First $videoId'}]},
                  {tStartMs:850000,dDurationMs:4000,segs:[{utf8:'After seek'}]}
                ]}),{headers:{'Content-Type':'application/json'}});
              };
            </script></body></html>
        """.trimIndent()
        val pool = runtime.tabPool
        pool.ensureWebViewCreated(tab).loadDataWithBaseURL(url, html, "text/html", "UTF-8", url)
        until("本地播放器 $videoId 已载入") {
            tab.url == url && !tab.isLoading && pool.evaluateJs(tab, "document.title") == videoId
        }
    }

    private suspend fun overlay(runtime: BrowserRuntimeHub, tab: BrowserTabItem, line: String): String? =
        runtime.tabPool.evaluateJs(tab, """
            (() => { const box = document.querySelector('#oms-youtube-subtitles');
              if (!box || box.hidden || !box.getClientRects().length) return '';
              return box.querySelector('.oms-subtitle-$line')?.textContent || '';
            })()
        """.trimIndent())

    fun testConsentDisplaysBilingualCuesAndFollowsSeek() {
        val runtime = (activity.application as OmsBrowserApplication).runtime
        withModelAndTab(runtime) { model, tab ->
            val pool = runtime.tabPool
            load(runtime, tab, "fixtureAAA1")
            clickLabel("青简伴读与待审沉淀箱")
            clickLabel("双语字幕")
            assertFalse(runtime.youtubeSubtitles.isEnabled(tab))
            assertTrue(model.payloads.isEmpty())
            clickLabel("开启翻译")
            until("首条双语字幕") {
                overlay(runtime, tab, "source") == "First fixtureAAA1" &&
                    overlay(runtime, tab, "translation") == "译 First fixtureAAA1"
            }
            pool.evaluateJs(tab, "window.fixtureSeek(10)")
            until("无字幕区间清除旧字幕") { overlay(runtime, tab, "source").isNullOrEmpty() }
            pool.evaluateJs(tab, "window.fixtureSeek(851)")
            until("拖至 14 分钟后显示对应双语字幕") {
                overlay(runtime, tab, "source") == "After seek" &&
                    overlay(runtime, tab, "translation") == "译 After seek"
            }
            assertTrue(model.payloads.isNotEmpty())
            assertTrue(model.payloads.none { "PRIVATE_PAGE_SENTINEL" in it || "api/timedtext" in it })
        }
    }

    fun testModelFailureKeepsOriginalAndRequiresExplicitRetry() {
        val runtime = (activity.application as OmsBrowserApplication).runtime
        withModelAndTab(runtime) { model, tab ->
            load(runtime, tab, "fixtureERR1")
            model.omitTranslations = true
            runtime.youtubeSubtitles.start(tab, model.config)
            until("空翻译响应显示重试入口") { runtime.youtubeSubtitles.canRetry }
            assertEquals("First fixtureERR1", overlay(runtime, tab, "source"))
            val count = model.payloads.size
            delay(650)
            assertEquals(count, model.payloads.size)
            model.omitTranslations = false
            runtime.youtubeSubtitles.retry()
            until("重试后同一句显示译文") { overlay(runtime, tab, "translation") == "译 First fixtureERR1" }
            val pool = runtime.tabPool
            pool.fullscreenCustomView = android.widget.FrameLayout(activity)
            try {
                until("全屏状态仍保留当前句且网页浮层隐藏") {
                    runtime.youtubeSubtitles.translation == "译 First fixtureERR1" && overlay(runtime, tab, "source").isNullOrEmpty()
                }
            } finally {
                pool.fullscreenCustomView = null
            }
            until("退出全屏恢复网页字幕") { overlay(runtime, tab, "translation") == "译 First fixtureERR1" }
            runtime.youtubeSubtitles.stop()
            pool.evaluateJs(tab, "window.fixtureSeek(851)")
            val stoppedCount = model.payloads.size
            delay(650)
            assertEquals(stoppedCount, model.payloads.size)
            assertTrue(overlay(runtime, tab, "source").isNullOrEmpty())
        }
    }

    fun testSeekPrioritizesNewCueWhileOldModelRequestIsDelayed() {
        val runtime = (activity.application as OmsBrowserApplication).runtime
        withModelAndTab(runtime, holdText = "First fixtureSKP1") { model, tab ->
            load(runtime, tab, "fixtureSKP1")
            runtime.youtubeSubtitles.start(tab, model.config)
            until("第一句请求在途") { model.held.count == 0L }
            runtime.tabPool.evaluateJs(tab, "window.fixtureSeek(851)")
            until("拖动后新位置先获得翻译") { overlay(runtime, tab, "translation") == "译 After seek" }
            model.release.countDown()
            until("旧请求结束") { model.finished.count == 0L }
            assertEquals("译 After seek", overlay(runtime, tab, "translation"))
        }
    }

    fun testLateTranslationCannotWriteIntoNextVideo() {
        val runtime = (activity.application as OmsBrowserApplication).runtime
        withModelAndTab(runtime, holdText = "First fixtureOLD1") { model, tab ->
            val pool = runtime.tabPool
            load(runtime, tab, "fixtureOLD1")
            runtime.youtubeSubtitles.start(tab, model.config)
            until("旧视频的翻译请求抵达本地端点") { model.held.count == 0L }
            load(runtime, tab, "fixtureNEW1")
            runtime.youtubeSubtitles.start(tab, null)
            until("第二个视频显示自己的原文") { overlay(runtime, tab, "source") == "First fixtureNEW1" }
            model.release.countDown()
            until("旧请求已结束") { model.finished.count == 0L }
            pool.evaluateJs(tab, "window.fixtureSeek(851)")
            until("新视频继续处理播放进度") { overlay(runtime, tab, "source") == "After seek" }
            pool.evaluateJs(tab, "window.fixtureSeek(1)")
            until("返回新视频首句") { overlay(runtime, tab, "source") == "First fixtureNEW1" }
            assertTrue(overlay(runtime, tab, "translation").isNullOrEmpty())
            assertTrue(model.payloads.none { "fixtureNEW1" in it })
        }
    }

    fun testNativeCaptionsFallbackFollowsVisibleTextWithoutModel() {
        val runtime = (activity.application as OmsBrowserApplication).runtime
        runBlocking(Dispatchers.Main) {
            val pool = runtime.tabPool
            val tab = pool.openHumanTab("")
            try {
                load(runtime, tab, "fixtureDOM1", tracks = false)
                runtime.youtubeSubtitles.start(tab, null)
                val caption = "document.querySelector('.ytp-caption-segment').textContent"
                pool.evaluateJs(tab, "$caption='Live one'")
                until("显示 YouTube 当前原生 CC") { overlay(runtime, tab, "source") == "Live one" }
                pool.evaluateJs(tab, "$caption='Live two'")
                until("更新原生 CC") { overlay(runtime, tab, "source") == "Live two" }
                assertTrue(overlay(runtime, tab, "translation").isNullOrEmpty())
                pool.evaluateJs(tab, "$caption=''")
                until("清空后的 CC 不残留") { overlay(runtime, tab, "source").isNullOrEmpty() }
                runtime.youtubeSubtitles.stop()
                assertFalse(runtime.youtubeSubtitles.isEnabled(tab))
            } finally {
                runtime.youtubeSubtitles.stop()
                pool.closeTab(tab.tabId)
            }
        }
    }

    fun testWebViewParsesXmlAndSrv3UsingTheirOwnTimeUnits() {
        val runtime = (activity.application as OmsBrowserApplication).runtime
        runBlocking(Dispatchers.Main) {
            val pool = runtime.tabPool
            val tab = pool.openHumanTab("")
            try {
                val formats = mapOf(
                    "fixtureXML1" to "<transcript><text start='4' dur='1.5'>XML &amp; CC</text></transcript>",
                    "fixtureSRV3" to "<timedtext><body><p t='4000' d='1500'><s>srv3 </s><s>CC</s></p></body></timedtext>"
                )
                for ((videoId, xml) in formats) {
                    load(runtime, tab, videoId, xml = xml)
                    runtime.youtubeSubtitles.start(tab, null)
                    pool.evaluateJs(tab, "window.fixtureSeek(4.5)")
                    val expected = if (videoId == "fixtureXML1") "XML & CC" else "srv3 CC"
                    until("解析 $videoId 的时间和内容") { overlay(runtime, tab, "source") == expected }
                    pool.evaluateJs(tab, "window.fixtureSeek(5.5)")
                    until("结束时间不再显示 $videoId") { overlay(runtime, tab, "source").isNullOrEmpty() }
                    runtime.youtubeSubtitles.stop()
                }
            } finally {
                runtime.youtubeSubtitles.stop()
                pool.closeTab(tab.tabId)
            }
        }
    }

    private fun withModelAndTab(
        runtime: BrowserRuntimeHub, holdText: String? = null,
        check: suspend (FixtureModel, BrowserTabItem) -> Unit
    ) {
        FixtureModel(holdText).use { model ->
            val before = runtime.aiClient.loadConfig()
            runtime.aiClient.saveConfig(model.config)
            try {
                runBlocking(Dispatchers.Main) {
                    val tab = runtime.tabPool.openHumanTab("")
                    try {
                        check(model, tab)
                    } finally {
                        runtime.youtubeSubtitles.stop()
                        runtime.tabPool.closeTab(tab.tabId)
                    }
                }
            } finally {
                runtime.aiClient.saveConfig(before)
            }
        }
    }

    private class FixtureModel(private val holdText: String?) : Closeable {
        private val server = ServerSocket().apply { bind(InetSocketAddress("127.0.0.1", 0)) }
        val config = AiEndpointConfig(AiProviderKind.OPENAI_COMPAT, "fixture-only", "http://127.0.0.1:${server.localPort}/v1", "fixture-model")
        val payloads = CopyOnWriteArrayList<String>()
        @Volatile var omitTranslations = false
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        private val listener = thread(isDaemon = true, name = "caption-test-model") {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    thread(isDaemon = true) { socket.use(::respond) }
                }
            } catch (e: SocketException) {
                if (!server.isClosed) throw e
            }
        }

        private fun respond(socket: Socket) {
            val input = DataInputStream(socket.getInputStream().buffered())
            val headers = generateSequence { input.readLine()?.takeIf(String::isNotEmpty) }.toList()
            val length = headers.first { it.startsWith("Content-Length:", ignoreCase = true) }.substringAfter(':').trim().toInt()
            val bytes = ByteArray(length)
            input.readFully(bytes)
            val prompt = JSONObject(bytes.toString(Charsets.UTF_8)).getJSONArray("messages").getJSONObject(1).getString("content")
            payloads.add(prompt)
            val blocks = JSONObject(prompt).getJSONArray("blocks")
            val translations = JSONObject()
            for (i in 0 until blocks.length()) {
                if (omitTranslations) break
                val item = blocks.getJSONObject(i)
                translations.put(item.getString("anchorId"), "译 ${item.getString("text")}")
            }
            val delayed = holdText != null && holdText in prompt
            if (delayed) {
                held.countDown()
                release.await(30, TimeUnit.SECONDS)
            }
            try {
                val content = JSONObject.quote(JSONObject().put("translations", translations).toString())
                val body = """{"choices":[{"message":{"content":$content}}]}""".toByteArray()
                socket.getOutputStream().apply {
                    write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    write(body)
                    flush()
                }
            } catch (e: SocketException) {
                if (!delayed) throw e // The old video's HTTP call may already have been cancelled.
            } finally {
                if (delayed) finished.countDown()
            }
        }

        override fun close() {
            release.countDown()
            server.close()
            listener.join(1000)
        }
    }
}
