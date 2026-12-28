package com.iftikar.outlier.service.api;

import com.iftikar.outlier.dto.PostFeedResponse;

public interface PostFeedService {

    PostFeedResponse profile(String userId, String authorId, String cursor, int size);

    PostFeedResponse getFeed(
            String userId,
            String cursor,
            int size
    );
}