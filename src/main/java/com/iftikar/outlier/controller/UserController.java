package com.iftikar.outlier.controller;

import com.iftikar.outlier.cache.ConditionalGet;
import com.iftikar.outlier.cache.ConditionalGet.Resource;
import com.iftikar.outlier.dto.DrawerUserInfoDto;
import com.iftikar.outlier.result.ApiResponse;
import com.iftikar.outlier.service.api.UserService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/users")
public class UserController {
    private final ConditionalGet conditional;
    private final UserService userService;

    public UserController(UserService userService, ConditionalGet conditional) {
        this.conditional = conditional;
        this.userService = userService;
    }

    @GetMapping("/drawer-user-info")
    ResponseEntity<ApiResponse<DrawerUserInfoDto>> getDrawerUserInfo(
            @AuthenticationPrincipal String userId
    ) {
        return conditional.read(Resource.DRAWER, userId, null, () -> {},
                () -> new ApiResponse<>("SUCCESS", "success", userService.getDrawerUserInfo(userId)));
    }
}






















