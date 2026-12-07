package com.waildscope.backend.domain.species.controller;

import com.waildscope.backend.domain.species.dto.CreateSpeciesRequest;
import com.waildscope.backend.domain.species.dto.SpeciesResponse;
import com.waildscope.backend.domain.species.dto.UpdateSpeciesRequest;
import com.waildscope.backend.domain.species.service.SpeciesService;
import com.waildscope.backend.global.common.ApiResponse;
import com.waildscope.backend.global.common.ListResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 종 마스터 API. 정본은 docs/API_SPEC.md 5.1.
 *
 * <p>프론트가 앱 시작 시 한 번 받아 전역 캐시한다. 도넛 범례·로그 종명·차트 색상이
 * 전부 여기에 의존하므로 <b>화면을 그리기 전에 가장 먼저 필요한 API</b>다.
 */
@RestController
@RequestMapping("/api/v1/species")
@RequiredArgsConstructor
public class SpeciesController {

    private final SpeciesService speciesService;

    /**
     * 종 마스터 조회 (2장).
     *
     * @param observedOnly {@code true} 면 그 팀에서 실제 탐지된 종만 + 건수(필터 칩용).
     *                     기본은 전체 마스터 — 색상 팔레트가 여기서 나온다.
     */
    @GetMapping
    public ApiResponse<ListResponse<SpeciesResponse>> list(
            @AuthenticationPrincipal Long userId,
            @RequestParam(required = false) Long teamId,
            @RequestParam(defaultValue = "false") boolean observedOnly) {
        return ApiResponse.success(
                ListResponse.of(speciesService.getSpecies(teamId, observedOnly, userId)));
    }

    /**
     * 종 등록 — 국명을 사람이 직접 넣는 유일한 생성 경로.
     *
     * <p>자동 등록은 국명을 알 방법이 없어 코드를 그대로 복사해 넣는다. 그래서
     * 드롭다운에 {@code chicken} 같은 영문이 한글 자리에 노출됐다.
     *
     * <p>이미 있는 종이면 <b>409</b> 다 — 그 경우엔 수정을 쓴다.
     */
    @PostMapping
    public ResponseEntity<ApiResponse<SpeciesResponse>> create(
            @AuthenticationPrincipal Long userId,
            @Valid @RequestBody CreateSpeciesRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(speciesService.create(request, userId)));
    }

    /**
     * 종 국명 수정.
     *
     * <p>★ <b>등록보다 이쪽을 더 자주 쓰게 된다.</b> 새 종은 대부분 사람이 등록하기 전에
     * 수신·검수 경로에서 이미 자동 등록돼 있어(국명 자리에 코드가 들어간 채로) 등록으로는
     * 409 가 난다. 코드 자체는 바꿀 수 없다.
     */
    @PutMapping("/{code}")
    public ApiResponse<SpeciesResponse> updateNameKo(
            @AuthenticationPrincipal Long userId,
            @PathVariable String code,
            @Valid @RequestBody UpdateSpeciesRequest request) {
        return ApiResponse.success(speciesService.updateNameKo(code, request, userId));
    }
}
