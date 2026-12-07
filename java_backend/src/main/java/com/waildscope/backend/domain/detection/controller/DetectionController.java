package com.waildscope.backend.domain.detection.controller;

import com.waildscope.backend.domain.detection.dto.DetectionDetailResponse;
import com.waildscope.backend.domain.detection.dto.DetectionSearchCondition;
import com.waildscope.backend.domain.detection.dto.DetectionSummaryResponse;
import com.waildscope.backend.domain.detection.dto.DetectionVerificationRequest;
import com.waildscope.backend.domain.detection.dto.DetectionVerificationResponse;
import com.waildscope.backend.domain.detection.dto.HeatmapResponse;
import com.waildscope.backend.domain.detection.dto.HeatmapSearchCondition;
import com.waildscope.backend.domain.detection.dto.MapMarkerResponse;
import com.waildscope.backend.domain.detection.dto.MapSearchCondition;
import com.waildscope.backend.domain.detection.dto.StatsPeriod;
import com.waildscope.backend.domain.detection.service.DetectionExportService;
import com.waildscope.backend.domain.detection.service.DetectionQueryService;
import com.waildscope.backend.domain.detection.service.DetectionVerificationService;
import com.waildscope.backend.domain.individual.dto.AssignIndividualRequest;
import com.waildscope.backend.domain.individual.dto.AssignIndividualResponse;
import com.waildscope.backend.domain.individual.service.IndividualService;
import com.waildscope.backend.global.common.ApiResponse;
import com.waildscope.backend.global.common.PageResponse;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 감지 조회 API. 정본은 docs/API_SPEC.md 5.2.
 *
 * <p>Core AI 수신 경로({@code /internal/v1/detections})와 달리 여기는 사용자 JWT + 팀 소속으로 들어온다.
 */
@RestController
@RequestMapping("/api/v1/detections")
@RequiredArgsConstructor
public class DetectionController {

    private final DetectionQueryService detectionQueryService;
    private final DetectionVerificationService detectionVerificationService;
    private final DetectionExportService detectionExportService;
    private final IndividualService individualService;

    /**
     * 감지 목록 (6장).
     *
     * <p>{@code from}/{@code to} 는 <b>반열림 {@code [from, to)}</b> 이고 UTC 로 받는다.
     * {@code FALSE_POSITIVE} 는 기본으로 빠진다 — 검수 화면만 {@code includeFalsePositive=true} 를 쓴다.
     */
    @GetMapping
    public ApiResponse<PageResponse<DetectionSummaryResponse>> list(
            @AuthenticationPrincipal Long userId,
            @RequestParam Long teamId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(required = false) String robotUid,
            @RequestParam(required = false) String species,
            @RequestParam(required = false) List<String> verificationStatus,
            @RequestParam(required = false) BigDecimal minConfidence,
            @RequestParam(required = false) BigDecimal maxConfidence,
            @RequestParam(defaultValue = "false") boolean includeFalsePositive,
            @RequestParam(required = false) String sort,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {

        int safeSize = DetectionQueryService.clampSize(size);
        int safePage = Math.max(page, 0);

        DetectionSearchCondition condition = DetectionSearchCondition.of(
                teamId, from, to, robotUid, species, verificationStatus,
                minConfidence, maxConfidence, includeFalsePositive, sort, safePage, safeSize);

        return ApiResponse.success(
                detectionQueryService.search(condition, safePage, safeSize, userId));
    }

    /**
     * 지도 마커 (5.8).
     *
     * <p><b>이미지를 주지 않는다.</b> presigned URL 이 개당 550~650자라 마커 2000개면
     * URL 만 1.2MB 인데 대부분 눌러보지 않는다 — 팝업은 {@code GET /detections/{id}} 로 받는다.
     *
     * <p>경로가 {@code /{detectionId}} 보다 먼저 잡힌다. 스프링이 리터럴 세그먼트를
     * 경로변수보다 우선 매칭하고, {@code detectionId} 가 {@code Long} 이라 {@code "map"} 은
     * 애초에 안 붙는다.
     */
    @GetMapping("/map")
    public ApiResponse<MapMarkerResponse> map(
            @AuthenticationPrincipal Long userId,
            @RequestParam Long teamId,
            @RequestParam(required = false) BigDecimal minLat,
            @RequestParam(required = false) BigDecimal maxLat,
            @RequestParam(required = false) BigDecimal minLng,
            @RequestParam(required = false) BigDecimal maxLng,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(required = false) String species,
            @RequestParam(required = false) Integer limit) {

        MapSearchCondition condition = MapSearchCondition.of(
                teamId, minLat, maxLat, minLng, maxLng, from, to, species, limit);

        return ApiResponse.success(detectionQueryService.getMarkers(condition, userId));
    }

    /**
     * 히트맵 격자 (5.9). 좌표를 {@code precision} 자리에서 반올림해 묶는다.
     *
     * <p>여기엔 {@code truncated} 가 없다 — 잘린 데이터로 밀도를 그리면
     * "동물이 적은 곳" 과 "잘려나간 곳" 이 구분되지 않는다.
     */
    @GetMapping("/heatmap")
    public ApiResponse<HeatmapResponse> heatmap(
            @AuthenticationPrincipal Long userId,
            @RequestParam Long teamId,
            @RequestParam(required = false) BigDecimal minLat,
            @RequestParam(required = false) BigDecimal maxLat,
            @RequestParam(required = false) BigDecimal minLng,
            @RequestParam(required = false) BigDecimal maxLng,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(required = false) String species,
            @RequestParam(required = false) Integer precision) {

        HeatmapSearchCondition condition = HeatmapSearchCondition.of(
                teamId, minLat, maxLat, minLng, maxLng, from, to, species, precision);

        return ApiResponse.success(detectionQueryService.getHeatmap(condition, userId));
    }

    /**
     * CSV 내보내기 (5.10).
     *
     * <p><b>응답 봉투를 씌우지 않는 유일한 API 다.</b> {@code void} 를 반환하고
     * 응답 스트림에 직접 쓴다 — 5만 행을 문자열로 만들어 반환하면 힙에 그대로 올라간다.
     */
    @GetMapping("/export")
    public void export(
            @AuthenticationPrincipal Long userId,
            @RequestParam Long teamId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(required = false) String species,
            @RequestParam(required = false) String tz,
            HttpServletResponse response) throws IOException {

        StatsPeriod period = StatsPeriod.of(teamId, from, to, tz, species);

        response.setContentType("text/csv");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment()
                        .filename(detectionExportService.fileName(period), StandardCharsets.UTF_8)
                        .build().toString());

        detectionExportService.writeCsv(period, userId, response.getWriter());
    }

    /**
     * 감지 상세 (7장). 검수 화면에서 사진을 크게 보고 판단할 때 쓴다.
     *
     * <p>없는 건은 {@code 404}, 남의 팀 건은 {@code 403 FORBIDDEN_TEAM}.
     */
    @GetMapping("/{detectionId}")
    public ApiResponse<DetectionDetailResponse> detail(
            @AuthenticationPrincipal Long userId,
            @PathVariable Long detectionId) {
        return ApiResponse.success(detectionQueryService.getDetail(detectionId, userId));
    }

    /**
     * 검수 (8장). 권한은 <b>팀원 전원</b> — 검수가 연구자 본업이라 관리자로 묶으면 병목이 된다.
     *
     * <p>{@code status=CORRECTED} 면 {@code species} 를 함께 보낸다.
     * <b>마스터에 없는 종도 받는다</b>(자유 입력, 8.1) — 없으면 자동 등록하고
     * 응답의 {@code speciesCreated} 로 알려준다. 프론트는 그때 종 마스터를 다시 받으면 된다.
     */
    @PatchMapping("/{detectionId}/verification")
    public ApiResponse<DetectionVerificationResponse> verify(
            @AuthenticationPrincipal Long userId,
            @PathVariable Long detectionId,
            @Valid @RequestBody DetectionVerificationRequest request) {
        return ApiResponse.success(
                detectionVerificationService.verify(detectionId, request, userId));
    }

    /**
     * 감지에 개체 지정·해제 (6.4).
     *
     * <p><b>{@code individualId: null} 이 유효한 요청이다</b> — 연결 해제를 뜻한다.
     * 지정하면 그 개체의 {@code seenCount}·{@code firstSeenAt}·{@code lastSeenAt} 이 다시 계산되고,
     * 다른 개체에서 옮겨온 경우 <b>이전 개체도 함께</b> 다시 계산된다.
     *
     * <p>경로는 감지 쪽이지만 처리는 개체 도메인이 한다 — 검수가 종 마스터를 부르는 것과 같은 모양이다.
     */
    @PatchMapping("/{detectionId}/individual")
    public ApiResponse<AssignIndividualResponse> assignIndividual(
            @AuthenticationPrincipal Long userId,
            @PathVariable Long detectionId,
            @RequestBody AssignIndividualRequest request) {
        return ApiResponse.success(
                individualService.assign(detectionId, request.individualId(), userId));
    }
}
