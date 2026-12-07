package com.waildscope.backend.domain.user.vo;

public enum AuthProvider {

    GOOGLE,

    /**
     * 아이디/비밀번호 계정 (데모·시연용).
     *
     * <p><b>일반 가입 경로가 아니다.</b> 서버에 회원가입 API 가 없고 이 계정은 DB 에 직접
     * 넣어야 생긴다 ({@code docs/migrate_rds_20260805b.sql}). 시연 자리에서 구글 계정 없이도
     * 화면을 볼 수 있게 하려고 열어 둔 경로다.
     *
     * <p>⚠️ <b>로그인 가능 여부를 정하는 것은 이 값이 아니라 {@code users.password_hash} 의
     * 존재</b>다. 구글 계정은 그 컬럼이 전부 NULL 이라 비밀번호 경로가 원천적으로 닫혀 있다.
     */
    LOCAL
}
