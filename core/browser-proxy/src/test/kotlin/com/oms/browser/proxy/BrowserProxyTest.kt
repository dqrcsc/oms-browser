package com.oms.browser.proxy

import com.oms.core.proxy.ProxyNode
import com.oms.core.proxy.ProxyTunnelConnector
import com.oms.core.proxy.SmartRegionRouter
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class BrowserProxyTest {

    private class LoopbackHttpFixture(val label: String) : AutoCloseable {
        val server = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        val port: Int = server.localPort
        val hitTraces = CopyOnWriteArrayList<String>()
        val activeServerSideSockets = CopyOnWriteArrayList<Socket>()
        val enabled = AtomicBoolean(true)

        init {
            Thread({
                while (!server.isClosed) {
                    val s = try {
                        server.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    if (!enabled.get()) {
                        runCatching { s.close() }
                        continue
                    }
                    activeServerSideSockets.add(s)
                    Thread({ handleKeepAliveHttp(s) }, "fixture-$label").apply { isDaemon = true }.start()
                }
            }, "accept-$label").apply { isDaemon = true }.start()
        }

        private fun handleKeepAliveHttp(sock: Socket) {
            try {
                sock.soTimeout = 10_000
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.ISO_8859_1))
                val out = sock.getOutputStream()
                while (!sock.isClosed) {
                    val reqLine = reader.readLine() ?: break
                    if (reqLine.isEmpty()) continue
                    var hostHdr = ""
                    var wantClose = false
                    while (true) {
                        val h = reader.readLine() ?: break
                        if (h.isEmpty()) break
                        if (h.startsWith("Host:", ignoreCase = true)) {
                            hostHdr = h.substringAfter(':').trim()
                        } else if (h.startsWith("Connection:", ignoreCase = true) && h.contains("close", ignoreCase = true)) {
                            wantClose = true
                        }
                    }
                    val path = reqLine.split(' ').getOrNull(1).orEmpty()
                    hitTraces.add("$hostHdr$path")
                    val connHeader = if (wantClose) "close" else "keep-alive"
                    if (path.startsWith("/redirect-to-direct")) {
                        val target = path.substringAfter("?u=")
                        val hdr = "HTTP/1.1 302 Found\r\nLocation: $target\r\nContent-Length: 0\r\nConnection: $connHeader\r\n\r\n"
                        out.write(hdr.toByteArray(Charsets.US_ASCII))
                        out.flush()
                    } else {
                        val body = "$label:$path".toByteArray(Charsets.UTF_8)
                        val hdr = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: ${body.size}\r\nConnection: $connHeader\r\n\r\n"
                        out.write(hdr.toByteArray(Charsets.US_ASCII))
                        out.write(body)
                        out.flush()
                    }
                    if (wantClose) break
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { sock.close() }
            }
        }

        override fun close() {
            activeServerSideSockets.forEach { runCatching { it.close() } }
            runCatching { server.close() }
        }
    }

    private lateinit var originA: LoopbackHttpFixture
    private lateinit var originB: LoopbackHttpFixture

    @Before
    fun setUp() {
        originA = LoopbackHttpFixture("ORIGIN_A")
        originB = LoopbackHttpFixture("ORIGIN_B")
    }

    @After
    fun tearDown() {
        originA.close()
        originB.close()
    }

    @Test
    fun `youtube media follows existing domain preset without overriding explicit routes`() {
        val engine = StrictHostRuleEngine()
        val media = listOf("i.ytimg.com", "i9.ytimg.com", "rr2---sn-a5.googlevideo.com.",
            "GOOGLEVIDEO.COM", "yt3.ggpht.com", "yt3.googleusercontent.com", "youtubei.googleapis.com")
        media.forEach { assertEquals(RouteAction.DIRECT, engine.decide(it).action) }
        engine.loadSerializedRules("SUFFIX|youtube.com|STRICT_PROXY|1|existing preset")
        media.forEach {
            val decision = engine.decide(it)
            assertEquals(it, RouteAction.STRICT_PROXY, decision.action)
            assertEquals(RuleSource.YOUTUBE_MEDIA, decision.source)
        }
        listOf("badytimg.com", "googlevideo.com.example.org", "notgooglevideo.com",
            "photos.googleusercontent.com", "other.ggpht.com", "other.googleapis.com").forEach {
            assertEquals(it, RouteAction.DIRECT, engine.decide(it).action)
        }
        assertEquals(1, engine.listUserRules().size)
        engine.upsertUserRule("i.ytimg.com", false, RouteAction.DIRECT)
        engine.updateSubscriptionRules(listOf("DOMAIN-SUFFIX,googlevideo.com,DIRECT"))
        engine.subscriptionRulesEnabled = true
        assertEquals(RuleSource.USER_EXACT, engine.decide("i.ytimg.com").source)
        assertEquals(RouteAction.DIRECT, engine.decide("i.ytimg.com").action)
        assertEquals(RouteAction.DIRECT, engine.decide("rr2.googlevideo.com").action)
        engine.removeUserRule("youtube.com")
        engine.upsertUserRule("youtube.com", false, RouteAction.STRICT_PROXY)
        assertEquals(RouteAction.DIRECT, engine.decide("i9.ytimg.com").action)
    }

    @Test
    fun `youtube thumbnail and range requests never fall back to direct when a node is unavailable`() {
        val engine = StrictHostRuleEngine().apply { upsertUserRule("youtube.com") }
        val direct = AtomicInteger()
        val router = SmartRegionRouter(initialNodes = emptyList())
        BrowserStrictProxyGateway(router = router, ruleEngine = engine,
            directTunnelFactory = { _, _, _, _ -> direct.incrementAndGet(); error("Unexpected direct request") },
            nodeTunnelFactory = { _, _, _, init, _, timeout ->
                ProxyTunnelConnector.openDirectTunnel("127.0.0.1", originB.port, init, timeout)
            }
        ).use { gateway ->
            gateway.start(0)
            val client = gateway.createAuthenticatedGatewayClient()
            val requests = listOf(
                Request.Builder().url("http://i.ytimg.com/vi/example/hqdefault.jpg").build(),
                Request.Builder().url("http://rr1.googlevideo.com/videoplayback").header("Range", "bytes=0-99").build()
            )
            requests.forEach { request ->
                client.newCall(request).execute().use { assertFalse(it.isSuccessful) }
                assertEquals(ConnectionStage.NO_AVAILABLE_NODES, gateway.diagnostics.latestForHost(request.url.host)?.stage)
            }
            router.updateNodes(listOf(ProxyNode("fixture", "http", "127.0.0.1", originB.port)))
            requests.forEach { request ->
                client.newCall(request).execute().use { assertTrue(it.isSuccessful) }
                assertEquals(RouteAction.STRICT_PROXY, gateway.diagnostics.latestForHost(request.url.host)?.action)
            }
            assertEquals(2, originB.hitTraces.size)
            assertEquals(0, direct.get())
        }
    }

    @Test
    fun `strict host rule engine respects label boundaries, defaults to direct, and isolates subscription rules`() {
        val engine = StrictHostRuleEngine()
        engine.upsertUserRule("example.org", includeSubdomains = true, action = RouteAction.STRICT_PROXY)
        engine.upsertUserRule("direct.example.org", includeSubdomains = false, action = RouteAction.DIRECT)
        engine.updateSubscriptionRules(listOf("DOMAIN-SUFFIX,openai.com,PROXY"))

        // Subscription rules disabled by default when only importing nodes
        assertEquals(RouteAction.DIRECT, engine.decide("api.openai.com").action)
        assertEquals(RuleSource.DEFAULT_DIRECT, engine.decide("www.stats.gov.cn").source)

        // Root + subdomains match, neighbor lookalike domain does NOT match
        assertEquals(RouteAction.STRICT_PROXY, engine.decide("example.org").action)
        assertEquals(RouteAction.STRICT_PROXY, engine.decide("DOCS.example.org.").action)
        assertEquals(RouteAction.DIRECT, engine.decide("badexample.org").action)

        // Exact exception overrides suffix rule
        assertEquals(RouteAction.DIRECT, engine.decide("direct.example.org").action)
        assertEquals(RuleSource.USER_EXACT, engine.decide("direct.example.org").source)

        // IP literals never infer domain suffix rules, private network protected
        assertEquals(RouteAction.DIRECT, engine.decide("93.184.216.34").action)
        assertEquals(RouteAction.BLOCK_CONFLICT, StrictHostRuleEngine().apply {
            upsertUserRule("127.0.0.1", includeSubdomains = false, action = RouteAction.STRICT_PROXY)
        }.decide("127.0.0.1").action)

        // Enabling subscription rules explicitly activates them
        engine.subscriptionRulesEnabled = true
        assertEquals(RouteAction.STRICT_PROXY, engine.decide("api.openai.com").action)

        // Serialization round-trip
        val copy = StrictHostRuleEngine()
        copy.loadSerializedRules(engine.serializeRules())
        assertEquals(RouteAction.STRICT_PROXY, copy.decide("sub.example.org").action)
        assertEquals(RouteAction.DIRECT, copy.decide("direct.example.org").action)
    }

    @Test
    fun `sanitizeNodeForBrowser always disables skipCertVerify`() {
        val unsafeNode = ProxyNode(
            name = "HK-Unsafe",
            protocol = "trojan",
            server = "node.example.com",
            port = 443,
            password = "secret",
            skipCertVerify = true
        )
        val safe = BrowserStrictProxyGateway.sanitizeNodeForBrowser(unsafeNode)
        assertFalse(safe.skipCertVerify)
    }

    @Test
    fun `P1-6 unauthenticated local caller is rejected with 407 and zero upstream forwarding`() {
        val upstreamCalls = AtomicInteger(0)
        val node1 = ProxyNode(name = "SG-Primary", protocol = "http", server = "127.0.0.1", port = 19999)
        val router = SmartRegionRouter(initialNodes = listOf(node1))
        val rules = StrictHostRuleEngine(allowLoopbackStrictProxyForLab = true).apply {
            upsertUserRule("protected.test", includeSubdomains = true, action = RouteAction.STRICT_PROXY)
        }

        BrowserStrictProxyGateway(
            router = router,
            ruleEngine = rules,
            nodeTunnelFactory = { _, _, _, init, _, timeout ->
                upstreamCalls.incrementAndGet()
                ProxyTunnelConnector.openDirectTunnel("127.0.0.1", originB.port, init, timeout)
            }
        ).use { gw ->
            val port = gw.start(0)
            // 1. Unauthenticated attacker app on same phone
            val unauthClient = OkHttpClient.Builder()
                .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port)))
                .build()
            unauthClient.newCall(Request.Builder().url("http://protected.test:${originB.port}/secret").build()).execute().use { resp ->
                assertEquals(407, resp.code)
            }
            assertEquals(0, upstreamCalls.get())
            assertTrue(originB.hitTraces.isEmpty())
            assertEquals(ConnectionStage.AUTH_REJECTED_407, gw.diagnostics.recentSnapshot().last().stage)

            // 2. Legitimate authenticated browser client
            val authClient = gw.createAuthenticatedGatewayClient()
            authClient.newCall(Request.Builder().url("http://protected.test:${originB.port}/ok-1").build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("ORIGIN_B:/ok-1", resp.body?.string())
            }
            assertEquals(1, upstreamCalls.get())
        }
    }

    @Test
    fun `P1-2 and P1-3 failover to backup node and Fail-Closed with ZERO direct leak when all nodes fail`() {
        val primaryAlive = AtomicBoolean(true)
        val backupAlive = AtomicBoolean(true)
        val primaryHits = AtomicInteger(0)
        val backupHits = AtomicInteger(0)

        val primaryNode = ProxyNode(name = "US-Primary", protocol = "ss", server = "10.0.0.1", port = 8388)
        val backupNode = ProxyNode(name = "JP-Backup", protocol = "ss", server = "10.0.0.2", port = 8388)
        val router = SmartRegionRouter(initialNodes = listOf(primaryNode, backupNode), connectTimeoutMs = 1500)
        val rules = StrictHostRuleEngine(allowLoopbackStrictProxyForLab = true).apply {
            upsertUserRule("b.protected.test", includeSubdomains = false, action = RouteAction.STRICT_PROXY)
        }

        BrowserStrictProxyGateway(
            router = router,
            ruleEngine = rules,
            nodeTunnelFactory = { node, _, _, init, _, timeout ->
                if (node.name == "US-Primary") {
                    if (!primaryAlive.get()) throw java.net.ConnectException("Primary down")
                    primaryHits.incrementAndGet()
                } else {
                    if (!backupAlive.get()) throw java.net.ConnectException("Backup down")
                    backupHits.incrementAndGet()
                }
                ProxyTunnelConnector.openDirectTunnel("127.0.0.1", originB.port, init, timeout)
            },
            directTunnelFactory = { _, port, init, timeout ->
                ProxyTunnelConnector.openDirectTunnel("127.0.0.1", port, init, timeout)
            }
        ).use { gw ->
            val client = gw.createAuthenticatedGatewayClient()

            // Step 1: Primary down -> automatically fails over to JP-Backup
            primaryAlive.set(false)
            client.newCall(Request.Builder().url("http://b.protected.test:${originB.port}/step1").build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("ORIGIN_B:/step1", resp.body?.string())
            }
            assertEquals(1, backupHits.get())
            assertEquals("JP-Backup", gw.diagnostics.latestForHost("b.protected.test")?.selectedNodeAlias)

            // Step 2: ALL nodes down -> B MUST fail closed (0 hits on originB!), while direct A still works!
            backupAlive.set(false)
            val hitsBeforeAllDown = originB.hitTraces.size
            client.newCall(Request.Builder().url("http://b.protected.test:${originB.port}/must-not-leak").build()).execute().use { resp ->
                assertEquals(502, resp.code)
            }
            assertEquals("Zero direct fallback requests may reach Origin B!", hitsBeforeAllDown, originB.hitTraces.size)
            val diag = gw.diagnostics.latestForHost("b.protected.test")
            assertNotNull(diag)
            assertEquals(ConnectionStage.UPSTREAM_HANDSHAKE_FAILED, diag!!.stage)

            // Meanwhile ordinary direct site A remains reachable through healthy gateway
            client.newCall(Request.Builder().url("http://a.direct.test:${originA.port}/direct-ok").build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("ORIGIN_A:/direct-ok", resp.body?.string())
            }

            // Step 3: Restore backup node -> B recovers via proxy
            backupAlive.set(true)
            router.markSuccess(backupNode, 45.0)
            client.newCall(Request.Builder().url("http://b.protected.test:${originB.port}/recovered").build()).execute().use { resp ->
                assertEquals(200, resp.code)
            }
            assertTrue(originB.hitTraces.any { it.endsWith("/recovered") })
        }
    }

    @Test
    fun `P1-4 tightening live host from DIRECT to STRICT_PROXY severs pooled direct socket immediately without killing process`() {
        assertDirectTunnelEvicted("live.example.test", "live.example.test")
    }

    @Test
    fun `tightening youtube closes existing direct video tunnels`() {
        assertDirectTunnelEvicted("rr1.googlevideo.com", "youtube.com")
    }

    private fun assertDirectTunnelEvicted(host: String, rule: String) {
        val proxyNodeHits = AtomicInteger(0)
        val node = ProxyNode(name = "SG-Fast", protocol = "trojan", server = "10.0.0.9", port = 443)
        val router = SmartRegionRouter(initialNodes = listOf(node))
        val rules = StrictHostRuleEngine(allowLoopbackStrictProxyForLab = true)

        BrowserStrictProxyGateway(
            router = router,
            ruleEngine = rules,
            nodeTunnelFactory = { _, _, port, init, _, timeout ->
                proxyNodeHits.incrementAndGet()
                ProxyTunnelConnector.openDirectTunnel("127.0.0.1", port, init, timeout)
            },
            directTunnelFactory = { _, port, init, timeout ->
                ProxyTunnelConnector.openDirectTunnel("127.0.0.1", port, init, timeout)
            }
        ).use { gw ->
            val port = gw.start(0)
            // Keep-alive HTTP CONNECT tunnel over loopback gateway (simulating Chromium WebView socket pool)
            val rawClient = Socket("127.0.0.1", port)
            rawClient.soTimeout = 3000
            val authHdr = okhttp3.Credentials.basic(gw.authUser, gw.authSecret)
            rawClient.getOutputStream().write(
                (
                    "CONNECT $host:${originA.port} HTTP/1.1\r\n" +
                        "Host: $host:${originA.port}\r\n" +
                        "Proxy-Authorization: $authHdr\r\n\r\n"
                    ).toByteArray(Charsets.US_ASCII)
            )
            val reader = BufferedReader(InputStreamReader(rawClient.getInputStream(), Charsets.ISO_8859_1))
            val connectLine = reader.readLine()
            assertTrue(connectLine.contains("200"))
            while (reader.readLine().isNotEmpty()) { /* drain headers */ }

            // Send first HTTP request inside the CONNECT tunnel -> goes DIRECT
            rawClient.getOutputStream().write(
                "GET /before-tighten HTTP/1.1\r\nHost: $host\r\n\r\n".toByteArray(Charsets.US_ASCII)
            )
            assertTrue(reader.readLine().contains("200"))
            var contentLen = 0
            while (true) {
                val hdrLine = reader.readLine()
                if (hdrLine.isNullOrEmpty()) break
                if (hdrLine.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLen = hdrLine.substringAfter(':').trim().toInt()
                }
            }
            val bodyChars = CharArray(contentLen)
            var readTotal = 0
            while (readTotal < contentLen) {
                val r = reader.read(bodyChars, readTotal, contentLen - readTotal)
                if (r < 0) break
                readTotal += r
            }
            assertEquals("ORIGIN_A:/before-tighten", String(bodyChars))
            assertEquals(0, proxyNodeHits.get())
            assertEquals(1, gw.activeConnectionCount(host))

            // Tighten the site to STRICT_PROXY -> must evict & close the live direct socket immediately!
            gw.tightenHostToStrictProxy(rule, includeSubdomains = true)

            // Old pooled tunnel socket must no longer carry traffic!
            val afterDead = try {
                rawClient.getOutputStream().write("GET /stale HTTP/1.1\r\nHost: $host\r\n\r\n".toByteArray(Charsets.US_ASCII))
                rawClient.getOutputStream().flush()
                reader.readLine()
            } catch (_: Throwable) {
                null
            }
            assertEquals("Stale direct socket must be closed immediately", null, afterDead)
            assertFalse("Origin A must never receive /stale on evicted direct socket", originA.hitTraces.any { it.contains("/stale") })
            rawClient.close()

            // Subsequent request via gateway routes strictly through SG-Fast node!
            val httpClient = gw.createAuthenticatedGatewayClient()
            httpClient.newCall(Request.Builder().url("http://$host:${originA.port}/after-tighten").build()).execute().use { resp ->
                assertEquals(200, resp.code)
            }
            assertEquals(1, proxyNodeHits.get())
        }
    }

    @Test
    fun `controlled downloader re-evaluates rules across 302 redirect hops and blocks unsafe scheme handoff`() {
        val proxyHits = AtomicInteger(0)
        val node = ProxyNode(name = "TW-Node", protocol = "ss", server = "10.0.0.5", port = 8388)
        val router = SmartRegionRouter(initialNodes = listOf(node))
        val rules = StrictHostRuleEngine(allowLoopbackStrictProxyForLab = true).apply {
            upsertUserRule("b.protected.test", includeSubdomains = false, action = RouteAction.STRICT_PROXY)
        }

        BrowserStrictProxyGateway(
            router = router,
            ruleEngine = rules,
            nodeTunnelFactory = { _, _, port, init, _, timeout ->
                proxyHits.incrementAndGet()
                ProxyTunnelConnector.openDirectTunnel("127.0.0.1", port, init, timeout)
            },
            directTunnelFactory = { _, port, init, timeout ->
                ProxyTunnelConnector.openDirectTunnel("127.0.0.1", port, init, timeout)
            }
        ).use { gw ->
            val redirectTarget = "http://a.direct.test:${originA.port}/file.pdf"
            val startUrl = "http://b.protected.test:${originB.port}/redirect-to-direct?u=$redirectTarget"
            val progress = mutableListOf<Pair<Int, Long>>()
            val dl = gw.executeControlledDownload(startUrl, onProgress = { size, total -> progress.add(size to total) })
            assertEquals(dl.bytes.size to dl.bytes.size.toLong(), progress.last())
            assertEquals(200, dl.statusCode)
            assertEquals(2, dl.hopsVisited.size)
            assertEquals(RouteAction.STRICT_PROXY, dl.hopsVisited[0].action)
            assertEquals(RouteAction.DIRECT, dl.hopsVisited[1].action)
            assertEquals(1, proxyHits.get())
            assertEquals("ORIGIN_A:/file.pdf", String(dl.bytes, Charsets.UTF_8))

            try {
                gw.executeControlledDownload("intent://evil.app/#Intent;scheme=evil;end")
                fail("Non-HTTP scheme must be blocked by controlled downloader")
            } catch (_: SecurityException) {
                // expected
            }
        }
    }

    @Test
    fun `remote downloads refuse private targets at every hop including DNS answers and redirects`() {
        val fakeDns = PublicDownloadTargetGuard.HostResolver { host ->
            when (host) {
                "public.test" -> listOf(InetAddress.getByName("93.184.216.34"))
                "rebind.test" -> listOf(InetAddress.getByName("93.184.216.34"), InetAddress.getByName("10.0.0.8"))
                else -> throw java.net.UnknownHostException(host)
            }
        }
        BrowserStrictProxyGateway(
            router = SmartRegionRouter(initialNodes = emptyList()),
            ruleEngine = StrictHostRuleEngine(),
            directTunnelFactory = { _, port, init, timeout ->
                ProxyTunnelConnector.openDirectTunnel("127.0.0.1", port, init, timeout)
            }
        ).use { gw ->
            fun assertDenied(url: String) {
                try {
                    gw.executeControlledDownload(url, denyPrivateNetwork = true, hostResolver = fakeDns)
                    fail("Remote download to $url must be refused")
                } catch (_: SecurityException) {
                    // expected
                }
            }
            assertDenied("http://127.0.0.1:${originA.port}/secret")
            assertDenied("http://192.168.1.20:${originA.port}/router-admin")
            assertDenied("http://[::1]:${originA.port}/secret")
            assertDenied("http://169.254.169.254/latest/meta-data")
            assertDenied("http://nas.local:${originA.port}/files")
            assertDenied("http://rebind.test:${originA.port}/file.pdf")
            assertDenied("http://unresolvable.test:${originA.port}/file.pdf")
            assertTrue("no private request may leave the phone", originA.hitTraces.isEmpty())

            // A public URL whose redirect points into the LAN is stopped before the second hop.
            assertDenied("http://public.test:${originB.port}/redirect-to-direct?u=http://10.1.2.3:${originA.port}/x")
            assertTrue(originA.hitTraces.isEmpty())

            // Public targets still download normally.
            val ok = gw.executeControlledDownload(
                "http://public.test:${originA.port}/paper.pdf", denyPrivateNetwork = true, hostResolver = fakeDns
            )
            assertEquals("ORIGIN_A:/paper.pdf", String(ok.bytes, Charsets.UTF_8))
        }
        assertTrue(PublicDownloadTargetGuard.isNonPublicAddress(InetAddress.getByName("::ffff:192.168.0.1")))
        assertTrue(PublicDownloadTargetGuard.isNonPublicAddress(InetAddress.getByName("fd12:3456::1")))
        assertTrue(PublicDownloadTargetGuard.isNonPublicAddress(InetAddress.getByName("100.100.1.1")))
        assertFalse(PublicDownloadTargetGuard.isNonPublicAddress(InetAddress.getByName("8.8.8.8")))
        assertFalse(PublicDownloadTargetGuard.isNonPublicAddress(InetAddress.getByName("2606:4700::1111")))
    }
}
