package com.iftikar.outlier.core.network.chat

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.*
import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import io.ktor.websocket.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

@Serializable data class Peer(val id: String, val username: String, val name: String)
@Serializable data class ChatMessage(
    val id: Long, val senderId: String, val recipientId: String,
    val clientId: String, val text: String, val sentAt: Long
)
@Serializable data class ChatPage<T>(val items: List<T>, val nextCursor: Long? = null)
@Serializable data class InboxItem(
    val peer: Peer, val lastMessage: ChatMessage, val unreadCount: Long,
    val myReadId: Long, val peerReadId: Long
)
@Serializable data class History(
    val peer: Peer, val myReadId: Long, val peerReadId: Long, val messages: ChatPage<ChatMessage>
)
@Serializable data class Receipt(val readerId: String, val peerId: String, val messageId: Long)
@Serializable data class Ready(val userId: String, val expiresAt: Long)
@Serializable data class Failure(val code: String, val message: String, val clientId: String? = null)
@Serializable private data class WireEvent(val type: String, val data: JsonObject)
@Serializable private data class Envelope<T>(val code: String, val data: T? = null)
@Serializable data class Pending(
    val peerId: String, val text: String, val clientId: String = UUID.randomUUID().toString()
)

sealed interface ChatEvent {
    data class Connected(val value: Ready) : ChatEvent
    data class Message(val value: ChatMessage) : ChatEvent
    data class Read(val value: Receipt) : ChatEvent
    data class Error(val value: Failure) : ChatEvent
}

// One instance per signed-in account. The caller owns mainClient.
class OutlierChat(
    private val mainClient: HttpClient,
    private val socketUrl: String = "wss://project-outlier-backend.onrender.com/api/v1/ws/chat"
) : AutoCloseable {
    private val json = Json { ignoreUnknownKeys = true }
    private val wsClient = HttpClient(OkHttp) {
        install(WebSockets)
        engine { config { pingInterval(25, TimeUnit.SECONDS) } }
    }
    private val running = Mutex()
    private val active = MutableStateFlow<DefaultClientWebSocketSession?>(null)
    private val _ready = MutableStateFlow<Ready?>(null)
    val ready = _ready.asStateFlow()

    suspend fun inbox(before: Long? = null, size: Int = 30): ChatPage<InboxItem> =
        fetch("chats", before, null, size)

    suspend fun history(peerId: String, before: Long? = null, after: Long? = null,
                        size: Int = 30): History {
        require(before == null || after == null)
        return fetch("chats/${UUID.fromString(peerId)}/messages", before, after, size)
    }

    private suspend inline fun <reified T> fetch(path: String, before: Long?, after: Long?, size: Int): T {
        val response = mainClient.get(path) {
            parameter("size", size)
            before?.let { parameter("before", it) }
            after?.let { parameter("after", it) }
        }
        if (!response.status.isSuccess()) throw IOException("Chat HTTP ${response.status.value}")
        val body = json.decodeFromString<Envelope<T>>(response.bodyAsText())
        return body.data ?: throw IOException(body.code)
    }

    // Suspends for one connection. Cancel the caller on logout or when leaving foreground.
    suspend fun listen(token: String, onEvent: suspend (ChatEvent) -> Unit): Int? = running.withLock {
        var code: Int? = null
        try {
            wsClient.webSocket(urlString = socketUrl, request = { bearerAuth(token) }) {
                for (frame in incoming) {
                    if (frame !is Frame.Text) continue
                    val event = json.decodeFromString<WireEvent>(frame.readText())
                    val data = event.data
                    when (event.type) {
                        "READY" -> {
                            val info = json.decodeFromJsonElement<Ready>(data)
                            active.value = this
                            _ready.value = info
                            onEvent(ChatEvent.Connected(info))
                        }
                        "MESSAGE" -> onEvent(ChatEvent.Message(json.decodeFromJsonElement(data)))
                        "READ" -> onEvent(ChatEvent.Read(json.decodeFromJsonElement(data)))
                        "ERROR" -> onEvent(ChatEvent.Error(json.decodeFromJsonElement(data)))
                    }
                }
                code = closeReason.await()?.code?.toInt()
            }
        } finally {
            active.value = null
            _ready.value = null
        }
        code
    }

    suspend fun send(item: Pending) {
        require(item.text.isNotBlank() && item.text.length <= 4000)
        write(buildJsonObject {
            put("type","SEND")
            put("peerId",item.peerId)
            put("clientId",item.clientId)
            put("text",item.text)
        })
    }

    suspend fun read(peerId: String, incomingId: Long) {
        write(buildJsonObject {
            put("type","READ")
            put("peerId",peerId)
            put("messageId",incomingId)
        })
    }

    private suspend fun write(command: JsonObject) {
        val socket = active.value ?: throw IOException("Chat disconnected")
        socket.send(Frame.Text(json.encodeToString(command)))
    }

    override fun close() = wsClient.close()
}
