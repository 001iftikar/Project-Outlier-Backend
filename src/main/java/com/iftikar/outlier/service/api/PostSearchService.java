package com.iftikar.outlier.service.api;

import com.iftikar.outlier.dto.PostSearchResponse;

public interface PostSearchService {

    void validatePage(String query, String cursor, String fallbackCursor, int size);

    PostSearchResponse searchPosts(
            String currentUserId,
            String query,
            String cursor,
            String matchedTechStackInsteadCursor,
            int size
    );
}
