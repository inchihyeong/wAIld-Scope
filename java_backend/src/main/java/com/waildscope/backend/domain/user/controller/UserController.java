package com.waildscope.backend.domain.user.controller;

import com.waildscope.backend.domain.user.dto.UserResponse;
import com.waildscope.backend.domain.user.service.UserService;
import com.waildscope.backend.global.common.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/users")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;

    /** 내 정보 조회 — JwtAuthenticationFilter 가 principal 에 userId(Long)를 넣어준다. */
    @GetMapping("/me")
    public ApiResponse<UserResponse> me(@AuthenticationPrincipal Long userId) {
        return ApiResponse.success(UserResponse.from(userService.getById(userId)));
    }
}
