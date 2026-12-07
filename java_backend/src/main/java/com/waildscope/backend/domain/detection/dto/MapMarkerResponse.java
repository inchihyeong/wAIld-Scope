package com.waildscope.backend.domain.detection.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 지도 마커. 정본은 docs/API_SPEC.md 5.8.
 *
 * <p><b>이미지를 넣지 않는다</b> (5.8 확정). presigned URL 은 개당 550~650자라
 * 마커 2000개면 URL 문자열만 1.2MB 인데 그중 실제로 눌러보는 건 몇 개다.
 * 팝업을 열 때 {@code GET /detections/{id}}(5.3)로 받는다 — 그 API 가 이미 있다.
 *
 * <p>{@code speciesLabel}(국명)도 없다. 프론트가 {@code GET /species} 마스터를 캐시해 붙인다 (0.8).
 *
 * @param truncated {@code limit} 에 걸려 잘렸다는 표시. 화면에 "더 확대해서 보세요" 를 띄우는 근거다.
 *                  안 주면 프론트가 "이 영역엔 500건뿐" 이라고 잘못 읽는다.
 */
public record MapMarkerResponse(List<Marker> items, boolean truncated) {

    /** 마커를 찍는 데 필요한 최소 필드. 여기에 뭔가 더 붙이기 전에 2000개가 곱해진다는 걸 볼 것. */
    public record Marker(
            Long id,
            /** 표시용 확정 종. 정정됐으면 정정값 — 마커 색이 정정을 따라간다. */
            String species,
            BigDecimal lat,
            BigDecimal lng,
            LocalDateTime detectedAt
    ) {
    }
}
