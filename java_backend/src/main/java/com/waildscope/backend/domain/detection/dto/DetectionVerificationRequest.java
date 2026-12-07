package com.waildscope.backend.domain.detection.dto;

import com.waildscope.backend.domain.detection.vo.VerificationStatus;
import com.waildscope.backend.domain.species.vo.SpeciesCode;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import jakarta.validation.constraints.NotNull;

/**
 * 검수 요청. 정본은 docs/API_SPEC.md 5.4.
 *
 * <p>{@code species} 는 <b>{@code CORRECTED} 일 때만</b> 온다.
 * 다른 상태에 붙여 보내면 400 이다 — 조용히 무시하면 프론트는 정정이 반영된 줄 안다.
 *
 * <p>알 수 없는 {@code status} 문자열은 역직렬화 단계에서 400 으로 걸린다
 * ({@code GlobalExceptionHandler#handleUnreadable}).
 */
public record DetectionVerificationRequest(

        @NotNull
        VerificationStatus status,

        /** 자유 입력. 마스터에 없어도 되고, 없으면 자동 등록된다 (8.1) */
        String species
) {

    /**
     * 상태와 종의 조합을 검증하고 정규화된 종 코드를 돌려준다.
     *
     * @return {@code CORRECTED} 면 정규화된 코드, 아니면 {@code null}
     */
    public String validatedSpecies() {
        boolean hasSpecies = species != null && !species.isBlank();

        if (status.keepsCorrectedSpecies()) {
            if (!hasSpecies) {
                throw new BusinessException(ErrorCode.INVALID_INPUT,
                        "종을 고치려면 species 가 필요합니다.");
            }
            return SpeciesCode.normalize(species);
        }

        if (hasSpecies) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "species 는 status=CORRECTED 일 때만 보낼 수 있습니다. status=" + status);
        }
        return null;
    }
}
