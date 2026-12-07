package com.waildscope.backend.domain.detection.service;

import com.waildscope.backend.domain.detection.dto.DetectionEventRequest;
import com.waildscope.backend.domain.detection.dto.DetectionIngestResponse;
import com.waildscope.backend.domain.detection.dto.DetectionIngestResult;
import com.waildscope.backend.domain.detection.mapper.DetectionMapper;
import com.waildscope.backend.domain.detection.vo.Detection;
import com.waildscope.backend.domain.individual.mapper.IndividualMapper;
import com.waildscope.backend.domain.individual.service.IndividualService;
import com.waildscope.backend.domain.species.service.SpeciesService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.NonTransientDataAccessException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Core AI 가 보낸 탐지 관측을 저장한다. 정본은 docs/CORE_AI_SYNC.md 4장.
 *
 * <p><b>배치는 부분 성공을 허용한다.</b> 한 건이 거부돼도 나머지는 저장한다.
 * 전부 한 트랜잭션으로 묶으면 미등록 장치 하나 때문에 정상 관측 499건이 통째로 유실된다.
 *
 * <p><b>{@code @Transactional} 을 일부러 붙이지 않았다.</b> 관측 1건의 쓰기가 upsert
 * 단일 statement 라 그 자체로 원자적이고, 여러 statement 를 묶어야 할 일이 없다.
 * 트랜잭션을 걸면 오히려 배치 전체가 한 트랜잭션으로 묶여 부분 성공이 깨진다.
 * (건별로 {@code REQUIRES_NEW} 를 걸려면 별도 빈으로 빼야 한다 — 같은 클래스 안에서
 * 호출하면 프록시를 타지 않아 애노테이션이 조용히 무시된다. 여기서는 그럴 이유가 없다.)
 *
 * <p><b>재시도는 안전하다.</b> {@code eventId} 가 멱등 키라 같은 배치를 그대로 다시 보내도
 * 결과가 같다. Core AI 는 타임아웃·5xx 에 배치 전체를 재전송하면 된다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DetectionIngestService {

    /**
     * <b>일시</b> 오류. SQS 리스너가 이 코드를 보면 메시지를 <b>삭제하지 않고</b> 재배달을 기다린다.
     * 여기 잘못 분류하면 큐가 막히거나(영구 오류를 일시로) 관측이 유실된다(반대).
     */
    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";

    /** <b>영구</b> 오류. 스키마 제약 위반이라 다시 보내도 같다 — 리스너가 삭제한다. */
    public static final String INVALID_DATA = "INVALID_DATA";

    private final DetectionMapper detectionMapper;
    private final IndividualMapper individualMapper;
    private final IndividualService individualService;
    private final SpeciesService speciesService;

    public DetectionIngestResponse ingest(List<DetectionEventRequest> events) {
        List<DetectionIngestResult> results = new ArrayList<>(events.size());
        for (DetectionEventRequest event : events) {
            results.add(saveOne(event));
        }

        DetectionIngestResponse response = DetectionIngestResponse.of(results);
        if (response.rejected() > 0) {
            log.warn("감지 수신 배치에 거부 건이 있다. accepted={} rejected={}",
                    response.accepted(), response.rejected());
        }
        return response;
    }

    /**
     * 관측 1건 저장. 실패해도 예외를 던지지 않고 결과 객체로 돌려준다 —
     * 배치의 나머지 건을 살리기 위해서다.
     */
    private DetectionIngestResult saveOne(DetectionEventRequest event) {
        try {
            return save(event);
        } catch (NonTransientDataAccessException e) {
            // ★ 다시 시도해도 결과가 같은 오류다 (범위 초과, 길이 초과, 제약 위반).
            //
            //   이걸 INTERNAL_ERROR 로 묶으면 SQS 리스너가 "일시 오류" 로 보고 메시지를
            //   삭제하지 않는다. 같은 메시지가 visibility timeout 마다 영원히 돌아와
            //   큐가 막힌다 - 실측으로 재현했다(temperature 가 DECIMAL(4,1) 범위를 넘으면
            //   Data truncation 으로 여기 떨어진다).
            //
            //   Bean Validation 이 못 거르는 값들이 여기로 온다. @Size 는 컬럼 폭에 맞춰
            //   놨지만 temperature/humidity 처럼 범위 검증이 없는 필드가 남아 있고,
            //   앞으로 컬럼이 늘어도 같은 구멍이 다시 생긴다. 그래서 값마다 검증을
            //   덧붙이는 대신 예외 종류로 갈랐다.
            log.error("감지 저장 거부 - 데이터가 스키마에 안 맞는다(재시도해도 같다). eventId={} deviceId={}",
                    event.eventId(), event.deviceId(), e);
            return DetectionIngestResult.rejected(event.eventId(), INVALID_DATA,
                    "데이터가 스키마 제약을 벗어났습니다: " + rootMessage(e));
        } catch (RuntimeException e) {
            // 일시 오류(DB 커넥션 끊김, 락 타임아웃 등). 삭제하면 관측이 영영 사라지므로
            // 재배달을 기다린다.
            log.error("감지 저장 일시 실패. eventId={} deviceId={}", event.eventId(), event.deviceId(), e);
            return DetectionIngestResult.rejected(event.eventId(), INTERNAL_ERROR,
                    "저장 중 오류가 발생했습니다.");
        }
    }

    /** 원인 예외의 메시지. 어느 컬럼이 걸렸는지가 거기 들어 있어 로그·응답에 필요하다. */
    private static String rootMessage(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getMessage();
    }

    private DetectionIngestResult save(DetectionEventRequest event) {
        Optional<DetectionMapper.RobotRef> robotRef =
                detectionMapper.findRobotRefByDeviceId(event.deviceId());

        // 등록되지 않은 장치는 소속 팀을 정할 근거가 없어 저장할 수 없다.
        // 조용히 버리면 탐지가 유실된 줄 모르므로 거부 사유를 명시해 돌려준다.
        if (robotRef.isEmpty()) {
            return DetectionIngestResult.rejected(event.eventId(), "DEVICE_NOT_REGISTERED",
                    "등록되지 않은 deviceId 입니다: " + event.deviceId());
        }

        // 신규인지 재전송인지를 upsert "전에" 확인한다.
        //
        // ★ affected rows 로 판단하면 안 된다. MySQL 자체는 INSERT=1 / 갱신=2 / 무변경=0 을 주지만,
        //   Connector/J 는 기본적으로 CLIENT_FOUND_ROWS 를 켜서 "매칭된 행 수" 를 돌려준다.
        //   그래서 재전송인데도 1 이 나와 CREATED 로 오판한다(실측으로 확인).
        //   드라이버 설정에 기대는 대신 조회 한 번으로 못 박는다 — 볼륨이 작아 비용도 무시할 만하다.
        Optional<Long> existingId = detectionMapper.findIdBySourceEventId(event.eventId());

        // 마스터에 없는 종이면 여기서 등록된다 (TODO.md A-18).
        //
        // ★ 안 하면 그 종만 차트에서 색이 NULL 이다. 어휘가 열려 있다는 게 전제라
        //   (Core AI 는 BioCLIP 라벨 집합을 릴리스마다 바꾼다) 언젠가 반드시 새 종이 온다.
        //   품질 게이트 실패 시 오는 unknown_animal 도 이 경로로 들어온다.
        //
        // 건당 조회가 하나 늘지만 code 가 PK 라 값이 싸다. 검수 정정 경로와 같은 처리다.
        if (event.species() != null) {
            speciesService.registerIfAbsent(event.species());
        }

        // Core AI 가 개체를 판정했으면 animal_individuals 로 해석한다 (없으면 만든다).
        //
        // ★ 지금은 거의 항상 null 이 정상이다. 저쪽이 검증된 re-ID 임계값으로 판정된 건만
        //   내보내는데 종별 분리도 검증이 끝난 종이 아직 없다. 삵·반달가슴곰·담비·오소리처럼
        //   개체마다 생김새가 다른 종부터 흘러들어온다.
        //
        // ★ 해석에 실패해도 null 을 주고 감지는 저장한다 - 개체는 부가 정보지 관측이 아니다.
        Long individualId = individualService.resolveFromCoreAi(
                robotRef.get().teamId(), event.species(), event.animalId());

        detectionMapper.upsert(toDetection(event, robotRef.get(), individualId));

        // 개체를 붙였으면 파생값(seenCount·firstSeenAt·lastSeenAt)을 다시 센다.
        // 증감이 아니라 재계산인 이유는 IndividualMapper.refreshStats 주석 참고 -
        // 재전송이 같은 감지를 다시 보내도 결과가 같아야 해서 증감으로는 못 맞춘다.
        if (individualId != null) {
            individualMapper.refreshStats(individualId);
        }

        if (existingId.isPresent()) {
            return DetectionIngestResult.updated(event.eventId(), existingId.get());
        }
        Long id = detectionMapper.findIdBySourceEventId(event.eventId())
                .orElseThrow(() -> new IllegalStateException(
                        "upsert 직후 행을 찾지 못했다. eventId=" + event.eventId()));
        return DetectionIngestResult.created(event.eventId(), id);
    }

    private Detection toDetection(DetectionEventRequest event, DetectionMapper.RobotRef robot,
                                  Long individualId) {
        return Detection.builder()
                .sourceEventId(event.eventId())
                .encounterId(event.encounterId())
                .teamId(robot.teamId())
                .robotId(robot.robotId())
                .individualId(individualId)
                .species(event.species())
                .confidence(event.confidence())
                .detectionConfidence(event.detectionConfidence())
                .analysisStatus(event.analysisStatus())
                .identityStatus(event.identityStatus())
                .lat(event.lat())
                .lng(event.lng())
                .temperature(event.temperature())
                .humidity(event.humidity())
                .imageKey(event.imageKey())
                .imageWidth(event.imageWidth())
                .imageHeight(event.imageHeight())
                .detectedAt(toUtc(event.detectedAt()))
                .durationMs(event.durationMs())
                .ingestedAt(toUtc(event.ingestedAt()))
                .build();
    }

    /**
     * 오프셋이 붙은 시각을 UTC LocalDateTime 으로 정규화한다.
     *
     * <p>상류는 {@code Z} 와 {@code +09:00} 을 모두 보낼 수 있다. DB 의 DATETIME 은
     * 타임존을 저장하지 않으므로 여기서 UTC 로 맞추지 않으면 KST 값이 UTC 로 둔갑해
     * 9시간이 어긋난다. 오프셋 자체가 없는 값은 {@code OffsetDateTime} 역직렬화 단계에서 걸러진다.
     */
    private LocalDateTime toUtc(OffsetDateTime value) {
        return value == null ? null : value.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }
}
