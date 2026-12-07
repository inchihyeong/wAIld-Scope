package com.waildscope.backend.domain.individual.controller;

import com.waildscope.backend.domain.individual.dto.CreateIndividualRequest;
import com.waildscope.backend.domain.individual.dto.IndividualCreatedResponse;
import com.waildscope.backend.domain.individual.dto.IndividualSearchCondition;
import com.waildscope.backend.domain.individual.dto.IndividualSummaryResponse;
import com.waildscope.backend.domain.individual.dto.MergeIndividualRequest;
import com.waildscope.backend.domain.individual.dto.MergeIndividualResponse;
import com.waildscope.backend.domain.individual.dto.UpdateIndividualRequest;
import com.waildscope.backend.domain.individual.service.IndividualService;
import com.waildscope.backend.domain.individual.vo.IndividualStatus;
import com.waildscope.backend.global.common.ApiResponse;
import com.waildscope.backend.global.common.PageResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

/**
 * 개체 식별 API. 정본은 docs/API_SPEC.md 6장.
 *
 * <p>권한은 <b>팀원 전원</b>이다 — 개체 라벨링은 연구자 본업이라 관리자로 묶으면 병목이 된다.
 *
 * <p>감지에 개체를 붙이는 6.4 는 경로가 {@code /detections/{id}/individual} 이라
 * {@code DetectionController} 에 있다.
 */
@RestController
@RequestMapping("/api/v1/individuals")
@RequiredArgsConstructor
public class IndividualController {

    private final IndividualService individualService;

    /**
     * 개체 목록 (6.1).
     *
     * <p>{@code MERGED} 는 필터와 무관하게 항상 빠진다.
     * {@code from}/{@code to} 를 <b>둘 다</b> 주면 {@code seenCount} 를 그 기간 안에서 다시 센다.
     */
    @GetMapping
    public ApiResponse<PageResponse<IndividualSummaryResponse>> list(
            @AuthenticationPrincipal Long userId,
            @RequestParam Long teamId,
            @RequestParam(required = false) String species,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) IndividualStatus status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "24") int size) {

        int safeSize = IndividualSearchCondition.clampSize(size);
        int safePage = Math.max(page, 0);

        IndividualSearchCondition condition =
                IndividualSearchCondition.of(teamId, species, q, status, from, to, safePage, safeSize);

        return ApiResponse.success(individualService.search(condition, safePage, safeSize, userId));
    }

    /**
     * 개체 생성 (6.2). {@code label} 은 서버가 {@code {species}_{n}} 으로 채번한다.
     *
     * <p>{@code detectionId} 를 함께 보내면 그 감지를 곧바로 연결한다.
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<IndividualCreatedResponse> create(
            @AuthenticationPrincipal Long userId,
            @Valid @RequestBody CreateIndividualRequest request) {
        return ApiResponse.success(individualService.create(request, userId));
    }

    /**
     * 개체 수정 (6.3). {@code label} 은 변경할 수 없다.
     *
     * <p>{@code nickname} 은 <b>안 보내면 유지, 빈 문자열이면 해제</b>다.
     */
    @PatchMapping("/{individualId}")
    public ApiResponse<IndividualSummaryResponse> update(
            @AuthenticationPrincipal Long userId,
            @PathVariable Long individualId,
            @Valid @RequestBody UpdateIndividualRequest request) {
        return ApiResponse.success(individualService.update(individualId, request, userId));
    }

    /**
     * 개체 병합 (6.5). 경로의 개체를 {@code targetIndividualId} 로 합친다 — <b>남는 쪽이 target</b>.
     *
     * <p>원본은 삭제하지 않고 {@code MERGED} 로 남긴다.
     */
    @PostMapping("/{individualId}/merge")
    public ApiResponse<MergeIndividualResponse> merge(
            @AuthenticationPrincipal Long userId,
            @PathVariable Long individualId,
            @Valid @RequestBody MergeIndividualRequest request) {
        return ApiResponse.success(individualService.merge(individualId, request, userId));
    }
}
