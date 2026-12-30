package com.iftikar.outlier.cache;

import com.iftikar.outlier.result.ApiException;
import com.iftikar.outlier.result.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static com.iftikar.outlier.cache.ConditionalGet.Resource.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConditionalGetTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final HttpServletRequest request = mock(HttpServletRequest.class);
    private final ConditionalGet reads = new ConditionalGet(db, request);
    private final AtomicInteger loads = new AtomicInteger();
    private final Runnable validation = mock(Runnable.class);

    private ResponseEntity<ApiResponse<Integer>> feed(String revision, String... conditions) {
        when(db.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<String>>any(),
                eq("posts"), eq("viewer"))).thenReturn(revision == null ? List.of() : List.of(revision));
        when(request.getHeaders(HttpHeaders.IF_NONE_MATCH))
                .thenReturn(Collections.enumeration(List.of(conditions)));
        return reads.read(FEED, "viewer", null, validation,
                () -> new ApiResponse<>("SUCCESS", "Posts", loads.incrementAndGet()), null, 20);
    }

    @Test
    void matchingValidatorsSkipAssemblyAndRetainPrivateHeaders() {
        var first = feed("1/2");
        assertEquals(200, first.getStatusCode().value());
        assertEquals(1, first.getBody().data());
        String tag = first.getHeaders().getETag();
        assertTrue(tag.matches("W/\"[0-9a-f]{64}\""));
        for (var response : List.of(feed("1/2", tag), feed("1/2", "\"old\", " + tag.substring(2)),
                feed("1/2", "\"old\"", tag), feed("1/2", "*"))) {
            assertEquals(304, response.getStatusCode().value());
            assertNull(response.getBody());
            assertEquals(tag, response.getHeaders().getETag());
            assertEquals("private, no-cache", response.getHeaders().getCacheControl());
            assertTrue(response.getHeaders().getVary().contains("Authorization"));
        }
        verify(validation, times(4)).run();
        assertEquals(1, loads.get());
    }

    @Test
    void changedRevisionReturnsNewBodyAndTag() {
        String tag = feed("1/2").getHeaders().getETag();
        var changed = feed("1/3", tag);
        assertEquals(200, changed.getStatusCode().value());
        assertEquals(2, changed.getBody().data());
        assertNotEquals(tag, changed.getHeaders().getETag());
        assertEquals(200, feed("2/2", tag).getStatusCode().value());
    }

    @Test
    void wildcardCannotSkipViewerOrResourceChecks() {
        assertThrows(ApiException.class, () -> feed(null, "*"));
        doThrow(new IllegalArgumentException()).when(validation).run();
        assertThrows(IllegalArgumentException.class, () -> feed("1/2", "*"));
        assertEquals(0, loads.get());
    }

    @Test
    void independentCursorsViewerQueryAndTargetIdentifyTheRepresentation() {
        var tag = ConditionalGet.validator(SEARCH, "a", null, "1", "#x", "ab", "c", 5);
        assertNotEquals(tag, ConditionalGet.validator(SEARCH, "b", null, "1", "#x", "ab", "c", 5));
        assertNotEquals(tag, ConditionalGet.validator(SEARCH, "a", null, "1", "#y", "ab", "c", 5));
        assertNotEquals(tag, ConditionalGet.validator(SEARCH, "a", null, "1", "#x", "a", "bc", 5));
        assertNotEquals(tag, ConditionalGet.validator(SEARCH, "a", null, "1", "#x", "ab", null, 5));
        assertNotEquals(tag, ConditionalGet.validator(SEARCH, "a", null, "1", "#x", "ab", "c", 6));
        assertNotEquals(ConditionalGet.validator(HISTORY, "a", "b", "1", null, 2),
                ConditionalGet.validator(HISTORY, "a", "c", "1", null, 2));
        assertNotEquals(ConditionalGet.validator(HISTORY, "a", "b", "1", null, 2),
                ConditionalGet.validator(HISTORY, "a", "b", "1", 2, null));
    }
}
