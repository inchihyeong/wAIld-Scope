package com.waildscope.backend.domain.individual.dto;

import com.waildscope.backend.domain.individual.vo.IndividualStatus;
import jakarta.validation.constraints.Size;

/**
 * 개체 수정 요청 (6.3).
 *
 * <p><b>{@code label} 은 못 바꾼다.</b> 감지 목록·CSV·지도가 전부 이 문자열로 개체를 가리키는데,
 * 바꾸면 이미 내보낸 자료와 화면의 이름이 갈린다.
 *
 * <p>★ <b>{@code status} 는 명세 6.3 에 없던 것을 넣었다.</b> 목록 필터(6.1)가
 * {@code CONFIRMED}/{@code UNCONFIRMED} 를 받는데 값을 바꿀 경로가 어디에도 없어서,
 * 그대로 두면 <b>영원히 UNCONFIRMED 만 존재하는 죽은 필터</b>가 된다.
 * {@code MERGED} 는 병합 API(6.5) 전용이라 여기서 받지 않는다.
 *
 * <p>두 필드 모두 {@code null} 이면 "안 바꿈" 이다 — 별명만 고치려다 상태가 초기화되면 안 된다.
 */
public record UpdateIndividualRequest(
        @Size(max = 100) String nickname,
        IndividualStatus status
) {

    /**
     * 별명을 지우려면 빈 문자열을 보낸다. {@code null}(안 보냄)과 구분해야
     * 상태만 바꾸는 요청이 별명을 조용히 지우지 않는다 — 로봇 {@code deviceId} 와 같은 규칙이다.
     */
    public boolean changesNickname() {
        return nickname != null;
    }

    public String normalizedNickname() {
        return nickname == null || nickname.isBlank() ? null : nickname.trim();
    }
}
