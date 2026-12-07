package com.waildscope.backend.domain.gold.service;

import com.waildscope.backend.domain.gold.dto.GoldSnapshotRequest;
import com.waildscope.backend.domain.gold.dto.GoldSnapshotResponse;
import com.waildscope.backend.domain.gold.mapper.GoldSnapshotMapper;
import com.waildscope.backend.domain.gold.vo.GoldModel;
import com.waildscope.backend.domain.gold.vo.GoldProjectionRun;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Core AI Airflow 가 보낸 Gold 스냅샷을 저장한다.
 * 정본은 docs/other/Java-Gold-스냅샷-연동-계약.md (v4) 5장.
 *
 * <h2>핵심은 "기존 화면을 깨뜨리지 않는 것"</h2>
 * 적재가 실패하거나 도중에 서버가 죽어도 <b>기존 {@code ACTIVE} 스냅샷은 그대로 남아야 한다.</b>
 * 그래서 새 데이터는 항상 <b>새 {@code gold_run_id} 로 따로 쌓고</b>, 전부 들어온 뒤에야
 * 한 트랜잭션에서 세대를 바꾼다. 조회는 {@code ACTIVE} 인 run 만 본다.
 *
 * <h2>멱등</h2>
 * Airflow 는 같은 DAG run 을 최대 3회 재시도하고 <b>재시도에도 같은 {@code gold_run_id}</b> 를 쓴다.
 * <ul>
 *   <li>같은 run 이 이미 {@code ACTIVE} → 그때 결과를 그대로 돌려준다 (성공)</li>
 *   <li>같은 run 인데 <b>내용이 다르다</b> → <b>409</b>. 계약 4장이 자동 덮어쓰기를 금지한다</li>
 *   <li>같은 run 이 {@code LOADING}·{@code FAILED} 로 남아 있다 → 미완료 행을 지우고 다시 적재</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GoldSnapshotService {

    /** 지금 받는 계약 버전. 다른 버전은 컬럼이 어긋난 채 쌓이므로 거부한다. */
    private static final int SUPPORTED_SCHEMA_VERSION = 4;

    private final GoldSnapshotMapper mapper;

    @Transactional
    public GoldSnapshotResponse ingest(GoldSnapshotRequest request) {
        String runId = request.goldRunId();

        GoldProjectionRun existing = mapper.findByRunId(runId).orElse(null);
        if (existing != null) {
            GoldSnapshotResponse replay = replayIfSettled(existing, request);
            if (replay != null) {
                return replay;
            }
            // LOADING·FAILED 로 남은 미완료 run 이다. 행을 비우고 처음부터 다시 적재한다.
            log.warn("미완료 Gold run 을 다시 적재한다. goldRunId={} status={}", runId, existing.getStatus());
            clearRows(runId);
        }

        validate(request);

        if (existing == null) {
            mapper.insertRun(GoldProjectionRun.builder()
                    .goldRunId(runId)
                    .schemaVersion(request.schemaVersion())
                    .contentSha256(request.contentSha256())
                    .source(request.source())
                    .generatedAt(toUtc(request.generatedAt()))
                    .status(GoldProjectionRun.LOADING)
                    .totalRows(0)
                    .build());
        }

        Map<String, Integer> loaded = load(request, runId);
        int total = loaded.values().stream().mapToInt(Integer::intValue).sum();

        LocalDateTime activatedAt = LocalDateTime.now(ZoneOffset.UTC).withNano(0);
        if (mapper.activate(runId, activatedAt, total) == 0) {
            // LOADING 이 아니면 안 바뀐다. 동시에 같은 run 이 들어왔다는 뜻이다.
            throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                    "스냅샷 활성화에 실패했습니다. 같은 run 이 동시에 처리 중일 수 있습니다: " + runId);
        }
        mapper.supersedeOthers(runId);
        cleanUpStaleRuns(runId);

        log.info("Gold 스냅샷 활성화: goldRunId={} rows={} {}", runId, total, loaded);
        return new GoldSnapshotResponse(runId, GoldProjectionRun.ACTIVE, loaded, activatedAt);
    }

    /**
     * 이미 처리가 끝난 run 이면 그 결과를 다시 돌려준다.
     *
     * <p>★ <b>{@code content_sha256} 을 재계산하지 않는다</b> (CORE_AI_SYNC.md 6.2-2).
     * Jackson 과 Python 의 float 직렬화가 달라 <b>정상 요청이 409 로 튕긴다</b> —
     * 저쪽이 보낸 값과 저장해 둔 값이 같은지만 본다.
     *
     * @return 멱등 재응답. 아직 안 끝난 run 이면 {@code null}
     */
    private GoldSnapshotResponse replayIfSettled(GoldProjectionRun existing, GoldSnapshotRequest request) {
        if (!existing.isActive()) {
            return null;
        }
        requireSameContent(existing, request);
        log.info("Gold 스냅샷 재전송 - 이미 ACTIVE 라 그대로 응답한다. goldRunId={}", existing.getGoldRunId());
        return new GoldSnapshotResponse(existing.getGoldRunId(), GoldProjectionRun.ACTIVE,
                loadedRowsOf(existing), existing.getActivatedAt());
    }

    /**
     * 같은 run id 로 다른 내용이 오면 409.
     *
     * <p>덮어쓰면 <b>어느 쪽이 맞는지 아무도 모르는 상태</b>가 된다 — 계약 4장이 자동
     * 덮어쓰기를 금지하고 Airflow 를 실패시키도록 정한 이유다.
     * 저장된 해시가 없으면(옛 데이터) 비교할 근거가 없으므로 통과시킨다.
     */
    private void requireSameContent(GoldProjectionRun existing, GoldSnapshotRequest request) {
        String stored = existing.getContentSha256();
        String incoming = request.contentSha256();
        if (stored == null || incoming == null || Objects.equals(stored, incoming)) {
            return;
        }
        log.error("Gold run 충돌 - 같은 id 로 다른 내용이 왔다. goldRunId={} stored={} incoming={}",
                existing.getGoldRunId(), stored, incoming);
        throw new BusinessException(ErrorCode.GOLD_RUN_CONFLICT,
                "같은 gold_run_id 로 다른 내용이 이미 ACTIVE 입니다: " + existing.getGoldRunId());
    }

    /**
     * 계약 검증. <b>전부 통과한 뒤에야</b> 한 줄이라도 저장한다 (계약 5장 3번).
     *
     * <p>부분 적재를 허용하면 "종 지표는 새 것인데 로봇 상태는 옛 것" 인 스냅샷이 생긴다.
     * 감지 수신(배치 부분 성공)과 정반대인데, 저긴 관측 1건이 독립이고 여긴 <b>아홉 모델이
     * 한 시점의 스냅샷</b>이라 섞이면 안 되기 때문이다.
     */
    private void validate(GoldSnapshotRequest request) {
        if (!Integer.valueOf(SUPPORTED_SCHEMA_VERSION).equals(request.schemaVersion())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "지원하지 않는 schema_version 입니다: " + request.schemaVersion()
                            + " (지원: " + SUPPORTED_SCHEMA_VERSION + ")");
        }

        Map<String, GoldSnapshotRequest.ModelPayload> models = request.models();
        for (GoldModel model : GoldModel.values()) {
            GoldSnapshotRequest.ModelPayload payload = models.get(model.payloadKey());
            if (payload == null) {
                throw new BusinessException(ErrorCode.INVALID_INPUT,
                        "models 에 빠진 키가 있습니다: " + model.payloadKey());
            }
            validateModel(model, payload);
        }

        // 계약에 없는 키는 저쪽이 모델을 늘렸다는 신호다. 조용히 버리면 나중에
        // "보냈는데 왜 없냐" 가 되므로 알려 준다.
        for (String key : models.keySet()) {
            if (!GoldModel.allPayloadKeys().contains(key)) {
                throw new BusinessException(ErrorCode.INVALID_INPUT,
                        "계약에 없는 모델 키입니다: " + key + " (schema_version 을 올려야 할 수 있습니다)");
            }
        }
    }

    private void validateModel(GoldModel model, GoldSnapshotRequest.ModelPayload payload) {
        List<Map<String, Object>> rows = payload.safeRows();

        if (payload.declaredRowCount() != rows.size()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "row_count 와 실제 행 수가 다릅니다: model=" + model.payloadKey()
                            + " row_count=" + payload.declaredRowCount() + " rows=" + rows.size());
        }

        // ★ 빈 모델은 columns 가 [] 로 온다 (계약 3.1 예시). 행이 없을 때 컬럼을 검사하면
        //   로봇 6모델이 비어 있는 지금 전부 400 으로 튕긴다.
        if (rows.isEmpty()) {
            return;
        }

        if (!model.columnNames().equals(payload.safeColumns())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "columns 가 계약과 다릅니다: model=" + model.payloadKey()
                            + " 기대=" + model.columnNames() + " 수신=" + payload.safeColumns());
        }
    }

    /**
     * 아홉 모델을 적재한다.
     *
     * <p>행이 없는 모델은 SQL 을 아예 안 만든다 — {@code VALUES ()} 가 되어 문법 오류가 난다.
     * 지금 로봇 6모델이 전부 비어 있어서 이 분기가 실제로 매번 탄다.
     */
    private Map<String, Integer> load(GoldSnapshotRequest request, String runId) {
        Map<String, Integer> loaded = new LinkedHashMap<>();
        for (GoldModel model : GoldModel.values()) {
            List<Map<String, Object>> rows = request.models().get(model.payloadKey()).safeRows();
            if (!rows.isEmpty()) {
                mapper.insertRows(model.table(), model.columnNames(), runId, toValueRows(model, rows));
            }
            loaded.put(model.payloadKey(), rows.size());
        }
        return loaded;
    }

    /** 행을 컬럼 순서의 값 리스트로 바꾼다. 순서가 곧 계약이다 — {@code GoldModel} 주석 참고. */
    private List<List<Object>> toValueRows(GoldModel model, List<Map<String, Object>> rows) {
        List<List<Object>> values = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            values.add(GoldRowConverter.toValues(model, rows.get(i), i));
        }
        return values;
    }

    private void clearRows(String runId) {
        for (GoldModel model : GoldModel.values()) {
            mapper.deleteRowsOfRun(model.table(), runId);
        }
    }

    /**
     * 조회되지 않는 세대의 행을 지운다.
     *
     * <p>조회는 {@code ACTIVE} 만 보므로 나머지는 죽은 무게다. 텔레메트리가 로봇당
     * 1440행/일이라 안 지우면 금방 커진다. 같은 트랜잭션에서 도는 이유는 볼륨이
     * payload 10MB 상한 안이라 짧게 끝나기 때문이다.
     */
    private void cleanUpStaleRuns(String keepRunId) {
        List<String> stale = mapper.findStaleRunIds(keepRunId);
        if (stale.isEmpty()) {
            return;
        }
        for (String runId : stale) {
            clearRows(runId);
        }
        mapper.deleteRuns(stale);
        log.info("옛 Gold 스냅샷 정리: {}건", stale.size());
    }

    /**
     * 재응답용 행 수를 <b>실제로 세서</b> 준다.
     *
     * <p>모델별 내역을 따로 저장해 두지 않으므로 테이블에서 센다. 저쪽은 이 값을
     * 요청의 {@code row_count} 와 대조해 유실을 감지하는데, <b>편의로 0 을 채우면
     * 그 대조가 무의미해진다</b> — 재전송일 때만 숫자가 틀린 건 더 나쁘다.
     * 재전송은 드문 경로라 COUNT 아홉 번이 비싸지 않다.
     */
    private Map<String, Integer> loadedRowsOf(GoldProjectionRun run) {
        Map<String, Integer> rows = new LinkedHashMap<>();
        for (GoldModel model : GoldModel.values()) {
            rows.put(model.payloadKey(), mapper.countRowsOfRun(model.table(), run.getGoldRunId()));
        }
        return rows;
    }

    private LocalDateTime toUtc(OffsetDateTime value) {
        return value == null ? null : value.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }
}
