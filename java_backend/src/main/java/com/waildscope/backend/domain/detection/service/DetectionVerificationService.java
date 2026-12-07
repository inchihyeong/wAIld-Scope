package com.waildscope.backend.domain.detection.service;

import com.waildscope.backend.domain.detection.dto.DetectionVerificationRequest;
import com.waildscope.backend.domain.detection.dto.DetectionVerificationResponse;
import com.waildscope.backend.domain.detection.mapper.DetectionMapper;
import com.waildscope.backend.domain.detection.vo.VerificationStatus;
import com.waildscope.backend.domain.species.service.SpeciesService;
import com.waildscope.backend.domain.team.service.TeamService;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/**
 * 감지 검수. 정본은 docs/API_SPEC.md 5.4.
 *
 * <p><b>권한은 팀원 전원이다</b>(`OWNER`/`MANAGER`/`MEMBER`). 검수가 연구자의 본업이라
 * MANAGER 로 묶으면 병목이 된다.
 *
 * <p><b>원본 {@code species} 는 덮어쓰지 않는다.</b> 정정은 {@code species_corrected} 에
 * 따로 쌓이고, 원본은 Core AI 재학습 피드백({@code GET /internal/v1/corrections})으로 돌아간다.
 * 한 컬럼에 덮어썼다면 "AI 가 뭐라고 했었는지" 가 사라져 피드백 자체가 불가능하다.
 */
@Service
@RequiredArgsConstructor
public class DetectionVerificationService {

    private final DetectionMapper detectionMapper;
    private final SpeciesService speciesService;
    private final TeamService teamService;

    /**
     * 검수 결과를 반영한다. 같은 건을 여러 번 고쳐도 최신 값이 유효하다.
     *
     * <p>종 자동 등록과 검수 반영을 <b>한 트랜잭션</b>으로 묶는다. 종만 등록되고 검수가
     * 실패하면 아무도 쓰지 않는 종이 마스터에 남아 필터 목록을 어지럽힌다.
     */
    @Transactional
    public DetectionVerificationResponse verify(Long detectionId,
                                                DetectionVerificationRequest request,
                                                Long userId) {
        // 상태·종 조합 검증을 먼저 한다. 잘못된 요청으로 DB 를 두 번 때릴 이유가 없다.
        VerificationStatus status = request.status();
        String species = request.validatedSpecies();

        DetectionMapper.VerificationRow current = detectionMapper.findVerificationById(detectionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.DETECTION_NOT_FOUND));
        teamService.requireMember(current.teamId(), userId);

        // 마스터에 없는 종이면 여기서 등록된다. 안 하면 이 종만 차트에서 색이 없다.
        boolean speciesCreated = species != null && speciesService.registerIfAbsent(species);

        boolean clearsReviewer = status.clearsReviewer();
        detectionMapper.updateVerification(
                detectionId,
                status.name(),
                // CORRECTED 가 아니면 정정을 지운다 — 상태와 집계가 어긋나지 않게.
                status.keepsCorrectedSpecies() ? species : null,
                clearsReviewer ? null : userId,
                clearsReviewer ? null : nowUtc());

        DetectionMapper.VerificationRow updated = detectionMapper.findVerificationById(detectionId)
                .orElseThrow(() -> new IllegalStateException(
                        "검수 직후 행을 찾지 못했다. detectionId=" + detectionId));

        return toResponse(updated, speciesCreated);
    }

    private static DetectionVerificationResponse toResponse(DetectionMapper.VerificationRow row,
                                                            boolean speciesCreated) {
        return new DetectionVerificationResponse(
                row.id(),
                row.verificationStatus(),
                row.species(),
                row.originalSpecies(),
                row.verifiedById() == null
                        ? null
                        : new DetectionVerificationResponse.Verifier(row.verifiedById(), row.verifiedByName()),
                row.verifiedAt(),
                speciesCreated);
    }

    /**
     * DB {@code NOW()} 대신 자바가 UTC 를 준다. 서버 타임존 설정이 어긋나면
     * 검수 시각만 9시간 밀리는데, 그건 이 프로젝트가 이미 밟은 함정이다.
     * 초 단위로 자르는 것은 DB {@code DATETIME} 정밀도와 응답 포맷에 맞춘 것이다.
     */
    private static LocalDateTime nowUtc() {
        return LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
    }
}
