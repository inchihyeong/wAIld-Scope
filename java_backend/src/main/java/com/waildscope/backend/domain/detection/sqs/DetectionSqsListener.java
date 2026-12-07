package com.waildscope.backend.domain.detection.sqs;

import com.waildscope.backend.domain.detection.dto.DetectionEventRequest;
import com.waildscope.backend.domain.detection.dto.DetectionIngestResponse;
import com.waildscope.backend.domain.detection.dto.DetectionIngestResult;
import com.waildscope.backend.domain.detection.service.DetectionIngestService;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Core AI → SQS → 서버 감지 수신. 정본은 docs/CORE_AI_SYNC.md 4장.
 *
 * <p>메시지 1건 = 관측 1건이다. SQS 가 {@code ReceiveMessage} 로 최대 10건씩 묶어 가져오므로
 * 본문에 배열을 넣을 이유가 없다. <b>1건 1메시지여야 실패가 건 단위로 격리된다</b> —
 * 배열을 한 메시지에 담으면 한 건이 잘못됐을 때 나머지까지 재배달되거나 DLQ 로 간다.
 *
 * <p><b>저장 로직은 REST 경로와 공유한다.</b> {@link DetectionIngestService} 가 전송 방식을
 * 모르게 짜여 있어서 여기서는 역직렬화·검증·삭제 판단만 한다.
 * REST 엔드포인트는 수동 재적재·테스트용으로 남겨 둔다.
 *
 * <h3>삭제 규칙 — 이 클래스에서 제일 중요한 부분</h3>
 * SQS 는 삭제해야 사라진다. 안 지우면 visibility timeout 뒤 재배달되고,
 * 큐의 {@code maxReceiveCount} 를 넘기면 DLQ 로 간다. 그래서 두 오류를 갈라야 한다.
 * <ul>
 *   <li><b>영구 오류</b>(파싱 실패, 검증 실패, 미등록 장치) → 로그만 남기고 <b>삭제</b>.
 *       재시도해도 같은 결과라, 안 지우면 같은 메시지가 무한히 돌아 큐가 막힌다</li>
 *   <li><b>일시 오류</b>(DB 다운 등) → <b>삭제하지 않는다.</b> 재배달로 복구를 노린다.
 *       여기서 지우면 관측이 영영 사라진다 — 이 시스템에서 가장 비싼 사고다</li>
 * </ul>
 *
 * <p><b>중복 수신은 정상이다.</b> SQS 표준 큐는 at-least-once 라 같은 메시지가 두 번 올 수 있다.
 * {@code eventId} 가 멱등 키라 그대로 안전하고, 그래서 FIFO 큐가 필요 없다(비용·처리량 이점).
 *
 * <p>스프링이 뜨는 중에 폴링이 시작되면 아직 준비 안 된 빈을 건드릴 수 있어
 * {@link SmartLifecycle} 로 컨텍스트가 완성된 뒤에 시작하고, 종료 시 먼저 멈춘다.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.sqs.enabled", havingValue = "true")
public class DetectionSqsListener implements SmartLifecycle {

    /**
     * 같은 메시지를 이만큼 받고도 실패하면 버린다. DLQ 가 없거나 {@code maxReceiveCount} 가
     * 너무 클 때를 위한 최종 방어선이다 (DLQ 가 있으면 SQS 가 먼저 옮겨 간다).
     *
     * <p>⚠️ <b>이 값이 곧 "DB 장애를 얼마나 버티나" 다.</b> visibility timeout 이 기본 30초면
     * 5회는 약 2분 30초다 — 그보다 오래 DB 가 죽어 있으면 그동안의 관측이 버려진다.
     * 여기 걸리는 건 이미 <b>일시</b> 오류로 분류된 것들뿐이라(영구 오류는 즉시 삭제된다)
     * 원래 살릴 수 있었던 건이다.
     *
     * <p>그럼에도 5로 둔 것은 <b>의도적 선택이다</b>(2026-08-03). 버린 메시지는 본문을 통째로
     * ERROR 로 남기므로 손으로 재적재할 수 있다. 유실이 실제로 나면 이 값과 큐의
     * visibility timeout 을 같이 올릴 것.
     */
    private static final int MAX_RECEIVE_BEFORE_DROP = 5;

    private final SqsClient sqsClient;
    private final DetectionIngestService detectionIngestService;
    private final Validator validator;
    private final ObjectMapper objectMapper;

    private final String queueUrl;
    private final int waitTimeSeconds;
    private final int maxMessages;

    private volatile boolean running;
    private ExecutorService poller;

    public DetectionSqsListener(SqsClient sqsClient,
                                DetectionIngestService detectionIngestService,
                                Validator validator,
                                ObjectMapper objectMapper,
                                @Value("${app.sqs.detection-queue-url}") String queueUrl,
                                @Value("${app.sqs.wait-time-seconds:20}") int waitTimeSeconds,
                                @Value("${app.sqs.max-messages:10}") int maxMessages) {
        this.sqsClient = sqsClient;
        this.detectionIngestService = detectionIngestService;
        this.validator = validator;
        this.objectMapper = objectMapper;
        this.queueUrl = queueUrl;
        this.waitTimeSeconds = waitTimeSeconds;
        this.maxMessages = maxMessages;

    }

    @Override
    public void start() {
        running = true;
        poller = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "sqs-detection-poller");
            t.setDaemon(true);
            return t;
        });
        poller.submit(this::pollLoop);
        log.info("SQS 감지 수신 시작. queue={}", queueUrl);
    }

    @Override
    public void stop() {
        running = false;
        if (poller != null) {
            poller.shutdownNow();   // long polling 중이면 인터럽트로 깨운다
            try {
                poller.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        log.info("SQS 감지 수신 중지");
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void pollLoop() {
        while (running) {
            try {
                List<Message> messages = sqsClient.receiveMessage(b -> b
                        .queueUrl(queueUrl)
                        .maxNumberOfMessages(maxMessages)
                        // long polling. 0 으로 두면 빈 응답을 쉴 새 없이 받아 요청 비용만 나간다.
                        .waitTimeSeconds(waitTimeSeconds)
                        // 수신 횟수를 달라고 해야 채워진다. 안 물어보면 attributes 가 비어 있어
                        // 독이 든 메시지를 몇 번째 받는 중인지 알 수 없다.
                        .messageSystemAttributeNames(
                                MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT)).messages();

                // 빈 응답은 찍지 않는다. long polling 이라 평상시에도 20초마다 빈 배열이 오는데
                // 그걸 로그로 남기면 아무 일도 안 일어난 로그가 하루 4천 줄 쌓여
                // 정작 감지가 들어온 줄이 묻힌다.
                if (!messages.isEmpty()) {
                    log.info("SQS 감지 수신: {}건", messages.size());
                }

                for (Message message : messages) {
                    if (!running) {
                        return;
                    }
                    handle(message);
                }
            } catch (Exception e) {
                if (!running) {
                    return;   // 종료 중 인터럽트는 정상이다
                }
                // 브로커 장애·네트워크 순단. 즉시 재시도하면 로그만 폭발하므로 잠깐 쉰다.
                log.error("SQS 수신 실패. 잠시 후 재시도한다.", e);
                sleepQuietly();
            }
        }
    }

    /** 메시지 1건 처리. 삭제 여부가 곧 재시도 여부라 판단을 한곳에 모아 둔다. */
    private void handle(Message message) {
        DetectionEventRequest event;
        try {
            event = objectMapper.readValue(message.body(), DetectionEventRequest.class);
        } catch (Exception e) {
            // 본문이 깨졌으면 몇 번을 다시 받아도 똑같다. 남겨두면 큐가 막힌다.
            log.error("감지 메시지 파싱 실패 — 버린다. body={}", message.body(), e);
            delete(message);
            return;
        }

        // 무엇이 들어왔는지 먼저 남긴다. 저장에 실패하더라도 "왔다는 사실" 은 기록에 남아야
        // 상류(Core AI)가 안 보낸 건지 우리가 떨어뜨린 건지 구분할 수 있다.
        log.info("감지 이벤트 수신: eventId={} deviceId={} species={} confidence={} 위치=({}, {}) 관측시각={}",
                event.eventId(), event.deviceId(), event.species(), event.confidence(),
                event.lat(), event.lng(), event.detectedAt());
        // 계약에 없는 필드가 섞여 오거나 값이 이상할 때 원문을 봐야 한다.
        // INFO 로 두면 건마다 수백 바이트가 쌓이므로 필요할 때만 켠다
        // (application.yaml: logging.level.com.waildscope.backend.domain.detection.sqs=DEBUG).
        log.debug("감지 이벤트 원문: {}", message.body());

        // SQS 경로에는 스프링 MVC 의 @Valid 가 없다. 직접 걸지 않으면
        // 필수 필드가 빠진 메시지가 그대로 DB 까지 내려간다.
        Set<ConstraintViolation<DetectionEventRequest>> violations = validator.validate(event);
        if (!violations.isEmpty()) {
            log.error("감지 메시지 검증 실패 — 버린다. eventId={} 사유={}",
                    event.eventId(), describe(violations));
            delete(message);
            return;
        }

        DetectionIngestResponse response = detectionIngestService.ingest(List.of(event));
        DetectionIngestResult result = response.results().get(0);

        if (!DetectionIngestResult.REJECTED.equals(result.status())) {
            // CREATED / UPDATED 를 구분해 남긴다. UPDATED 가 계속 찍히면 상류가 같은 eventId 를
            // 재전송하고 있다는 뜻이라, 로그를 안 남기면 그걸 알 방법이 없다.
            log.info("감지 저장 완료: eventId={} detectionId={} status={}",
                    result.eventId(), result.detectionId(), result.status());
        }

        if (DetectionIngestResult.REJECTED.equals(result.status())) {
            // ingest 가 오류를 두 갈래로 나눠 준다. INTERNAL_ERROR 만 "일시" 다 —
            // 삭제하면 관측이 영영 사라지므로 재배달을 기다린다.
            // 스키마 제약 위반(INVALID_DATA)·미등록 장치는 다시 받아도 같아서 버린다.
            if (DetectionIngestService.INTERNAL_ERROR.equals(result.error().code())) {
                // ★ 다만 무한정 기다리진 않는다. 분류를 놓친 영구 오류가 하나라도 있으면
                //   그 메시지가 큐를 영원히 막는다 — 실제로 겪은 사고다.
                if (giveUp(message)) {
                    log.error("감지 메시지를 {}번 받고도 계속 실패 — 큐를 막지 않으려고 버린다. "
                                    + "eventId={} body={}",
                            MAX_RECEIVE_BEFORE_DROP, event.eventId(), message.body());
                    delete(message);
                    return;
                }
                log.warn("감지 저장 일시 실패 — 삭제하지 않고 재배달을 기다린다. eventId={} 수신횟수={}",
                        event.eventId(), receiveCount(message));
                return;
            }
            log.warn("감지 메시지 거부 — 영구 오류라 버린다. eventId={} code={} 사유={}",
                    event.eventId(), result.error().code(), result.error().message());
        }
        delete(message);
    }

    /**
     * 같은 메시지를 너무 여러 번 받았는가.
     *
     * <p><b>큐에 DLQ 가 붙어 있으면 SQS 가 알아서 옮겨 준다.</b> 이건 그게 없거나
     * {@code maxReceiveCount} 가 너무 클 때를 위한 최종 방어선이다 —
     * 독이 든 메시지 하나가 폴링 루프를 차지하면 <b>그 뒤 관측이 전부 밀린다.</b>
     *
     * <p>버리는 건 유실이라 아프지만, 큐가 막히면 <b>그 뒤 모든 관측</b>이 유실된다.
     * 그래서 본문을 통째로 ERROR 로 남겨 나중에 손으로 재적재할 수 있게 한다.
     */
    private boolean giveUp(Message message) {
        return receiveCount(message) >= MAX_RECEIVE_BEFORE_DROP;
    }

    /** SQS 가 붙여 주는 수신 횟수. 요청할 때 이 속성을 달라고 해야 채워진다. */
    private int receiveCount(Message message) {
        String raw = message.attributes().get(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT);
        if (raw == null) {
            return 0;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void delete(Message message) {
        try {
            sqsClient.deleteMessage(b -> b.queueUrl(queueUrl).receiptHandle(message.receiptHandle()));
        } catch (Exception e) {
            // 삭제 실패는 재배달로 이어진다. eventId 멱등이라 중복 저장은 안 나므로 로그만 남긴다.
            log.error("SQS 메시지 삭제 실패. 재배달될 수 있다.", e);
        }
    }

    private void sleepQuietly() {
        try {
            TimeUnit.SECONDS.sleep(5);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }

    private String describe(Set<ConstraintViolation<DetectionEventRequest>> violations) {
        return violations.stream()
                .map(v -> v.getPropertyPath() + " " + v.getMessage())
                .collect(Collectors.joining(", "));
    }
}
