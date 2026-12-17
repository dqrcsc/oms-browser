package com.oms.browser.proxy

import com.oms.core.proxy.ProxyCryptoPrimitives
import com.oms.core.proxy.ProxyNode
import com.oms.core.proxy.ProxyTunnel
import com.oms.core.proxy.ProxyTunnelConnector
import com.oms.core.proxy.SmartRegionRouter
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

typealias NodeTunnelFactory = (
    node: ProxyNode,
    targetHost: String,
    targetPort: Int,
    initialPayload: ByteArray,
    clockOffsetSec: Int,
    connectTimeoutMs: Int
) -> ProxyTunnel

typealias DirectTunnelFactory = (
    targetHost: String,
    targetPort: Int,
    initialPayload: ByteArray,
    connectTimeoutMs: Int
) -> ProxyTunnel

data class ControlledDownloadResult(
    val finalUrl: String,
    val statusCode: Int,
    val contentType: String,
    val bytes: ByteArray,
    val hopsVisited: List<RouteDecision>,
    val contentDisposition: String = ""
)

data class ControlledStreamingDownloadResult(
    val finalUrl: String,
    val statusCode: Int,
    val contentType: String,
    val bytesWritten: Long,
    val hopsVisited: List<RouteDecision>,
    val contentDisposition: String = ""
)

class DownloadHttpException(val status: Int) : IOException("Download HTTP $status")

/**
 * Browser-hardened loopback gateway built atop QingJian `:core:net-proxy`.
 *
 * Enforces all P1 security & isolation requirements:
 * - Per-process 144-bit random `Proxy-Authorization` (`realm="oms-browser-local"`) preventing local UID piggybacking (P1-6);
 * - Hard-disables `skipCertVerify` (`node.copy(skipCertVerify = false)`) on every upstream connection;
 * - Strict Fail-Closed routing: `STRICT_PROXY` hosts NEVER fall back to direct when nodes are empty or unreachable (P1-3);
 * - Tracks BOTH direct and proxied active sockets by `targetHost` so dynamic rule tightening (`DIRECT -> STRICT_PROXY`)
 *   severs pooled connections immediately without `Process.killProcess` (P1-4);
 * - Records granular handshake/failure stages in [ConnectionDiagnosticRing] even after `HTTPS CONNECT 200`.
 */
class BrowserStrictProxyGateway(
    val router: SmartRegionRouter = SmartRegionRouter(initialNodes = emptyList()),
    val ruleEngine: StrictHostRuleEngine = StrictHostRuleEngine(),
    val diagnostics: ConnectionDiagnosticRing = ConnectionDiagnosticRing(),
    val authRealm: String = AUTH_REALM,
    val authUser: String = "oms-browser",
    val authSecret: String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(ProxyCryptoPrimitives.randomBytes(18)),
    @Volatile var requireLocalAuth: Boolean = true,
    @Volatile var restrictToStrictProxyHostsOnly: Boolean = false,
    val totalFailoverBudgetMs: Long = 10_000L,
    private val nodeTunnelFactory: NodeTunnelFactory = { node, host, port, init, clk, timeout ->
        // Hard-enforce TLS certificate verification regardless of subscription flags.
        ProxyTunnelConnector.openNodeTunnel(
            node = sanitizeNodeForBrowser(node),
            targetHost = host,
            targetPort = port,
            initialPayload = init,
            clockOffsetSec = clk,
            connectTimeoutMs = timeout,
            readTimeoutMs = timeout
        )
    },
    private val directTunnelFactory: DirectTunnelFactory = { host, port, init, timeout ->
        ProxyTunnelConnector.openDirectTunnel(
            targetHost = host,
            targetPort = port,
            initialPayload = init,
            connectTimeoutMs = timeout
        )
    }
) : AutoCloseable {

    companion object {
        const val AUTH_REALM = "oms-browser-local"

        fun sanitizeNodeForBrowser(node: ProxyNode): ProxyNode {
            return if (node.skipCertVerify) node.copy(skipCertVerify = false) else node
        }
    }

    private data class ActiveGatewayConnection(
        val clientSocket: Socket,
        val tunnel: ProxyTunnel,
        val normalizedHost: String,
        val action: RouteAction,
        val node: ProxyNode?
    )

    private data class OpenedGatewayRoute(
        val tunnel: ProxyTunnel,
        val initialServerChunk: ByteArray,
        val normalizedHost: String,
        val action: RouteAction,
        val node: ProxyNode?
    )

    private var serverSocket: ServerSocket? = null
    private val running = AtomicBoolean(false)
    private val activeConnections = ConcurrentHashMap.newKeySet<ActiveGatewayConnection>()
    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "oms-browser-gateway").apply { isDaemon = true }
    }

    private val expectedBasicHeader: String = Credentials.basic(authUser, authSecret)

    @Volatile
    var port: Int = 0
        private set

    val isReady: Boolean
        get() = running.get() && port > 0

    fun loopbackProxyUri(): String {
        check(port > 0) { "Gateway has not been started yet" }
        return "http://127.0.0.1:$port"
    }

    fun matchesLocalAuthChallenge(host: String?, challengePort: Int, realm: String?): Boolean {
        if (!isReady) return false
        val cleanHost = host?.trim()?.lowercase().orEmpty()
        if (cleanHost != "127.0.0.1" && cleanHost != "localhost") return false
        if (challengePort != port) return false
        return realm == null || realm == authRealm
    }

    fun start(bindPort: Int = 0): Int {
        if (running.compareAndSet(false, true)) {
            val srv = ServerSocket()
            srv.reuseAddress = true
            srv.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), bindPort), 128)
            serverSocket = srv
            port = srv.localPort
            executor.execute { acceptLoop(srv) }
        }
        return port
    }

    fun activeConnectionCount(forHost: String? = null): Int {
        if (forHost == null) return activeConnections.size
        val norm = StrictHostRuleEngine.normalizeHost(forHost)
        return activeConnections.count { it.normalizedHost == norm }
    }

    /**
     * Immediately severs all active sockets (including `DIRECT` HTTP/2 & keep-alive connections)
     * matching [hostOrDomain] so tightened rules take effect on the very next request without killing the process.
     */
    fun evictConnectionsForHost(hostOrDomain: String, includeSubdomains: Boolean = true): Int {
        val norm = StrictHostRuleEngine.normalizeHost(hostOrDomain.removePrefix("*.").removePrefix("."))
        if (norm.isEmpty()) return 0
        var closed = 0
        for (conn in activeConnections) {
            val hit = if (includeSubdomains) {
                StrictHostRuleEngine.matchesDomainOrSubdomain(conn.normalizedHost, norm) ||
                    (norm == "youtube.com" && StrictHostRuleEngine.isYoutubeMediaHost(conn.normalizedHost))
            } else {
                conn.normalizedHost == norm
            }
            if (hit) {
                closed++
                runCatching { conn.tunnel.close() }
                runCatching { conn.clientSocket.close() }
            }
        }
        return closed
    }

    fun evictConnectionsForNode(node: ProxyNode): Int {
        val key = SmartRegionRouter.nodeKey(node)
        var closed = 0
        for (conn in activeConnections) {
            val n = conn.node ?: continue
            if (SmartRegionRouter.nodeKey(n) == key) {
                closed++
                runCatching { conn.tunnel.close() }
                runCatching { conn.clientSocket.close() }
            }
        }
        return closed
    }

    fun evictAllConnections() {
        for (conn in activeConnections) {
            runCatching { conn.tunnel.close() }
            runCatching { conn.clientSocket.close() }
        }
    }

    fun tightenHostToStrictProxy(hostOrDomain: String, includeSubdomains: Boolean = true): RuleUpsertResult {
        val res = ruleEngine.upsertUserRule(
            hostOrDomain = hostOrDomain,
            includeSubdomains = includeSubdomains,
            action = RouteAction.STRICT_PROXY
        )
        evictConnectionsForHost(res.normalizedRule.pattern, res.normalizedRule.includeSubdomains)
        return res
    }

    private fun acceptLoop(srv: ServerSocket) {
        while (running.get() && !srv.isClosed) {
            val client = try {
                srv.accept()
            } catch (_: Throwable) {
                break
            }
            executor.execute { handleClient(client) }
        }
    }

    private fun handleClient(client: Socket) {
        var opened: OpenedGatewayRoute? = null
        var tracked: ActiveGatewayConnection? = null
        try {
            if (!client.inetAddress.isLoopbackAddress) {
                client.close()
                return
            }
            client.tcpNoDelay = true
            client.soTimeout = 15_000
            val input = client.getInputStream()
            val output = client.getOutputStream()

            val first = input.read()
            if (first < 0) return
            client.soTimeout = 600_000

            opened = if (first == 0x05) {
                handleSocks5(client, input, output)
            } else {
                handleHttpOrConnect(client, first.toByte(), input, output)
            } ?: return

            val entry = ActiveGatewayConnection(
                clientSocket = client,
                tunnel = opened.tunnel,
                normalizedHost = opened.normalizedHost,
                action = opened.action,
                node = opened.node
            )
            tracked = entry
            activeConnections.add(entry)
            pumpBidirectional(client, input, output, opened.tunnel, opened.initialServerChunk)
        } catch (_: Throwable) {
        } finally {
            tracked?.let { activeConnections.remove(it) }
            runCatching { opened?.tunnel?.close() }
            runCatching { client.close() }
        }
    }

    private fun readExactBytes(input: InputStream, n: Int): ByteArray {
        val out = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(out, off, n - off)
            if (r < 0) throw EOFException("Unexpected EOF")
            off += r
        }
        return out
    }

    private fun peekInitialClientPayload(client: Socket, input: InputStream): ByteArray {
        val prevTimeout = client.soTimeout
        return try {
            client.soTimeout = 85
            val buf = ByteArray(16384)
            val r = input.read(buf)
            if (r > 0) buf.copyOf(r) else ByteArray(0)
        } catch (_: java.net.SocketTimeoutException) {
            ByteArray(0)
        } finally {
            runCatching { client.soTimeout = prevTimeout }
        }
    }

    private fun handleSocks5(client: Socket, input: InputStream, output: OutputStream): OpenedGatewayRoute? {
        val nMethods = readExactBytes(input, 1)[0].toInt() and 0xFF
        val methods = readExactBytes(input, nMethods)
        if (!requireLocalAuth && methods.any { (it.toInt() and 0xFF) == 0x00 }) {
            output.write(byteArrayOf(0x05, 0x00))
            output.flush()
        } else {
            if (!methods.any { (it.toInt() and 0xFF) == 0x02 }) {
                diagnostics.record(
                    targetHost = "socks5-handshake",
                    targetPort = 0,
                    action = RouteAction.BLOCK_CONFLICT,
                    matchedRule = "LOCAL_GATEWAY_AUTH",
                    stage = ConnectionStage.AUTH_REJECTED_407,
                    errorSummary = "SOCKS5 missing username/password method"
                )
                output.write(byteArrayOf(0x05, 0xFF.toByte()))
                output.flush()
                return null
            }
            output.write(byteArrayOf(0x05, 0x02))
            output.flush()

            val authVer = readExactBytes(input, 1)[0].toInt() and 0xFF
            if (authVer != 0x01) return null
            val uLen = readExactBytes(input, 1)[0].toInt() and 0xFF
            val uStr = String(readExactBytes(input, uLen), Charsets.UTF_8)
            val pLen = readExactBytes(input, 1)[0].toInt() and 0xFF
            val pStr = String(readExactBytes(input, pLen), Charsets.UTF_8)
            if (requireLocalAuth && (uStr != authUser || pStr != authSecret)) {
                diagnostics.record(
                    targetHost = "socks5-handshake",
                    targetPort = 0,
                    action = RouteAction.BLOCK_CONFLICT,
                    matchedRule = "LOCAL_GATEWAY_AUTH",
                    stage = ConnectionStage.AUTH_REJECTED_407,
                    errorSummary = "SOCKS5 invalid local credentials"
                )
                output.write(byteArrayOf(0x01, 0x01))
                output.flush()
                return null
            }
            output.write(byteArrayOf(0x01, 0x00))
            output.flush()
        }

        val head = readExactBytes(input, 4)
        if (head[0].toInt() != 0x05 || head[1].toInt() != 0x01) {
            output.write(byteArrayOf(0x05, 0x07, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
            output.flush()
            return null
        }
        val targetHost = when (head[3].toInt() and 0xFF) {
            0x01 -> InetAddress.getByAddress(readExactBytes(input, 4)).hostAddress
            0x03 -> {
                val dLen = readExactBytes(input, 1)[0].toInt() and 0xFF
                String(readExactBytes(input, dLen), Charsets.US_ASCII)
            }
            0x04 -> InetAddress.getByAddress(readExactBytes(input, 16)).hostAddress
            else -> return null
        }
        val portBytes = readExactBytes(input, 2)
        val targetPort = ((portBytes[0].toInt() and 0xFF) shl 8) or (portBytes[1].toInt() and 0xFF)

        output.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
        output.flush()
        val initPayload = peekInitialClientPayload(client, input)
        return openStrictRoute(targetHost, targetPort, initPayload)
    }

    private fun handleHttpOrConnect(
        client: Socket,
        firstByte: Byte,
        input: InputStream,
        output: OutputStream
    ): OpenedGatewayRoute? {
        val hdrBuf = ByteArrayOutputStream(1024)
        hdrBuf.write(firstByte.toInt() and 0xFF)
        val tmp = ByteArray(4096)
        var headerBytes: ByteArray
        var sepIdx: Int
        while (true) {
            val cur = hdrBuf.toByteArray()
            val curStr = String(cur, Charsets.ISO_8859_1)
            sepIdx = curStr.indexOf("\r\n\r\n")
            if (sepIdx >= 0) {
                headerBytes = cur
                break
            }
            if (cur.size > 32768) return null
            val r = input.read(tmp)
            if (r <= 0) return null
            hdrBuf.write(tmp, 0, r)
        }

        val rawHeader = String(headerBytes, 0, sepIdx, Charsets.ISO_8859_1)
        val bodyRemainder = if (headerBytes.size > sepIdx + 4) {
            headerBytes.copyOfRange(sepIdx + 4, headerBytes.size)
        } else {
            ByteArray(0)
        }

        val lines = rawHeader.split("\r\n")
        val reqLine = lines.firstOrNull() ?: return null
        val reqParts = reqLine.split(' ')
        if (reqParts.size < 3) return null
        val method = reqParts[0].uppercase()
        val rawTarget = reqParts[1]
        val version = reqParts[2]

        val parsedHostAndPort: Pair<String, Int> = if (method == "CONNECT") {
            val colon = rawTarget.lastIndexOf(':')
            val h = if (colon > 0) rawTarget.substring(0, colon).removeSurrounding("[", "]") else rawTarget
            val p = if (colon > 0) rawTarget.substring(colon + 1).toIntOrNull() ?: 443 else 443
            h to p
        } else {
            val u = runCatching { URI(rawTarget) }.getOrNull() ?: return null
            val h = u.host ?: return null
            val p = if (u.port > 0) u.port else 80
            h to p
        }

        val proxyAuth = lines.drop(1).firstOrNull {
            it.startsWith("Proxy-Authorization:", ignoreCase = true)
        }?.substringAfter(':')?.trim()

        if (requireLocalAuth && proxyAuth != expectedBasicHeader) {
            diagnostics.record(
                targetHost = parsedHostAndPort.first,
                targetPort = parsedHostAndPort.second,
                action = RouteAction.BLOCK_CONFLICT,
                matchedRule = "LOCAL_GATEWAY_AUTH",
                stage = ConnectionStage.AUTH_REJECTED_407,
                errorSummary = "Missing or invalid Proxy-Authorization header"
            )
            val resp407 = (
                "HTTP/1.1 407 Proxy Authentication Required\r\n" +
                    "Proxy-Authenticate: Basic realm=\"$authRealm\"\r\n" +
                    "Content-Length: 0\r\n" +
                    "Connection: close\r\n\r\n"
                ).toByteArray(Charsets.US_ASCII)
            output.write(resp407)
            output.flush()
            return null
        }

        if (method == "CONNECT") {
            // Fast pre-check before sending 200 if policy blocks or no nodes exist for STRICT_PROXY!
            val preDecision = ruleEngine.decide(parsedHostAndPort.first)
            if (preDecision.action == RouteAction.BLOCK_CONFLICT ||
                (restrictToStrictProxyHostsOnly && preDecision.action != RouteAction.STRICT_PROXY)
            ) {
                diagnostics.record(
                    targetHost = preDecision.normalizedHost,
                    targetPort = parsedHostAndPort.second,
                    action = RouteAction.BLOCK_CONFLICT,
                    matchedRule = preDecision.matchedRule,
                    stage = ConnectionStage.BLOCKED_BY_POLICY,
                    errorSummary = "Blocked by host policy (${preDecision.matchedRule})"
                )
                output.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                output.flush()
                return null
            }
            if (preDecision.action == RouteAction.STRICT_PROXY && router.orderedCandidates().isEmpty()) {
                diagnostics.record(
                    targetHost = preDecision.normalizedHost,
                    targetPort = parsedHostAndPort.second,
                    action = RouteAction.STRICT_PROXY,
                    matchedRule = preDecision.matchedRule,
                    stage = ConnectionStage.NO_AVAILABLE_NODES,
                    errorSummary = "未配置可用的代理节点"
                )
                output.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                output.flush()
                return null
            }

            output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.US_ASCII))
            output.flush()
            val initPayload = if (bodyRemainder.isNotEmpty()) bodyRemainder else peekInitialClientPayload(client, input)
            return openStrictRoute(parsedHostAndPort.first, parsedHostAndPort.second, initPayload)
        }

        val parsedUri = URI(rawTarget)
        val pathAndQuery = buildString {
            append(parsedUri.rawPath?.ifEmpty { "/" } ?: "/")
            if (!parsedUri.rawQuery.isNullOrEmpty()) {
                append('?')
                append(parsedUri.rawQuery)
            }
        }
        val rebuiltHeaders = buildString {
            append("$method $pathAndQuery $version\r\n")
            for (line in lines.drop(1)) {
                if (!line.startsWith("Proxy-Authorization:", ignoreCase = true) &&
                    !line.startsWith("Proxy-Connection:", ignoreCase = true) &&
                    !line.startsWith("Connection:", ignoreCase = true)
                ) {
                    append(line).append("\r\n")
                }
            }
            // Prevent plain-HTTP proxy keep-alive from smuggling subsequent requests to another host
            // over an uninspected raw stream tunnel; every plain-HTTP request is routed individually.
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.ISO_8859_1)

        val opened = openStrictRoute(parsedHostAndPort.first, parsedHostAndPort.second, rebuiltHeaders + bodyRemainder)
        if (opened == null) {
            runCatching {
                output.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                output.flush()
            }
        }
        return opened
    }

    private fun openStrictRoute(
        rawHost: String,
        targetPort: Int,
        initialPayload: ByteArray
    ): OpenedGatewayRoute? {
        val tStart = System.nanoTime()
        val decision = ruleEngine.decide(rawHost)
        if (decision.action == RouteAction.BLOCK_CONFLICT ||
            (restrictToStrictProxyHostsOnly && decision.action != RouteAction.STRICT_PROXY)
        ) {
            diagnostics.record(
                targetHost = decision.normalizedHost,
                targetPort = targetPort,
                action = RouteAction.BLOCK_CONFLICT,
                matchedRule = decision.matchedRule,
                stage = ConnectionStage.BLOCKED_BY_POLICY,
                errorSummary = "Host blocked by gateway policy (${decision.matchedRule})"
            )
            return null
        }

        if (decision.action == RouteAction.DIRECT) {
            return try {
                val tunnel = directTunnelFactory(decision.normalizedHost, targetPort, initialPayload, router.connectTimeoutMs)
                val elapsed = (System.nanoTime() - tStart) / 1_000_000L
                diagnostics.record(
                    targetHost = decision.normalizedHost,
                    targetPort = targetPort,
                    action = RouteAction.DIRECT,
                    matchedRule = decision.matchedRule,
                    stage = ConnectionStage.DIRECT_CONNECTED,
                    durationMs = elapsed
                )
                OpenedGatewayRoute(tunnel, ByteArray(0), decision.normalizedHost, RouteAction.DIRECT, null)
            } catch (t: Throwable) {
                val elapsed = (System.nanoTime() - tStart) / 1_000_000L
                diagnostics.record(
                    targetHost = decision.normalizedHost,
                    targetPort = targetPort,
                    action = RouteAction.DIRECT,
                    matchedRule = decision.matchedRule,
                    stage = ConnectionStage.DIRECT_FAILED,
                    errorSummary = "${t.javaClass.simpleName}: ${t.message.orEmpty()}",
                    durationMs = elapsed
                )
                null
            }
        }

        // STRICT_PROXY: Fail-Closed! NEVER fall back to direct!
        val candidates = router.orderedCandidates()
        if (candidates.isEmpty()) {
            diagnostics.record(
                targetHost = decision.normalizedHost,
                targetPort = targetPort,
                action = RouteAction.STRICT_PROXY,
                matchedRule = decision.matchedRule,
                stage = ConnectionStage.NO_AVAILABLE_NODES,
                errorSummary = "未配置可用代理节点"
            )
            return null
        }

        val maxAttempts = min(candidates.size, router.maxFailoverAttempts.coerceAtLeast(1))
        val deadlineNano = tStart + totalFailoverBudgetMs * 1_000_000L
        var lastError: Throwable? = null
        var triedCount = 0

        for (idx in 0 until maxAttempts) {
            val remMs = ((deadlineNano - System.nanoTime()) / 1_000_000L).toInt()
            if (idx > 0 && remMs <= 250) break
            val perAttemptTimeout = min(router.connectTimeoutMs, remMs.coerceAtLeast(400))
            val node = candidates[idx]
            triedCount++
            val attemptStart = System.nanoTime()
            var tunnel: ProxyTunnel? = null
            try {
                tunnel = nodeTunnelFactory(
                    node,
                    decision.normalizedHost,
                    targetPort,
                    initialPayload,
                    router.clockOffsetSec,
                    perAttemptTimeout
                )
                val firstChunk = if (initialPayload.isNotEmpty()) {
                    val bytes = tunnel.read()
                    if (bytes.isEmpty()) {
                        throw EOFException("Upstream closed before first response byte")
                    }
                    bytes
                } else {
                    ByteArray(0)
                }
                tunnel.setReadTimeoutMs(600_000)
                val sampleMs = (System.nanoTime() - attemptStart) / 1_000_000.0
                router.markSuccess(node, if (initialPayload.isNotEmpty()) sampleMs else null)
                diagnostics.record(
                    targetHost = decision.normalizedHost,
                    targetPort = targetPort,
                    action = RouteAction.STRICT_PROXY,
                    matchedRule = decision.matchedRule,
                    selectedNodeAlias = node.name,
                    candidatesTried = triedCount,
                    stage = ConnectionStage.TARGET_RESPONDED,
                    durationMs = (System.nanoTime() - tStart) / 1_000_000L
                )
                return OpenedGatewayRoute(tunnel, firstChunk, decision.normalizedHost, RouteAction.STRICT_PROXY, node)
            } catch (t: Throwable) {
                lastError = t
                router.markFailure(node)
                runCatching { tunnel?.close() }
            }
        }

        diagnostics.record(
            targetHost = decision.normalizedHost,
            targetPort = targetPort,
            action = RouteAction.STRICT_PROXY,
            matchedRule = decision.matchedRule,
            candidatesTried = triedCount,
            stage = ConnectionStage.UPSTREAM_HANDSHAKE_FAILED,
            errorSummary = "已尝试 $triedCount 个节点均失败 (${lastError?.javaClass?.simpleName ?: "Timeout"}: ${lastError?.message.orEmpty()})",
            durationMs = (System.nanoTime() - tStart) / 1_000_000L
        )
        return null
    }

    private fun pumpBidirectional(
        client: Socket,
        clientIn: InputStream,
        clientOut: OutputStream,
        tunnel: ProxyTunnel,
        initialServerChunk: ByteArray
    ) {
        if (initialServerChunk.isNotEmpty()) {
            clientOut.write(initialServerChunk)
            clientOut.flush()
        }
        val c2sDone = AtomicBoolean(false)
        val c2sFuture = executor.submit {
            try {
                val buf = ByteArray(32768)
                while (!client.isClosed) {
                    val r = clientIn.read(buf)
                    if (r <= 0) break
                    tunnel.write(buf.copyOf(r))
                }
            } catch (_: Throwable) {
            } finally {
                c2sDone.set(true)
                runCatching { tunnel.close() }
            }
        }

        try {
            while (!client.isClosed) {
                val chunk = tunnel.read()
                if (chunk.isEmpty()) break
                clientOut.write(chunk)
                clientOut.flush()
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { tunnel.close() }
            runCatching { client.close() }
            if (!c2sDone.get()) c2sFuture.cancel(true)
        }
    }

    /**
     * Builds an authenticated OkHttpClient bound to this gateway for controlled browser downloads,
     * with automatic redirect disabled so [executeControlledDownload] validates every hop!
     */
    fun createAuthenticatedGatewayClient(
        connectTimeoutSec: Long = 12,
        readTimeoutSec: Long = 60
    ): OkHttpClient {
        val startedPort = if (port > 0) port else start(0)
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", startedPort))
        val proxyAuthenticator = Authenticator { _, response ->
            if (response.code == 407) {
                val cred = Credentials.basic(authUser, authSecret)
                if (response.request.header("Proxy-Authorization") == cred) null
                else response.request.newBuilder().header("Proxy-Authorization", cred).build()
            } else null
        }
        return OkHttpClient.Builder()
            .proxy(proxy)
            .proxyAuthenticator(proxyAuthenticator)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Self-governed browser downloader that re-evaluates [StrictHostRuleEngine] on every redirect hop
     * and blocks non-HTTP(S) handoffs or policy conflicts.
     */
    fun executeControlledDownload(
        initialUrl: String,
        maxRedirects: Int = 6,
        maxBytes: Int = 50 * 1024 * 1024,
        client: OkHttpClient = createAuthenticatedGatewayClient(),
        sessionCookies: ((String) -> String?)? = null,
        /** Remote (desktop-initiated) downloads must stay on the public internet at every hop. */
        denyPrivateNetwork: Boolean = false,
        hostResolver: PublicDownloadTargetGuard.HostResolver = PublicDownloadTargetGuard.systemResolver,
        onProgress: ((received: Int, expected: Long) -> Unit)? = null
    ): ControlledDownloadResult {
        val out = ByteArrayOutputStream()
        val streamed = executeControlledStreamingDownload(
            initialUrl = initialUrl,
            output = out,
            maxRedirects = maxRedirects,
            maxBytes = maxBytes.toLong(),
            client = client,
            sessionCookies = sessionCookies,
            denyPrivateNetwork = denyPrivateNetwork,
            hostResolver = hostResolver,
            onProgress = onProgress?.let { cb ->
                { received, expected -> cb(received.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), expected) }
            }
        )
        return ControlledDownloadResult(
            finalUrl = streamed.finalUrl,
            statusCode = streamed.statusCode,
            contentType = streamed.contentType,
            bytes = out.toByteArray(),
            hopsVisited = streamed.hopsVisited,
            contentDisposition = streamed.contentDisposition
        )
    }

    /**
     * Streaming variant of [executeControlledDownload] that writes directly to [output] without
     * buffering entire files in heap memory, supporting cancellation and same-origin session headers.
     */
    fun executeControlledStreamingDownload(
        initialUrl: String,
        output: OutputStream,
        maxRedirects: Int = 6,
        maxBytes: Long = 512L * 1024L * 1024L,
        client: OkHttpClient = createAuthenticatedGatewayClient(readTimeoutSec = 120),
        sessionCookies: ((String) -> String?)? = null,
        referer: String? = null,
        userAgent: String? = null,
        denyPrivateNetwork: Boolean = false,
        hostResolver: PublicDownloadTargetGuard.HostResolver = PublicDownloadTargetGuard.systemResolver,
        isCancelled: (() -> Boolean)? = null,
        onCallCreated: ((okhttp3.Call) -> Unit)? = null,
        onProgress: ((received: Long, expected: Long) -> Unit)? = null
    ): ControlledStreamingDownloadResult {
        var currentUrl = initialUrl.trim()
        val hops = ArrayList<RouteDecision>()
        val approvedOrigin = currentUrl.toHttpUrlOrNull()
        val parsedReferer = referer?.trim()?.takeIf { it.isNotEmpty() }?.toHttpUrlOrNull()
        val sameOriginReferer = parsedReferer?.takeIf {
            approvedOrigin != null &&
                it.scheme == approvedOrigin.scheme &&
                it.host == approvedOrigin.host &&
                it.port == approvedOrigin.port
        }?.toString()
        var mayUseSession = sessionCookies != null || sameOriginReferer != null

        for (hop in 0..maxRedirects) {
            if (isCancelled?.invoke() == true || Thread.currentThread().isInterrupted) {
                throw java.io.InterruptedIOException("Download cancelled")
            }
            val uri = URI(currentUrl)
            val scheme = uri.scheme?.lowercase().orEmpty()
            if (scheme != "http" && scheme != "https") {
                throw SecurityException("此下载跳转协议不受按站代理保护: $scheme")
            }
            val host = uri.host ?: throw IllegalArgumentException("Invalid download host in $currentUrl")
            val decision = ruleEngine.decide(host)
            if (decision.action == RouteAction.BLOCK_CONFLICT) {
                throw SecurityException("下载目标存在路由冲突并已拦截: ${decision.matchedRule}")
            }
            if (denyPrivateNetwork) {
                PublicDownloadTargetGuard.requirePublicHost(
                    host,
                    resolveAddresses = decision.action == RouteAction.DIRECT,
                    resolver = hostResolver
                )
            }
            hops.add(decision)

            val target = currentUrl.toHttpUrlOrNull() ?: throw IOException("Invalid download URL")
            // Once a redirect leaves the approved origin, the rest of this request is anonymous.
            mayUseSession = mayUseSession && approvedOrigin != null && target.scheme == approvedOrigin.scheme &&
                target.host == approvedOrigin.host && target.port == approvedOrigin.port
            val req = Request.Builder().url(target).apply {
                userAgent?.trim()?.takeIf { it.isNotEmpty() }?.let { header("User-Agent", it) }
                if (mayUseSession) {
                    sessionCookies?.invoke(currentUrl)?.takeIf { it.isNotBlank() }?.let { header("Cookie", it) }
                    sameOriginReferer?.let { header("Referer", it) }
                }
            }.get().build()
            val call = client.newCall(req)
            onCallCreated?.invoke(call)
            call.execute().use { resp ->
                if (resp.code in listOf(301, 302, 303, 307, 308)) {
                    val loc = resp.header("Location")?.trim().takeIf { !it.isNullOrEmpty() }
                        ?: throw IOException("Redirect missing Location header")
                    currentUrl = uri.resolve(loc).toString()
                    return@use
                }
                if (!resp.isSuccessful) {
                    throw DownloadHttpException(resp.code)
                }
                val expected = resp.body?.contentLength() ?: -1L
                var lastReported = 0L
                val bodyStream = resp.body?.byteStream() ?: ByteArray(0).inputStream()
                val buf = ByteArray(32 * 1024)
                var total = 0L
                while (true) {
                    if (isCancelled?.invoke() == true || Thread.currentThread().isInterrupted) {
                        call.cancel()
                        throw java.io.InterruptedIOException("Download cancelled")
                    }
                    val r = bodyStream.read(buf)
                    if (r < 0) break
                    total += r
                    if (total > maxBytes) {
                        call.cancel()
                        throw IOException("Download exceeds maximum allowed size ($maxBytes bytes)")
                    }
                    output.write(buf, 0, r)
                    if (lastReported == 0L || total - lastReported >= 256L * 1024L) {
                        onProgress?.invoke(total, expected)
                        lastReported = total
                    }
                }
                output.flush()
                if (total != lastReported) onProgress?.invoke(total, expected)
                return ControlledStreamingDownloadResult(
                    finalUrl = currentUrl,
                    statusCode = resp.code,
                    contentType = resp.header("Content-Type").orEmpty(),
                    bytesWritten = total,
                    hopsVisited = hops,
                    contentDisposition = resp.header("Content-Disposition").orEmpty()
                )
            }
        }
        throw IOException("Too many download redirects (> $maxRedirects)")
    }

    override fun close() {
        if (running.compareAndSet(true, false)) {
            evictAllConnections()
            runCatching { serverSocket?.close() }
            executor.shutdownNow()
        }
    }
}
