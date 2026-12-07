package com.waildscope.backend.domain.detection.controller;

import com.waildscope.backend.domain.detection.dto.DetectionIngestRequest;
import com.waildscope.backend.domain.detection.dto.DetectionIngestResponse;
import com.waildscope.backend.domain.detection.service.DetectionIngestService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Core AI → Spring 탐지 관측 수신. 정본은 docs/CORE_AI_SYNC.md 4장.
 *
 * <p><b>경로가 {@code /api/v1} 아래가 아니다.</b> 일반 사용자 API 와 인증 체계가
 * 완전히 다르기 때문이다 — 여기는 유저 JWT 가 아니라 고정 API Key 로 들어온다
 * ({@code InternalApiKeyFilter}). 경로를 섞으면 CORS·필터 설정이 얽힌다.
 *
 * <p><b>응답에 {@code ApiResponse} 봉투를 씌우지 않는다.</b> Core AI 파서가
 * {@code {accepted, rejected, results}} 모양을 그대로 기대한다 (3.4).
 */
@RestController
@RequestMapping("/internal/v1/detections")
@RequiredArgsConstructor
public class InternalDetectionController {

    private final DetectionIngestService detectionIngestService;

    /**
     * 탐지 관측 수신 (4장). 단건도 배열로 감싸 보낸다.
     *
     * <p>건별 결과를 돌려주므로 일부가 거부돼도 200 이다. Core AI 는 {@code results} 에서
     * {@code REJECTED} 인 건만 확인하면 된다. 거부 사유는 전부 영구 오류라 재시도해도 소용없다.
     */
    @PostMapping
    public DetectionIngestResponse ingest(@Valid @RequestBody DetectionIngestRequest request) {
        return detectionIngestService.ingest(request.events());
    }
}
