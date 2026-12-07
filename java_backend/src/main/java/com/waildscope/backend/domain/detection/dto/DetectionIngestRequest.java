package com.waildscope.backend.domain.detection.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * POST /internal/v1/detections 요청 봉투.
 *
 * <p>단건도 배열로 감싼다. 밀린 이벤트를 몰아 보낼 때 요청 수가 폭발하지 않게 하려는 것이다.
 * 빈 배열은 정상 요청으로 받는다({@code accepted: 0}) — 보낼 게 없는 배치를 에러로 만들 이유가 없다.
 */
public record DetectionIngestRequest(

        @NotNull
        @Size(max = 500, message = "배치는 한 번에 500건까지 보낼 수 있습니다.")
        @Valid
        List<DetectionEventRequest> events
) {
}
