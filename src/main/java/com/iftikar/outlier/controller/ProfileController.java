package com.iftikar.outlier.controller;

import com.iftikar.outlier.cache.ConditionalGet;
import com.iftikar.outlier.cache.ConditionalGet.Resource;
import com.iftikar.outlier.dto.PostFeedResponse;
import com.iftikar.outlier.entity.User;
import com.iftikar.outlier.repository.*;
import com.iftikar.outlier.result.*;
import com.iftikar.outlier.service.api.PostFeedService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/profiles")
public class ProfileController {
    private final ConditionalGet conditional;
    private final UserRepository users;
    private final PostRepository posts;
    private final UserTechnologyRepository technologies;
    private final PostFeedService feed;

    public record Profile(String id, String name, String username, boolean own,
                          List<String> techStack, long count, PostFeedResponse projects) {}

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<Profile>> profile(@AuthenticationPrincipal String viewer,
            @PathVariable String id, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "18") int size) {
        String author = "me".equals(id) ? viewer : id;
        return conditional.read(Resource.PROFILE, viewer, author, () -> {
            requireAuthor(author);
            feed.validatePage(cursor, size);
        }, () -> load(viewer, author, cursor, size), cursor, size);
    }

    private User requireAuthor(String author) {
        return users.findById(author).orElseThrow(() ->
                new ApiException("USER_NOT_FOUND", "Profile unavailable", HttpStatus.NOT_FOUND));
    }

    private ApiResponse<Profile> load(String viewer, String author, String cursor, int size) {
        var user = requireAuthor(author);
        var stack = technologies.findTechnologiesByUserIds(List.of(author)).stream()
                .map(UserTechnologyRepository.UserTechnologyProjection::getTechnologyName).toList();
        // Compute like state for the viewer, even on someone else's profile.
        var projects = feed.profile(viewer, author, cursor, size);
        return new ApiResponse<>("SUCCESS", "Profile", new Profile(author, user.getName(),
                user.getUsername(), viewer.equals(author), stack, posts.countByUser_Id(author), projects));
    }
}
