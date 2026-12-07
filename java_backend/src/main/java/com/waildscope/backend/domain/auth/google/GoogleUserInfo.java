package com.waildscope.backend.domain.auth.google;

/**
 * 검증된 구글 ID Token 에서 뽑아낸 사용자 정보.
 */
public record GoogleUserInfo(
        String sub,       // 구글 고유 ID (provider_id)
        String email,
        String name,
        String picture
) {
}
