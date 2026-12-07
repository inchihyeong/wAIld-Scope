package com.waildscope.backend.domain.detection.sqs;

import com.waildscope.backend.domain.detection.dto.DetectionIngestResponse;
import com.waildscope.backend.domain.detection.dto.DetectionIngestResult;
import com.waildscope.backend.domain.detection.service.DetectionIngestService;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import tools.jackson.databind.ObjectMapper;

import java.lang.reflect.Method;
import java.util.List;
import java.util.function.Consumer;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 틀리면 사고가 나는 것 하나만 본다 — <b>메시지를 언제 지우는가</b>.
 *
 * <p>영구 오류를 안 지우면 같은 메시지가 무한히 돌아 큐가 막히고,
 * 일시 오류를 지우면 관측이 영영 사라진다. 둘 다 조용히 일어나서 더 위험하다.
 */
@ExtendWith(MockitoExtension.class)
class DetectionSqsListenerTest {

    private static final String QUEUE = "https://sqs/queue";
    private static final String VALID_BODY = """
            {"eventId":"evt-1","deviceId":"JIRI-CAM-01","species":"water_deer",
             "confidence":0.92,"lat":35.33,"lng":127.73,
             "imageKey":"observations/dev/01.jpg","detectedAt":"2026-06-15T07:49:56+09:00"}
            """;

    @Mock SqsClient sqsClient;
    @Mock DetectionIngestService ingestService;

    private Validator validator;
    private DetectionSqsListener listener;

    @BeforeEach
    void setUp() {
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            validator = factory.getValidator();
        }
        listener = new DetectionSqsListener(sqsClient, ingestService, validator,
                new ObjectMapper(), QUEUE, 20, 10);
    }

    /** private handle 을 직접 부른다. 폴링 루프까지 돌리면 스레드 타이밍에 테스트가 흔들린다. */
    private void handle(String body) throws Exception {
        Method method = DetectionSqsListener.class.getDeclaredMethod("handle", Message.class);
        method.setAccessible(true);
        method.invoke(listener, Message.builder().body(body).receiptHandle("rh-1").build());
    }

    @SuppressWarnings("unchecked")
    private void verifyDeleted() {
        verify(sqsClient).deleteMessage(any(Consumer.class));
    }

    @SuppressWarnings("unchecked")
    private void verifyNotDeleted() {
        verify(sqsClient, never()).deleteMessage(any(Consumer.class));
        verify(sqsClient, never()).deleteMessage(any(DeleteMessageRequest.class));
    }

    private void givenIngestResult(DetectionIngestResult result) {
        given(ingestService.ingest(any()))
                .willReturn(DetectionIngestResponse.of(List.of(result)));
    }

    @Test
    @DisplayName("저장 성공하면 메시지를 지운다")
    void deletesOnSuccess() throws Exception {
        givenIngestResult(DetectionIngestResult.created("evt-1", 100L));

        handle(VALID_BODY);

        verifyDeleted();
    }

    /** 재시도해도 같은 결과다. 안 지우면 같은 메시지가 무한히 돌아 큐가 막힌다. */
    @Test
    @DisplayName("미등록 장치(영구 오류)는 지운다")
    void deletesOnPermanentError() throws Exception {
        givenIngestResult(DetectionIngestResult.rejected("evt-1", "DEVICE_NOT_REGISTERED", "unknown"));

        handle(VALID_BODY);

        verifyDeleted();
    }

    /** ★ 여기서 지우면 관측이 영영 사라진다. 재배달로 복구를 노려야 한다. */
    @Test
    @DisplayName("일시 오류(INTERNAL_ERROR)는 지우지 않는다 — 재배달 대상")
    void keepsOnTransientError() throws Exception {
        givenIngestResult(DetectionIngestResult.rejected("evt-1", "INTERNAL_ERROR", "db down"));

        handle(VALID_BODY);

        verifyNotDeleted();
    }

    @Test
    @DisplayName("본문이 깨졌으면 저장을 시도하지 않고 지운다")
    void deletesOnParseFailure() throws Exception {
        handle("not-json{{{");

        verify(ingestService, never()).ingest(any());
        verifyDeleted();
    }

    /**
     * SQS 경로에는 스프링 MVC 의 @Valid 가 없다.
     * 직접 검증하지 않으면 필수 필드가 빠진 메시지가 그대로 DB 까지 내려간다.
     */
    @Test
    @DisplayName("필수 필드가 빠지면 저장하지 않고 지운다")
    void deletesOnValidationFailure() throws Exception {
        handle("""
                {"eventId":"evt-1","deviceId":"JIRI-CAM-01",
                 "lat":35.33,"lng":127.73,"imageKey":"observations/dev/01.jpg",
                 "detectedAt":"2026-06-15T07:49:56+09:00"}
                """);   // species, confidence 누락

        verify(ingestService, never()).ingest(any());
        verifyDeleted();
    }
}
