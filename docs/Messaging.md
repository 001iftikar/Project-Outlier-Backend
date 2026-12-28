# Outlier direct messages

Each chat connects two existing Outlier accounts. Any signed-in user can start a conversation with another user from a profile or a post. Use the author's user ID. A thread appears in both inboxes when the first message commits.

## Deploy the backend

Use Java 21 and PostgreSQL. The archive contains the backend source, Gradle wrapper and Dockerfile. Keep the existing environment variables on Render. Secrets and local build outputs are excluded. To merge manually, take these changes together.

- Add `org.springframework.boot:spring-boot-starter-websocket` as in build.gradle.
- Copy the new `src/main/java/com/iftikar/outlier/chat/` directory and `src/main/resources/chat.sql`.
- Merge the expiry attribute in `security/JwtAuthenticationFilter.java`. Keep the existing authenticated catch-all security rule. The WebSocket handshake passes through that filter.
- Include the Dockerfile and .dockerignore changes to set wrapper permissions and exclude local secrets from the image build.

Run `./gradlew clean bootJar` or deploy the Dockerfile. Keep one running backend instance. After Hibernate initializes the existing users table, ChatConfig executes the idempotent PostgreSQL script. It creates dm_threads and dm_messages with indexes, foreign keys, and row-level security. The backend database role must own the new tables and have schema creation rights. Do not add public client policies for these tables. If using Supabase, review public schema grants and keep database credentials on the server. Deleting a user cascades to that user's conversations and messages.

## Connect Android

1. In your networking module, keep the Kotlin serialization plugin, Ktor OkHttp, coroutines and kotlinx-serialization-json. Add the WebSockets artifact using the same version as the other Ktor artifacts. The example was built with Ktor 3.3.3.

```kotlin
implementation("io.ktor:ktor-client-websockets:$ktorVersion")
```

2. Copy OutlierChat.kt into your networking module. Use your existing Hilt `@Named("MainClient")` for authenticated REST requests. Its base URL must end in `/api/v1/`. The helper uses relative paths. It owns a separate OkHttp WebSocket client with a 25-second ping interval and passes the access token on the initial upgrade. Avoid logging chat bodies and credentials. Disable LogLevel.ALL on both existing clients.
3. Create one OutlierChat(mainClient) per signed-in session in a session owner or shared ViewModel. Do not start one socket per LazyColumn item or tab. Connect from the signed-in root while the app is foregrounded, so the inbox can update while viewing Home. Cancel and join the listening job before calling chat.close() on logout. Discard account-specific state and cached credentials before switching users.
4. Open a chat with `post.postAuthor.id` or `inboxItem.peer.id`. Use the ID returned by READY as your own ID. Never transmit a sender ID.

### Connection loop

Use a single coroutine in the session owner. The following wiring assumes chat and sessionManager are available there. Supply a suspending event handler that updates your repository or StateFlow. Keep it short and launch longer history requests separately in the same account scope.

```kotlin
suspend fun runChat(onEvent: suspend (ChatEvent) -> Unit) {
    var waitMs = 1_000L
    while (currentCoroutineContext().isActive) {
        try {
            // A protected request gives MainClient a chance to refresh an expired JWT.
            chat.inbox(size = 1)
            val token = sessionManager.getAccessToken() ?: return
            val code = chat.listen(token) { event ->
                if (event is ChatEvent.Connected) waitMs = 1_000L
                onEvent(event)
            }
            if (code == 1008) return // surface policy failure to the UI
            if (code == 4001) continue // recheck auth on the next iteration
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Report offline state. Stop on permanent auth failure in your session owner.
        }
        delay(waitMs + kotlin.random.Random.nextLong(500))
        waitMs = (waitMs * 2).coerceAtMost(30_000L)
    }
}
```

Import kotlinx.coroutines.*. Launch this from repeatOnLifecycle(Lifecycle.State.STARTED) on the signed-in root. Your auth layer must clear the signed-in state when refresh is rejected, so a permanently invalid session exits the loop. A rejected upgrade may throw before there is a close code. Reuse the existing refresh flow through POST auth/refresh-token and update SessionManager. Do not send refresh tokens over the socket.

### Inbox, messages and read state

- On Connected, load `chat.inbox()` and merge by peer.id. Sort by lastMessage.id descending. For the next page pass `before = page.nextCursor` only when non-null. A null nextCursor means stop. A new message can move an existing conversation to the top.
- On opening a thread, call `chat.history(peerId)`. Reverse the newest-first page for a normal chronological LazyColumn. Load older pages with `before = history.messages.nextCursor`. Preserve scroll position when prepending. The peer is returned even when history is empty.
- On reconnect, start with the last confirmed server ID saved for that conversation before reconnect. Call `chat.history(peerId, after = lastId)` and follow nextCursor as after until null. This direction returns oldest missed messages first. If you have no local history, request the latest page. Refresh other cached conversations on open. IDs are global and can skip numbers.
- Merge live and REST messages by server id and sort by id. Keep listening while fetching history. Buffer events during the initial snapshot or merge them instead of overwriting current state. Do not advance your recovery cursor past an unfinished sync. Reconcile unread totals against the inbox after reconnect.
- To send, construct `val pending = Pending(peerId, draft.trim())` once. Persist it under your account, display it immediately, then call `chat.send(pending)` from a coroutine when ready. On a failed write or missing acknowledgement, retry the same Pending including its clientId. Never regenerate the UUID for a retry. Match your own echoed MESSAGE by senderId and clientId, replace the pending bubble and save the server id. A successful socket write alone does not confirm persistence.
- For a MESSAGE, derive the other account as `if (message.senderId == myId) message.recipientId else message.senderId`. Increment unread only for previously unseen incoming messages beyond myReadId. On a visible, focused thread, call `chat.read(peerId, latestVisibleIncoming.id)` when the latest visible incoming ID advances. Batch rapid scroll changes. Never acknowledge outgoing messages as read.
- For a READ from the other user, show Seen on your messages with id <= messageId. For READ from another device of your own account, update your own read position. Merge using max. History and inbox include both positions. Zero means no read acknowledgement.
- On ERROR, inspect code and clientId. Mark invalid submissions failed. Retry temporary server failures with the same clientId. One active client can have several outstanding sends.

## Wire protocol

Authenticated requests use `Authorization: Bearer <access JWT>`. Use TLS in production. The single socket uses ordinary JSON text frames without STOMP or subscriptions.

| Transport | Path | Result |
|---|---|---|
| WSS | wss://project-outlier-backend.onrender.com/api/v1/ws/chat | READY then live events |
| GET | /api/v1/chats?size=30&before=100 | ApiResponse with data containing items and nextCursor |
| GET | /api/v1/chats/{peerId}/messages?size=30 | ApiResponse with data containing peer, myReadId, peerReadId and messages |
| GET | /api/v1/chats/{peerId}/messages?before=100 | Older messages, newest first |
| GET | /api/v1/chats/{peerId}/messages?after=100 | Newer messages, oldest first |

Omit unused cursors. Both bounds are exclusive and positive. Use one direction per request, size 1–100, default 30. Timestamps are Unix milliseconds. A thread is identified by the peer relative to the authenticated account.

Example frames, one JSON object per frame, with abbreviated user IDs for readability. Replace A and B with actual user UUIDs.

```json
{"type":"READY","data":{"userId":"A","expiresAt":1800000900000}}
{"type":"SEND","peerId":"B","clientId":"944fb9df-d430-4505-8951-671cd5052bd9","text":"Can you share the repository?"}
{"type":"MESSAGE","data":{"id":81,"senderId":"A","recipientId":"B","clientId":"944fb9df-d430-4505-8951-671cd5052bd9","text":"Can you share the repository?","sentAt":1800000000000}}
{"type":"READ","peerId":"A","messageId":81}
{"type":"READ","data":{"readerId":"B","peerId":"A","messageId":81}}
{"type":"ERROR","data":{"code":"INVALID_CHAT_REQUEST","message":"Unknown incoming message","clientId":null}}
```

A sends SEND. B sends the READ command. The server emits the other frames. MESSAGE confirms database persistence, not recipient delivery. READ confirms the recipient client acknowledged a message. A repeated identical SEND returns the original message to the retrying connection. A reused clientId with changed text or recipient gives CLIENT_ID_CONFLICT. Other codes include USER_NOT_FOUND, INVALID_CHAT_REQUEST and SERVER_ERROR. A malformed frame may lack a correlation ID.

Limits are 4,000 UTF-16 units per nonblank message, 32 KiB per incoming frame and 50 commands per connection per 10 seconds. A rejected handshake returns HTTP 401 for missing, invalid, expired or refresh tokens. An established socket closes with 4001 at access expiry. Policy violations use 1008.

## Verify locally

Use a disposable local PostgreSQL database and a local test signing secret. Set the normal application variables, including DATABASE_URL in the form jdbc:postgresql://127.0.0.1:5432/outlier_test, DATABASE_USERNAME, DATABASE_PASSWORD, a JWT_SECRET of at least 32 random bytes, and PORT=18080. Use test configuration for the existing external integrations. Run the server, then in a second shell with the same environment run

```sh
python -m venv /tmp/outlier-chat-test
source /tmp/outlier-chat-test/bin/activate
python -m pip install 'psycopg[binary]>=3.2,<4' 'websockets>=15,<17'
python tests/chat.py
```

The test creates three temporary accounts and cleans up their rows. It exercises authentication, access expiry, concurrent retries, read isolation, unread counts, pagination and offline recovery. Never use production credentials for this test.

## Deployment boundaries

This version supports private one-to-one text chats. Online delivery is in-process and best effort. PostgreSQL is the durable source of truth. Use one replica until adding a cross-instance event bus and a reliable publication mechanism. Closed apps catch up on reconnect. Push notifications, attachments, group chat, blocking, and end-to-end encryption are outside this version. Messages are readable by the database owner. Before public launch, consider account-level abuse controls and a retention policy.
