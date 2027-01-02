package io.github.harryzhou2000.codex

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import org.java_websocket.client.WebSocketClient
import org.java_websocket.drafts.Draft_6455
import org.java_websocket.handshake.ServerHandshake
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class RpcError(val code: Int, override val message: String) : Exception(message) {
    fun writerConflict(thread: String) = code == -32600 && message == "thread $thread already has an active writer"
}

interface Rpc {
    suspend fun call(method: String, params: Json = Json()): Json
}

internal class ProxyUnavailable(reason: String) : Exception(reason)

// The CLI proxy passes the daemon's WebSocket byte stream unchanged. No TCP
// listener, loopback connection or DNS lookup is needed for this socket.
private class DuplexSocket(
    private val input: InputStream, private val output: OutputStream
) : Socket() {
    override fun isConnected() = !isClosed
    override fun getInputStream() = input
    override fun getOutputStream() = output
    override fun setTcpNoDelay(on: Boolean) {}
    override fun setReuseAddress(on: Boolean) {}
    override fun close() {
        runCatching { output.close() }
        runCatching { input.close() }
        super.close()
    }
}

class Wire(input: InputStream, output: OutputStream) : Rpc, Closeable {
    val events = Channel<Json>(4096)
    private val ids = AtomicLong()
    private val waiting = ConcurrentHashMap<Long, CompletableDeferred<Json>>()
    @Volatile private var reason = "Daemon proxy closed"
    private val client = object : WebSocketClient(
        URI("ws://127.0.0.1/"), Draft_6455(emptyList(), listOf(org.java_websocket.protocols.Protocol("")), 32 * 1024 * 1024)
    ) {
        override fun onOpen(handshake: ServerHandshake) = Unit
        override fun onClose(code: Int, msg: String, remote: Boolean) = stopWaiting()
        override fun onError(error: Exception) {
            reason = error.message?.take(180) ?: "Invalid proxy stream"
            stopWaiting()
        }
        override fun onMessage(message: String) {
            val data = runCatching { Json(message) }.getOrNull() ?: return close(1002, "Invalid JSON")
            if (data.has("method")) {
                if (events.trySend(data).isFailure) close(1008, "Event backlog")
            } else {
                val pending = waiting.remove(data.optLong("id", -1)) ?: return
                val err = data.optJSONObject("error")
                if (err == null) pending.complete(data.optJSONObject("result") ?: Json())
                else pending.completeExceptionally(RpcError(err.optInt("code"), err.str("message", "RPC failed")))
            }
        }
    }.apply {
        setSocket(DuplexSocket(input, output))
        connectionLostTimeout = 45
    }
    @Volatile var closed = false
        private set
    private fun stopWaiting() {
        closed = true
        waiting.values.forEach { it.completeExceptionally(IllegalStateException(reason)) }
        events.close()
    }
    suspend fun initialize(experimental: Boolean = true): Json {
        if (!client.connectBlocking(15, TimeUnit.SECONDS)) throw ProxyUnavailable(reason)
        val result = call("initialize", obj(
            "clientInfo" to obj("name" to "codex_android_remote", "version" to "0.1.11"),
            "capabilities" to obj("experimentalApi" to experimental, "requestAttestation" to false)
        ))
        client.send(obj("method" to "initialized").toString())
        return result
    }
    override suspend fun call(method: String, params: Json): Json {
        val id = ids.incrementAndGet()
        val response = CompletableDeferred<Json>()
        waiting[id] = response
        try {
            check(!closed) { reason }
            client.send(obj("id" to id, "method" to method, "params" to params).toString())
            return withTimeout(40_000) { response.await() }
        } finally { waiting.remove(id) }
    }
    fun answer(id: Any, result: Json) = client.send(obj("id" to id, "result" to result).toString())
    fun unsupported(id: Any) = client.send(obj("id" to id, "error" to
        obj("code" to -32601, "message" to "Unsupported mobile request")).toString())

    override fun close() {
        stopWaiting()
        client.close()
        runCatching { client.socket?.close() }
    }
}
