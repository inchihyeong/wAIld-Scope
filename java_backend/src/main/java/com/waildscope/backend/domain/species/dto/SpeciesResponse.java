package com.waildscope.backend.domain.species.dto;

/**
 * 종 마스터 1행. 정본은 docs/API_SPEC.md 5.1.
 *
 * <p><b>프론트가 앱 시작 시 한 번 받아 전역 캐시한다.</b> 그래서 감지 목록·지도 응답에는
 * {@code species} 코드만 넣는다 — 마커 2000건마다 국명·학명을 붙이면 응답이 몇 배가 된다.
 *
 * <p>{@code species}(불변 코드)와 {@code nameKo}(표시명)를 나눠 두는 이유:
 * 표시명은 바뀔 수 있고 코드는 안 바뀐다. 종을 가리키는 건 항상 코드다.
 *
 * <p>★ <b>차트 색은 서버가 주지 않는다 (2026-08-03 제거).</b> 프론트가 팔레트를 갖고
 * <b>{@code displayOrder} 로 인덱싱</b>한다. 서버가 순서를 주므로 새 종이 늘어도 FE 배포가 필요 없다 —
 * 색을 서버에 뒀던 이유가 그것뿐이었다.
 *
 * <p>⚠️ <b>배열 순서로 색을 고르면 안 된다.</b> {@code observedOnly=true} 는 <b>건수 내림차순</b>이라
 * 배열 위치가 화면마다 다르다 — 같은 종이 대시보드와 통계에서 다른 색이 된다.
 */
public record SpeciesResponse(
        String species,
        String nameKo,
        String nameEn,
        String scientificName,
        /**
         * 필터 칩 정렬 순서이자 <b>프론트 팔레트 인덱스</b>. 종마다 고정이다.
         *
         * <p>⚠️ <b>{@code observedOnly=true} 에서는 null 이 나올 수 있다.</b> 마스터에 없는 코드가
         * detections 에 남아 있는 경우다({@code LEFT JOIN}). 지금은 새 종이 수신·검수 양쪽에서
         * 자동 등록되므로 <b>자동 등록을 붙이기 전에 들어온 옛 데이터</b>에서만 발생한다.
         * 프론트는 이때 회색("기타")으로 떨어뜨린다.
         */
        Integer displayOrder,
        /** {@code observedOnly=true} 일 때만 채워진다. 필터 칩 옆 개수 배지. */
        Long count
) {
}
