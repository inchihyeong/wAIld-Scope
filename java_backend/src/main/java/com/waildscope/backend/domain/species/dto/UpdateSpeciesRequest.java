package com.waildscope.backend.domain.species.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 종 국명 수정 요청 (PUT /api/v1/species/{code}).
 *
 * <p>★ <b>등록(POST)보다 이쪽이 실제로 더 자주 쓰인다.</b> 새 종은 대부분
 * <b>사람이 등록하기 전에 이미 자동 등록돼 있다</b> — Core AI 수신과 검수 정정
 * 두 경로가 {@code label_ko = code} 인 행을 먼저 만들기 때문이다. 그 행에 POST 를 하면
 * 409 라, 국명을 붙이려면 수정이어야 한다.
 *
 * <p><b>코드는 바꿀 수 없다.</b> {@code detections.species} 가 문자열로 이 값을 가리키고
 * (FK 가 없다) 프론트 팔레트도 코드 기준이라, 바꾸면 기존 관측이 통째로 마스터에서 떨어져
 * 나가고 차트 색이 어긋난다. 코드를 잘못 넣었으면 새로 등록해야 한다.
 *
 * @param nameKo 국명. 앞뒤 공백은 서버가 떼고 저장한다.
 */
public record UpdateSpeciesRequest(
        @NotBlank @Size(max = 100) String nameKo
) {

    /** 앞뒤 공백 제거. {@code @NotBlank} 가 통과시킨 뒤라 빈 문자열이 되지 않는다. */
    public String normalizedNameKo() {
        return nameKo.trim();
    }
}
