package com.scott.walkie

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class SocketClient(
    private val onJson: (JSONObject) -> Unit,
    private val onAudio: (ByteArray) -> Unit,
    private val onClosed: () -> Unit,
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    @Volatile
    private var socket: WebSocket? = null

    @Volatile
    private var currentToken: String = ""

    fun connect(baseUrl: String, token: String): Boolean {
        disconnect()
        currentToken = token
        val wsUrl = when {
            baseUrl.startsWith("https://") -> "wss://" + baseUrl.removePrefix("https://")
            baseUrl.startsWith("http://") -> "ws://" + baseUrl.removePrefix("http://")
            baseUrl.startsWith("wss://") || baseUrl.startsWith("ws://") -> baseUrl
            else -> "wss://$baseUrl"
        } + "/ws"
        return try {
            val request = Request.Builder().url(wsUrl).build()
            val newSocket = client.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (socket !== webSocket) return
                    webSocket.send(JSONObject().put("type", "auth").put("token", currentToken).toString())
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (socket !== webSocket) return
                    runCatching { JSONObject(text) }.getOrNull()?.let(onJson)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (socket !== webSocket) return
                    onAudio(bytes.toByteArray())
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    if (socket !== webSocket) return
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (socket !== webSocket) return
                    socket = null
                    onClosed()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (socket !== webSocket) return
                    socket = null
                    onClosed()
                }
            })
            socket = newSocket
            true
        } catch (_: Exception) {
            socket = null
            false
        }
    }

    fun sendJson(payload: JSONObject): Boolean = socket?.send(payload.toString()) ?: false

    fun sendAudio(bytes: ByteArray): Boolean {
        val current = socket ?: return false
        return current.send(bytes.toByteString(0, bytes.size))
    }

    fun disconnect() {
        val old = socket
        socket = null
        old?.close(1000, "bye")
    }
}
