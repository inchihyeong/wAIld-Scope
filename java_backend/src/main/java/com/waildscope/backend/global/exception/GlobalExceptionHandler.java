package com.waildscope.backend.global.exception;

import com.waildscope.backend.global.common.ApiResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Void>> handleBusiness(BusinessException e) {
        ErrorCode code = e.getErrorCode();
        return ResponseEntity.status(code.getStatus())
                .body(ApiResponse.error(code, e.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(err -> err.getField() + ": " + err.getDefaultMessage())
                .orElse(ErrorCode.INVALID_INPUT.getMessage());
        return ResponseEntity.status(ErrorCode.INVALID_INPUT.getStatus())
                .body(ApiResponse.error(ErrorCode.INVALID_INPUT, message));
    }

    /**
     * 본문 자체를 못 읽는 경우 — 깨진 JSON, 잘못된 enum 값(`"role": "ADMIN"`) 등.
     * 검증(@Valid)까지 못 가고 파싱 단계에서 터지므로 위 핸들러가 못 잡는다.
     * 이게 없으면 catch-all 로 떨어져 **잘못된 입력이 500** 이 된다 (A-7 과 같은 종류).
     * 파싱 실패 상세는 내부 구조를 드러내므로 로그로만 남긴다.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnreadable(HttpMessageNotReadableException e) {
        log.debug("요청 본문 파싱 실패", e);
        return ResponseEntity.status(ErrorCode.INVALID_INPUT.getStatus())
                .body(ApiResponse.error(ErrorCode.INVALID_INPUT));
    }

    /**
     * 경로·쿼리 파라미터의 타입이 안 맞는 경우 — {@code /devices/pi/token} 처럼 enum 대소문자가
     * 틀렸거나 숫자 자리에 글자가 온 경우다. 컨트롤러에 들어가기 전이라 위 핸들러들이 못 잡고,
     * 없으면 <b>잘못된 입력이 500</b> 이 된다 (A-7·enum 파싱과 같은 종류).
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        log.debug("요청 파라미터 타입 불일치: {}", e.getName());
        return ResponseEntity.status(ErrorCode.INVALID_INPUT.getStatus())
                .body(ApiResponse.error(ErrorCode.INVALID_INPUT));
    }

    /**
     * 없는 경로. <b>catch-all 이 이걸 삼켜 404 가 전부 500 으로 나가고 있었다.</b>
     *
     * <p>스프링은 매핑이 없는 요청을 정적 리소스 핸들러로 넘기고, 거기서도 못 찾으면
     * {@link NoResourceFoundException} 을 던진다. 우리 catch-all 이 그걸 잡아
     * {@code INTERNAL_ERROR} 로 바꿔 버렸다 — <b>프론트는 경로 오타와 서버 장애를
     * 구분할 수 없고, 서버 로그에는 ERROR 가 계속 쌓인다.</b>
     *
     * <p>{@link NoHandlerFoundException} 도 같이 받는다. 설정에 따라 둘 중 어느 쪽이
     * 나올지 갈리는데, 호출자 입장에서는 결과가 같아야 한다.
     *
     * <p>스택트레이스를 남기지 않는다. 봇·스캐너가 없는 경로를 계속 두드리는 게 정상이라
     * 그때마다 ERROR 를 찍으면 진짜 오류가 묻힌다.
     */
    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<ApiResponse<Void>> handleNotFound(Exception e) {
        log.debug("없는 경로: {}", e.getMessage());
        return ResponseEntity.status(ErrorCode.ENDPOINT_NOT_FOUND.getStatus())
                .body(ApiResponse.error(ErrorCode.ENDPOINT_NOT_FOUND));
    }

    /**
     * 경로는 있는데 HTTP 메서드가 다른 경우 (예: {@code DELETE /robots}).
     * 이것도 catch-all 에 걸려 500 이 나가고 있었다.
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotAllowed(
            HttpRequestMethodNotSupportedException e) {
        log.debug("지원하지 않는 메서드: {}", e.getMessage());
        return ResponseEntity.status(ErrorCode.METHOD_NOT_ALLOWED.getStatus())
                .body(ApiResponse.error(ErrorCode.METHOD_NOT_ALLOWED));
    }

    /**
     * 처리되지 않은 예외. 이게 없으면 스프링 기본 에러 응답이 나가면서
     * {success, data, error} 봉투가 깨진다.
     * 원인은 로그로만 남기고 클라이언트에는 노출하지 않는다.
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception e) {
        log.error("처리되지 않은 예외", e);
        return ResponseEntity.status(ErrorCode.INTERNAL_ERROR.getStatus())
                .body(ApiResponse.error(ErrorCode.INTERNAL_ERROR));
    }
}
