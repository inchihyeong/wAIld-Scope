package com.waildscope.backend.domain.individual.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 개체 생성 요청 (6.2).
 *
 * <p><b>{@code label} 은 받지 않는다.</b> 서버가 {@code {species}_{n}} 으로 채번한다 —
 * 사람이 넣으면 팀 안에서 충돌하고({@code uk_indiv_label}), 종마다 규칙이 제각각이 된다.
 *
 * <p>{@code detectionId} 는 선택이다. 주면 그 감지를 곧바로 이 개체에 연결한다 —
 * "이 사진 속 놈을 새 개체로 등록" 이 실제 사용 흐름이라 두 번 호출하지 않게 했다.
 */
public record CreateIndividualRequest(
        @NotNull Long teamId,
        @NotBlank @Size(max = 100) String species,
        @Size(max = 100) String nickname,
        Long detectionId
) {

    /** 빈 문자열 별명은 "없음" 과 같다. DB 에 빈 문자열을 남기면 화면이 제목 없는 카드를 그린다. */
    public String normalizedNickname() {
        return nickname == null || nickname.isBlank() ? null : nickname.trim();
    }

    public String normalizedSpecies() {
        return species.trim().toLowerCase();
    }
}
