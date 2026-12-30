package com.iftikar.outlier.chat;

import com.iftikar.outlier.result.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class ChatService {
    public record Person(String id, String username, String name) {}
    public record Message(long id, String senderId, String recipientId, UUID clientId,
                          String text, long sentAt) {}
    public record Receipt(String readerId, String peerId, long messageId) {}
    public record ThreadView(Person peer, Message lastMessage, long unreadCount,
                             long myReadId, long peerReadId) {}
    public record Page<T>(List<T> items, Long nextCursor) {}
    public record History(Person peer, long myReadId, long peerReadId, Page<Message> messages) {}
    record Saved(Message message, boolean created) {}
    private record Pair(String low, String high) {
        static Pair of(String me, String peer) {
            return me.compareTo(peer) < 0 ? new Pair(me, peer) : new Pair(peer, me);
        }
    }

    private final JdbcTemplate db;
    public ChatService(JdbcTemplate db) { this.db = db; }

    private static final RowMapper<Message> MESSAGE = (rs, i) -> new Message(
            rs.getLong("id"), rs.getString("sender_id"), rs.getString("recipient_id"),
            rs.getObject("client_id", UUID.class), rs.getString("body"),
            rs.getTimestamp("sent_at").getTime());

    static ApiException invalid(String reason) {
        return new ApiException("INVALID_CHAT_REQUEST", reason, HttpStatus.BAD_REQUEST);
    }

    Person person(String id) {
        return db.query("SELECT id, username, name FROM users WHERE id=?",
                (rs,i) -> new Person(rs.getString(1), rs.getString(2), rs.getString(3)), id)
                .stream().findFirst().orElseThrow(() ->
                        new ApiException("USER_NOT_FOUND", "User unavailable", HttpStatus.NOT_FOUND));
    }

    private Person peer(String me, String id) {
        if (id == null || id.isBlank() || id.length() > 255 || id.equals(me) || id.contains("\0"))
            throw invalid("Specify a different user");
        return person(id);
    }

    @Transactional
    public Saved send(String me, String to, UUID clientId, String text) {
        if (clientId == null || text == null || text.isBlank() || text.length() > 4000 || text.contains("\0"))
            throw invalid("Provide clientId and 1 to 4000 characters of text");
        person(me);
        peer(me, to);
        Pair p = Pair.of(me, to);
        // Serialize writers for this pair before allocating an ID, including the first send.
        db.update("INSERT INTO dm_threads(low_id, high_id) VALUES (?,?) ON CONFLICT DO NOTHING",
                p.low, p.high);
        db.queryForObject("SELECT 1 FROM dm_threads WHERE low_id=? AND high_id=? FOR UPDATE",
                Integer.class, p.low, p.high);
        var added = db.query("""
                INSERT INTO dm_messages(sender_id,recipient_id,client_id,body) VALUES (?,?,?,?)
                ON CONFLICT (sender_id,client_id) DO NOTHING RETURNING *
                """, MESSAGE, me, to, clientId, text);
        if (added.isEmpty()) {
            var old = db.queryForObject("SELECT * FROM dm_messages WHERE sender_id=? AND client_id=?",
                    MESSAGE, me, clientId);
            if (!old.recipientId.equals(to) || !old.text.equals(text))
                throw new ApiException("CLIENT_ID_CONFLICT", "Use a new clientId", HttpStatus.CONFLICT);
            return new Saved(old, false);
        }
        var message = added.getFirst();
        db.update("UPDATE dm_threads SET last_id=? WHERE low_id=? AND high_id=?",
                message.id, p.low, p.high);
        return new Saved(message, true);
    }

    @Transactional
    public Receipt read(String me, String peerId, Long id) {
        if (id == null || id <= 0) throw invalid("Specify an incoming messageId");
        peer(me, peerId);
        Pair p = Pair.of(me, peerId);
        String column = me.equals(p.low) ? "low_read" : "high_read";
        var result = db.query("UPDATE dm_threads SET " + column + "=greatest(" + column +
                ",?) WHERE low_id=? AND high_id=? AND EXISTS (SELECT 1 FROM dm_messages " +
                "WHERE id=? AND recipient_id=? AND sender_id=?) RETURNING " + column,
                (rs,i) -> rs.getLong(1), id, p.low, p.high, id, me, peerId);
        if (result.isEmpty()) throw invalid("Unknown incoming message");
        return new Receipt(me, peerId, result.getFirst());
    }

    static void validate(int size, Long cursor) {
        if (size < 1 || size > 100 || (cursor != null && cursor <= 0))
            throw invalid("Size must be 1 to 100 and cursors must be positive");
    }

    @Transactional(readOnly = true)
    public Page<ThreadView> inbox(String me, Long before, int size) {
        validate(size, before);
        var rows = db.query("""
                WITH mine AS (
                    SELECT high_id peer, last_id, low_read mine, high_read theirs FROM dm_threads WHERE low_id=?
                    UNION ALL
                    SELECT low_id peer, last_id, high_read mine, low_read theirs FROM dm_threads WHERE high_id=?
                )
                SELECT m.*, u.id peer_id, u.username, u.name, t.mine, t.theirs,
                    (SELECT count(*) FROM dm_messages x WHERE x.sender_id=t.peer
                     AND x.recipient_id=? AND x.id>t.mine) unread
                FROM mine t JOIN users u ON u.id=t.peer JOIN dm_messages m ON m.id=t.last_id
                WHERE t.last_id < ? ORDER BY t.last_id DESC LIMIT ?
                """, (rs,i) -> new ThreadView(new Person(rs.getString("peer_id"),
                        rs.getString("username"), rs.getString("name")), MESSAGE.mapRow(rs,i),
                        rs.getLong("unread"), rs.getLong("mine"), rs.getLong("theirs")),
                me, me, me, before == null ? Long.MAX_VALUE : before, size+1);
        return rows.size() > size ? new Page<>(rows.subList(0,size), rows.get(size-1).lastMessage.id)
                : new Page<>(rows,null);
    }

    Person validateHistory(String me, String other, Long before, Long after, int size) {
        if (before != null && after != null) throw invalid("Choose one cursor direction");
        validate(size, before == null ? after : before);
        return peer(me, other);
    }

    @Transactional(readOnly = true)
    public History history(String me, String other, Long before, Long after, int size) {
        Person user = validateHistory(me, other, before, after, size);
        Pair p = Pair.of(me, other);
        var reads = db.query("SELECT low_read,high_read FROM dm_threads WHERE low_id=? AND high_id=?",
                (rs,i) -> new long[]{rs.getLong(1),rs.getLong(2)}, p.low,p.high)
                .stream().findFirst().orElse(new long[2]);
        int mine = me.equals(p.low) ? 0 : 1;
        String direction = after == null ? "< ? ORDER BY id DESC" : "> ? ORDER BY id ASC";
        long boundary = after != null ? after : before == null ? Long.MAX_VALUE : before;
        var rows = db.query("""
                SELECT * FROM dm_messages WHERE ((sender_id=? AND recipient_id=?)
                OR (sender_id=? AND recipient_id=?)) AND id
                """ + direction + " LIMIT ?", MESSAGE, me,other,other,me,boundary,size+1);
        Page<Message> page = rows.size() > size ?
                new Page<>(rows.subList(0,size), rows.get(size-1).id) : new Page<>(rows,null);
        return new History(user, reads[mine], reads[1-mine], page);
    }
}
