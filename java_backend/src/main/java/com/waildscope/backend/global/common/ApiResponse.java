package com.waildscope.backend.global.common;

import com.waildscope.backend.global.exception.ErrorCode;

/**
 * 모든 API 응답을 감싸는 공통 포맷. 정본은 docs/API_SPEC.md 0.1.
 * <p>
 * 성공: {@code { "success": true,  "data": {...}, "error": null }}<br>
 * 실패: {@code { "success": false, "data": null,  "error": { "code": "...", "message": "..." } }}
 * <p>
 * 클라이언트는 {@code error.code} 로 분기하고 {@code error.message} 를 그대로 노출한다.
 */
public record ApiResponse<T>(boolean success, T data, ErrorBody error) {

    public record ErrorBody(String code, String message) {
    }

    public static <T> ApiResponse<T> success(T data) {
        return new ApiResponse<>(true, data, null);
    }

    public static <T> ApiResponse<T> error(ErrorCode errorCode) {
        return error(errorCode, errorCode.getMessage());
    }

    public static <T> ApiResponse<T> error(ErrorCode errorCode, String message) {
        return new ApiResponse<>(false, null, new ErrorBody(errorCode.name(), message));
    }
}
