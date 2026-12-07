package com.waildscope.backend.global.exception;

import lombok.Getter;

/**
 * 에러 코드를 가진 예외. HTTP 상태는 {@link ErrorCode} 가 정한다.
 * <p>
 * 기본 메시지로 충분하면 {@code new BusinessException(ROBOT_NOT_FOUND)},
 * 상황을 더 좁혀 알려주고 싶으면 메시지를 함께 넘긴다.
 */
@Getter
public class BusinessException extends RuntimeException {

    private final ErrorCode errorCode;

    public BusinessException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    public BusinessException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }
}
