package com.iftikar.outlier.chat;

import com.iftikar.outlier.result.ApiException;
import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

@Component
public class ChatSocket extends TextWebSocketHandler {
    record Command(String type, String peerId, UUID clientId, String text, Long messageId) {}
    record Event(String type, Object data) {}
    record Failure(String code, String message, UUID clientId) {}
    private static final CloseStatus EXPIRED = new CloseStatus(4001, "Refresh access token");
    private final ChatService chat;
    private final ObjectMapper json;
    private final Map<String,Set<Connection>> users = new ConcurrentHashMap<>();
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1);

    ChatSocket(ChatService chat, ObjectMapper json) {
        this.chat = chat;
        this.json = json;
        timer.setRemoveOnCancelPolicy(true);
    }

    private static final class Connection {
        final WebSocketSession socket;
        final String user;
        final long expiry;
        volatile ScheduledFuture<?> timeout;
        long window = System.nanoTime();
        int count;

        Connection(WebSocketSession session) {
            socket = new ConcurrentWebSocketSessionDecorator(session, 10000, 256 * 1024);
            user = Objects.requireNonNull(session.getPrincipal()).getName();
            expiry = (long) session.getAttributes().get("expiresAt");
        }

        boolean limited() {
            if (System.nanoTime() - window >= TimeUnit.SECONDS.toNanos(10)) {
                window = System.nanoTime();
                count = 0;
            }
            return ++count > 50;
        }
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws IOException {
        session.setTextMessageSizeLimit(32768);
        Connection c = new Connection(session);
        try {
            chat.person(c.user);
        } catch (ApiException e) {
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        session.getAttributes().put("connection", c);
        users.compute(c.user, (id,set) -> {
            if (set == null) set = ConcurrentHashMap.newKeySet();
            set.add(c);
            return set;
        });
        c.timeout = timer.schedule(() -> close(c, EXPIRED), c.expiry-System.currentTimeMillis(),
                TimeUnit.MILLISECONDS);
        write(c, new Event("READY", Map.of("userId",c.user,"expiresAt",c.expiry)));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage frame) {
        Connection c = (Connection) session.getAttributes().get("connection");
        if (c == null) return;
        if (c.expiry <= System.currentTimeMillis()) { close(c,EXPIRED); return; }
        if (c.limited()) { close(c,CloseStatus.POLICY_VIOLATION); return; }
        UUID id = null;
        try {
            Command cmd = json.readValue(frame.getPayload(), Command.class);
            if (cmd == null || cmd.type == null) throw ChatService.invalid("Missing command");
            id = cmd.clientId;
            switch (cmd.type) {
                case "SEND" -> {
                    var saved = chat.send(c.user, cmd.peerId, id, cmd.text);
                    // The service transaction has committed. Echo is the persistence acknowledgement.
                    Event event = new Event("MESSAGE", saved.message());
                    if (saved.created()) {
                        publish(c.user,event);
                        publish(cmd.peerId,event);
                    } else write(c,event);
                }
                case "READ" -> {
                    var event = new Event("READ", chat.read(c.user,cmd.peerId,cmd.messageId));
                    publish(c.user,event);
                    publish(cmd.peerId,event);
                }
                default -> throw ChatService.invalid("Unknown command");
            }
        } catch (ApiException ex) {
            write(c,new Event("ERROR",new Failure(ex.getCode(),ex.getMessage(),id)));
        } catch (JacksonException ex) {
            write(c,new Event("ERROR",new Failure("INVALID_CHAT_REQUEST","Malformed command",id)));
        } catch (RuntimeException ex) {
            LoggerFactory.getLogger(ChatSocket.class).error("Chat command failed",ex);
            write(c,new Event("ERROR",new Failure("SERVER_ERROR","Retry later",id)));
        }
    }

    private void publish(String user, Event event) {
        for (Connection c : users.getOrDefault(user, Set.of())) write(c,event);
    }

    private void write(Connection c, Event event) {
        if (System.currentTimeMillis() >= c.expiry) { close(c,EXPIRED); return; }
        try {
            c.socket.sendMessage(new TextMessage(json.writeValueAsString(event)));
        } catch (IOException | RuntimeException e) {
            close(c, CloseStatus.SERVER_ERROR);
        }
    }

    private void remove(Connection c) {
        if (c.timeout != null) c.timeout.cancel(false);
        users.computeIfPresent(c.user,(id,set) -> {
            set.remove(c);
            return set.isEmpty() ? null : set;
        });
    }

    private void close(Connection c, CloseStatus status) {
        remove(c);
        try { c.socket.close(status); } catch (IOException ignored) { }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Connection c = (Connection) session.getAttributes().get("connection");
        if (c != null) remove(c);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable error) throws IOException {
        session.close(CloseStatus.SERVER_ERROR);
    }

    @PreDestroy
    void shutdown() {
        timer.shutdownNow();
        users.values().forEach(set -> set.forEach(c -> close(c,CloseStatus.GOING_AWAY)));
    }
}
