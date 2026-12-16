package com.example.translator.signal

import com.example.translator.core.RoomConfig
import com.example.translator.core.SignalEnvelope
import com.example.translator.core.TranslatePayload
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * 极简 WebSocket 信令客户端。
 * 约定：加入房间后发 {"type":"join","room":..,"from":..}；
 * 收到对方译文后从 payload 解析出 TranslatePayload，经 flow 交给流水线播放。
 * 服务端见 server/index.js（Node + ws，约 40 行）。
 */
class SignalingClient(
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
) {
    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    private var socket: WebSocket? = null

    private val _incoming = MutableSharedFlow<TranslatePayload>(extraBufferCapacity = 16)
    val incoming: SharedFlow<TranslatePayload> = _incoming.asSharedFlow()

    private val _connectionState = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val connectionState: SharedFlow<String> = _connectionState.asSharedFlow()

    fun connect(config: RoomConfig) {
        val request = Request.Builder().url(config.serverUrl).build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                _connectionState.tryEmit("已连接信令服务器")
                ws.send(json.encodeToString(SignalEnvelope("join", config.roomId, config.selfRole)))
            }

            override fun onMessage(ws: WebSocket, text: String) {
                runCatching { json.decodeFromString<SignalEnvelope>(text) }
                    .getOrNull()
                    ?.takeIf { it.type == "translate" && it.to == config.selfRole }
                    ?.let { env ->
                        runCatching { json.decodeFromString<TranslatePayload>(env.payload) }
                            .getOrNull()
                            ?.let { _incoming.tryEmit(it) }
                    }
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                _connectionState.tryEmit("连接失败：${t.message}")
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                _connectionState.tryEmit("连接已关闭")
            }
        })
    }

    /** 把「译给对方的那句话」发到房间。对方收到后用他自己的 TTS 播放。 */
    fun sendTranslation(config: RoomConfig, payload: TranslatePayload) {
        val env = SignalEnvelope(
            type = "translate",
            room = config.roomId,
            from = config.selfRole,
            to = config.otherRole,
            payload = json.encodeToString(payload),
            ts = System.currentTimeMillis()
        )
        socket?.send(json.encodeToString(env))
    }

    fun disconnect() {
        socket?.close(1000, "bye")
        socket = null
    }
}
