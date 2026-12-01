package com.oms.browser.ipc

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.os.TransactionTooLargeException
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Same-signature Messenger IPC client that binds to `com.oms.client`'s
 * `OmsHostBridgeService` silently (without stealing foreground) and invokes
 * allowlisted Mac host RPCs over `OmsTransportClient`.
 */
class OmsHostBridgeClient(context: Context) {

    companion object {
        const val HOST_PACKAGE = "com.oms.client"
        const val HOST_SERVICE_CLASS = "com.oms.client.transport.OmsHostBridgeService"
        const val ACTION_BIND_HOST_BRIDGE = "com.oms.client.action.BIND_HOST_BRIDGE"
        const val MSG_HOST_RPC = 301
        const val MSG_HOST_REPLY = 400
        private const val MSG_HOST_FILE = 302
        const val MAX_INBOX_BYTES = 25 * 1024 * 1024
        const val EXTRA_PAYLOAD = "payload"
        const val DEFAULT_TIMEOUT_MS = 5_000L
        private const val MAX_CONNECT_TIMEOUT_MS = 2_500L

        internal fun errorJson(
            code: String,
            retryable: Boolean,
            message: String? = null
        ): JSONObject = JSONObject().apply {
            put("ok", false)
            put("code", code)
            put("retryable", retryable)
            if (!message.isNullOrBlank()) {
                put("message", message)
            }
        }
    }

    private data class BoundBridge(
        val connection: ServiceConnection,
        val messenger: Messenger
    )

    private sealed class ConnectResult {
        data class Connected(val bridge: BoundBridge) : ConnectResult()
        data class Failed(val error: JSONObject) : ConnectResult()
    }

    private val appContext: Context = context.applicationContext

    /** Result of comparing the host's signing certificate with ours; replaceable in tests. */
    internal var hostSignatureCheck: () -> Int = {
        appContext.packageManager.checkSignatures(appContext.packageName, HOST_PACKAGE)
    }
    private val connectMutex = Mutex()
    private val pendingWaiters = ConcurrentHashMap<Long, CompletableDeferred<JSONObject>>()
    private val nextCallId = AtomicLong(1L)

    @Volatile
    private var activeBridge: BoundBridge? = null

    private val replyLooper: Looper by lazy {
        HandlerThread("OmsHostBridgeReply").apply {
            isDaemon = true
            start()
        }.looper
    }

    suspend fun call(
        method: String,
        params: JSONObject = JSONObject(),
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): JSONObject {
        return send(method, params, timeoutMs.coerceIn(500L, 30_000L))
    }

    suspend fun pushInboxFile(
        file: File, fileName: String, mimeType: String, sourceUrl: String, expectedMacId: String? = null
    ): JSONObject =
        withContext(Dispatchers.IO) {
            val metadata = JSONObject()
                .put("fileName", fileName)
                .put("mimeType", mimeType)
                .put("sourceUrl", sourceUrl)
            if (expectedMacId != null) metadata.put("expectedMacId", expectedMacId)
            try {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    val size = fd.statSize
                    if (size <= 0L) return@withContext errorJson("EMPTY_CONTENT", false)
                    if (size > MAX_INBOX_BYTES) return@withContext errorJson("FILE_TOO_LARGE", false, "文件超过 25 MiB 限制")
                    val reply = send("mac.inbox.push_file", metadata, 120_000L, fd)
                    if (reply.optString("code") !in setOf("UNSUPPORTED_MESSAGE", "UNSUPPORTED_VERSION")) {
                        return@withContext reply
                    }
                    // Older companions accept only inline JSON. Keep small files working within a safe Binder budget.
                    if (expectedMacId != null && reply.optString("code") == "UNSUPPORTED_MESSAGE") {
                        return@withContext errorJson("UNSUPPORTED_VERSION", false, "请更新手机青简宿主以校验文件接收方")
                    }
                    if (size > 64 * 1024) return@withContext errorJson("UNSUPPORTED_VERSION", false, "请更新手机青简宿主和 Mac omsd 后传输大文件")
                    val bytes = ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd.fileDescriptor)).use { input ->
                        input.channel.position(0)
                        val data = ByteArray(size.toInt())
                        java.io.DataInputStream(input).readFully(data)
                        if (input.read() != -1) return@withContext errorJson("FILE_CHANGED", false)
                        data
                    }
                    call("mac.inbox.push_file", metadata.put("contentBase64", Base64.encodeToString(bytes, Base64.NO_WRAP)), 20_000L)
                }
            } catch (e: IOException) {
                errorJson("FILE_READ_FAILED", false, e.message)
            }
        }

    private suspend fun send(
        method: String, params: JSONObject, safeTimeout: Long, file: ParcelFileDescriptor? = null
    ): JSONObject {
        val connectRes = ensureConnected(minOf(safeTimeout, MAX_CONNECT_TIMEOUT_MS))
        val bridge = when (connectRes) {
            is ConnectResult.Connected -> connectRes.bridge
            is ConnectResult.Failed -> return connectRes.error
        }

        val callId = nextCallId.getAndIncrement()
        val deferred = CompletableDeferred<JSONObject>()
        pendingWaiters[callId] = deferred

        val replyMessenger = Messenger(object : Handler(replyLooper) {
            override fun handleMessage(msg: Message) {
                if (msg.what != MSG_HOST_REPLY) return
                val raw = msg.data?.getString(EXTRA_PAYLOAD)
                val parsed = if (raw.isNullOrBlank()) {
                    errorJson("INVALID_REPLY", retryable = false)
                } else {
                    runCatching { JSONObject(raw) }
                        .getOrElse { errorJson("INVALID_REPLY", retryable = false) }
                }
                deferred.complete(parsed)
            }
        })

        val envelope = JSONObject()
            .put("method", method)
            .put("params", params)
            .put("timeoutMs", safeTimeout)

        val outbound = Message.obtain(null, if (file == null) MSG_HOST_RPC else MSG_HOST_FILE).apply {
            replyTo = replyMessenger
            data = Bundle().apply {
                putString(EXTRA_PAYLOAD, envelope.toString())
                if (file != null) putParcelable("file", file)
            }
        }

        return try {
            try {
                bridge.messenger.send(outbound)
            } catch (e: TransactionTooLargeException) {
                return errorJson("IPC_PAYLOAD_TOO_LARGE", false, e.message)
            } catch (e: RemoteException) {
                dropConnection(bridge, failWaitersWithOffline = false)
                return errorJson(if (file == null) "MAC_OFFLINE" else "HOST_BRIDGE_UNAVAILABLE", retryable = true, message = e.message)
            } catch (e: SecurityException) {
                dropConnection(bridge, failWaitersWithOffline = false)
                return errorJson("SCOPE_DENIED", retryable = false, message = e.message)
            }

            withTimeoutOrNull(safeTimeout) { deferred.await() }
                ?: errorJson(if (file == null) "MAC_OFFLINE" else "TRANSFER_TIMEOUT", retryable = true, message = "Host bridge RPC timed out")
        } catch (cancel: CancellationException) {
            throw cancel
        } finally {
            pendingWaiters.remove(callId)
        }
    }

    fun disconnect() {
        val existing = activeBridge
        if (existing != null) {
            dropConnection(existing, failWaitersWithOffline = true)
        }
    }

    private suspend fun ensureConnected(connectTimeoutMs: Long): ConnectResult {
        val existing = activeBridge
        if (existing != null && existing.messenger.binder.isBinderAlive) {
            return ConnectResult.Connected(existing)
        }

        return connectMutex.withLock {
            val current = activeBridge
            if (current != null && current.messenger.binder.isBinderAlive) {
                return@withLock ConnectResult.Connected(current)
            }
            if (current != null) {
                dropConnection(current, failWaitersWithOffline = false)
            }

            val connectedDeferred = CompletableDeferred<BoundBridge?>()
            lateinit var conn: ServiceConnection
            conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    if (service == null) {
                        connectedDeferred.complete(null)
                        return
                    }
                    val bridge = BoundBridge(conn, Messenger(service))
                    activeBridge = bridge
                    connectedDeferred.complete(bridge)
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    val cur = activeBridge
                    if (cur != null && cur.connection === conn) {
                        activeBridge = null
                        failAllPendingWaitersOffline()
                    }
                    connectedDeferred.complete(null)
                }

                override fun onBindingDied(name: ComponentName?) {
                    val cur = activeBridge
                    if (cur != null && cur.connection === conn) {
                        dropConnection(cur, failWaitersWithOffline = true)
                    } else {
                        runCatching { appContext.unbindService(conn) }
                    }
                    connectedDeferred.complete(null)
                }

                override fun onNullBinding(name: ComponentName?) {
                    runCatching { appContext.unbindService(conn) }
                    connectedDeferred.complete(null)
                }
            }

            // Outbound calls carry files, source URLs and RPC payloads: only talk to a host that is
            // signed with our own certificate, never a look-alike app installed under the same name.
            when (hostSignatureCheck()) {
                PackageManager.SIGNATURE_MATCH -> Unit
                PackageManager.SIGNATURE_UNKNOWN_PACKAGE -> return@withLock ConnectResult.Failed(
                    errorJson("HOST_UNAVAILABLE", retryable = true, message = "$HOST_PACKAGE is not installed")
                )
                else -> return@withLock ConnectResult.Failed(
                    errorJson("HOST_SIGNATURE_MISMATCH", retryable = false,
                        message = "$HOST_PACKAGE is not signed with the browser's certificate")
                )
            }

            val intent = Intent(ACTION_BIND_HOST_BRIDGE).apply {
                component = ComponentName(HOST_PACKAGE, HOST_SERVICE_CLASS)
            }

            val bound = try {
                appContext.bindService(
                    intent,
                    conn,
                    Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT
                )
            } catch (sec: SecurityException) {
                return@withLock ConnectResult.Failed(
                    errorJson("SCOPE_DENIED", retryable = false, message = sec.message)
                )
            } catch (t: Throwable) {
                runCatching { appContext.unbindService(conn) }
                return@withLock ConnectResult.Failed(
                    errorJson("HOST_UNAVAILABLE", retryable = true, message = t.message)
                )
            }

            if (!bound) {
                runCatching { appContext.unbindService(conn) }
                return@withLock ConnectResult.Failed(
                    errorJson("HOST_UNAVAILABLE", retryable = true, message = "com.oms.client host bridge not available")
                )
            }

            val bridge = try {
                withTimeoutOrNull(connectTimeoutMs) { connectedDeferred.await() }
            } catch (cancel: CancellationException) {
                runCatching { appContext.unbindService(conn) }
                throw cancel
            }

            if (bridge == null) {
                runCatching { appContext.unbindService(conn) }
                return@withLock ConnectResult.Failed(
                    errorJson("HOST_UNAVAILABLE", retryable = true, message = "Timed out binding to host bridge")
                )
            }

            ConnectResult.Connected(bridge)
        }
    }

    private fun dropConnection(bridge: BoundBridge, failWaitersWithOffline: Boolean) {
        if (activeBridge === bridge) {
            activeBridge = null
        }
        runCatching { appContext.unbindService(bridge.connection) }
        if (failWaitersWithOffline) {
            failAllPendingWaitersOffline()
        }
    }

    private fun failAllPendingWaitersOffline() {
        val offline = errorJson("MAC_OFFLINE", retryable = true, message = "Host bridge disconnected")
        pendingWaiters.values.forEach { it.complete(offline) }
    }
}
