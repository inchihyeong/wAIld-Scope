package com.waildscope.backend.domain.gold.controller;

import com.waildscope.backend.domain.gold.dto.GoldSnapshotRequest;
import com.waildscope.backend.domain.gold.dto.GoldSnapshotResponse;
import com.waildscope.backend.domain.gold.service.GoldSnapshotService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Core AI Airflow → Gold 스냅샷 수신. 정본은
 * docs/other/Java-Gold-스냅샷-연동-계약.md (v4).
 *
 * <p><b>인증은 공용 내부 API Key</b>({@code InternalApiKeyFilter}) — 탐지 REST 백필·정정 pull 과
 * 같은 키다. 경로가 {@code /internal/} 로 시작하므로 필터가 자동으로 잡는다.
 *
 * <p><b>응답 봉투를 씌우지 않는다.</b> 계약 4장이 정한 평평한 snake_case 객체를 그대로 준다
 * (CORE_AI_SYNC.md 3.4). Airflow 가 그 모양으로 파싱하도록 짜여 있다.
 *
 * <p><b>2xx 는 "완전히 검증하고 내구성 있게 반영했다" 는 뜻이다</b> (계약 4장).
 * 부분 성공이 없으므로 저쪽은 200 만 보면 된다.
 *
 * <h2>지금은 수신·저장만 한다</h2>
 * 조회 API 는 대응 화면이 정해지면 붙인다. 그래도 수신부를 먼저 여는 이유는
 * <b>데이터가 쌓이기 시작해야</b> 화면을 만들 때 볼 게 있기 때문이다 —
 * 스냅샷은 과거를 소급해 주지 않는다.
 */
@RestController
@RequestMapping("/internal/v1/core-ai/gold-snapshots")
@RequiredArgsConstructor
public class InternalGoldSnapshotController {

    private final GoldSnapshotService goldSnapshotService;

    /**
     * 스냅샷 수신.
     *
     * <p>헤더 {@code Idempotency-Key}·{@code X-Gold-Run-Id}·{@code X-Content-SHA256} 은
     * <b>읽지 않는다.</b> 같은 값이 본문에도 있고({@code gold_run_id}·{@code content_sha256}),
     * <b>두 곳을 다 보면 어긋났을 때 어느 쪽을 믿을지 정해야 한다.</b> 본문 하나만 본다.
     *
     * <p>에러는 계약 4장 표를 따른다 —
     * 검증 실패 400, 인증 실패 401, <b>같은 run 에 다른 내용 409</b>, 일시 장애 5xx.
     * Airflow 는 5xx·timeout 에만 재시도한다.
     */
    @PostMapping
    public GoldSnapshotResponse receive(@Valid @RequestBody GoldSnapshotRequest request) {
        return goldSnapshotService.ingest(request);
    }
}
