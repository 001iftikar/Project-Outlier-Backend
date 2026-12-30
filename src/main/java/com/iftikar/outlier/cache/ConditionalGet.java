package com.iftikar.outlier.cache;

import com.iftikar.outlier.result.ApiException;
import com.iftikar.outlier.result.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ETag;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.function.Supplier;

@Service
public class ConditionalGet {
    public enum Resource { FEED, SEARCH, PROFILE, COMMENTS, DRAWER, INBOX, HISTORY }

    private final JdbcTemplate db;
    private final HttpServletRequest request;

    public ConditionalGet(JdbcTemplate db, HttpServletRequest request) {
        this.db = db;
        this.request = request;
    }

    // All JPA projections and JDBC reads in load must see the snapshot used for the revision.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public <T> ResponseEntity<ApiResponse<T>> read(
            Resource resource, String viewer, String target, Runnable validateMatch,
            Supplier<ApiResponse<T>> load, Object... parameters) {
        String scope = switch (resource) {
            case FEED, SEARCH, PROFILE -> "posts";
            case COMMENTS -> "comments:" + target;
            case DRAWER -> "people";
            case INBOX, HISTORY -> "chat:" + viewer;
        };
        String revision = db.query("""
                SELECT p.revision, coalesce(r.revision, 0)
                FROM users u CROSS JOIN response_revisions p
                LEFT JOIN response_revisions r ON r.scope = ?
                WHERE u.id = ? AND p.scope = 'people'
                """, (rs, i) -> rs.getLong(1) + "/" + rs.getLong(2), scope, viewer)
                .stream().findFirst().orElseThrow(() ->
                        new ApiException("USER_NOT_FOUND", "User unavailable", HttpStatus.NOT_FOUND));

        ETag tag = validator(resource, viewer, target, revision, parameters);
        boolean match = Collections.list(request.getHeaders(HttpHeaders.IF_NONE_MATCH)).stream()
                .flatMap(value -> ETag.parse(value).stream())
                .anyMatch(candidate -> candidate.isWildcard() || tag.compare(candidate, false));

        // A wildcard can match even a request that never previously succeeded.
        if (match) validateMatch.run();
        return ResponseEntity.status(match ? HttpStatus.NOT_MODIFIED : HttpStatus.OK)
                .header(HttpHeaders.CACHE_CONTROL, "private, no-cache")
                .varyBy(HttpHeaders.AUTHORIZATION)
                .eTag(tag.formattedTag())
                .body(match ? null : load.get());
    }

    static ETag validator(Resource resource, String viewer, String target, String revision,
                          Object... parameters) {
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            // Change the format version when response semantics or ordering change.
            for (Object part : new Object[]{"v1", resource, viewer, target, revision}) append(hash, part);
            for (Object parameter : parameters) append(hash, parameter);
            return new ETag(HexFormat.of().formatHex(hash.digest()), true);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void append(MessageDigest hash, Object value) {
        String text = value == null ? "-" : value.toString().length() + ":" + value;
        hash.update(text.getBytes(StandardCharsets.UTF_8));
    }
}
