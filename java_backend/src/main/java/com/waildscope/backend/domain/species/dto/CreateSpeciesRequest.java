package com.waildscope.backend.domain.species.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 종 등록 요청 (POST /api/v1/species).
 *
 * <p><b>왜 필요했나</b>: {@code label_ko} 에 값을 넣는 경로가 자동 등록뿐이었고,
 * 거기서는 국명을 알 방법이 없어 <b>코드를 그대로 복사해</b> 넣는다
 * ({@code SpeciesMapper.insertIfAbsent}). 그래서 드롭다운에 {@code chicken} 같은
 * 영문 코드가 한글 자리에 그대로 노출됐다. 이 API 가 그 통로다.
 *
 * @param code   영문 스네이크 코드. {@code SpeciesCode.normalize} 를 그대로 탄다 —
 *               {@code "Water Deer"} 를 보내도 {@code water_deer} 로 저장된다.
 *               <b>한글은 거부된다</b>: 이 값은 표시명이 아니라 차트 색 인덱스와
 *               마스터 조인의 키라 표기가 흔들리면 도넛 조각이 갈라진다.
 * @param nameKo 국명. 화면에 보이는 이름이다. 앞뒤 공백은 서버가 떼고 저장한다 —
 *               {@code "고라니"} 와 {@code "고라니 "} 가 다른 이름으로 보이면 안 된다.
 */
public record CreateSpeciesRequest(
        @NotBlank @Size(max = 100) String code,
        @NotBlank @Size(max = 100) String nameKo
) {

    /** 앞뒤 공백 제거. {@code @NotBlank} 가 통과시킨 뒤라 빈 문자열이 되지 않는다. */
    public String normalizedNameKo() {
        return nameKo.trim();
    }
}
