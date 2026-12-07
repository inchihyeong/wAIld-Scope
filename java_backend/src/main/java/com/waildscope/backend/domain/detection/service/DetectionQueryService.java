package com.waildscope.backend.domain.detection.service;

import com.waildscope.backend.domain.detection.dto.DetectionDetailResponse;
import com.waildscope.backend.domain.detection.dto.DetectionSearchCondition;
import com.waildscope.backend.domain.detection.dto.DetectionSummaryResponse;
import com.waildscope.backend.domain.detection.dto.HeatmapResponse;
import com.waildscope.backend.domain.detection.dto.HeatmapSearchCondition;
import com.waildscope.backend.domain.detection.dto.MapMarkerResponse;
import com.waildscope.backend.domain.detection.dto.MapSearchCondition;
import com.waildscope.backend.domain.detection.mapper.DetectionMapper;
import com.waildscope.backend.domain.team.service.TeamService;
import com.waildscope.backend.global.common.PageResponse;
import com.waildscope.backend.global.storage.ImageUrlResolver;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 감지 조회. 정본은 docs/API_SPEC.md 5.2.
 *
 * <p>수신({@link DetectionIngestService})과 클래스를 나눈 이유는 접근 주체가 다르기 때문이다 —
 * 수신은 Core AI 가 API Key 로, 조회는 사용자가 JWT + 팀 소속으로 들어온다.
 * 한 클래스에 두면 권한 검증을 어느 메서드에 걸어야 하는지가 흐려진다.
 */
@Service
@RequiredArgsConstructor
public class DetectionQueryService {

    /** 한 번에 가져갈 수 있는 최대 건수. 프론트가 size=100000 을 보내 DB 를 긁는 걸 막는다. */
    private static final int MAX_SIZE = 200;

    private final DetectionMapper detectionMapper;
    private final TeamService teamService;
    private final ImageUrlResolver imageUrlResolver;

    public PageResponse<DetectionSummaryResponse> search(DetectionSearchCondition condition,
                                                         int page, int size, Long userId) {
        // 팀 소속이 곧 감지 접근 권한이다. 남의 팀 데이터는 여기서 막힌다.
        // ★ 이미지 서명도 이 검증을 통과한 뒤에만 일어난다 — 남의 팀 이미지는 URL 자체가 안 만들어진다.
        teamService.requireMember(condition.teamId(), userId);

        long total = detectionMapper.countBy(condition);
        // 총건수가 0이면 목록 쿼리를 돌릴 이유가 없다. 빈 화면에서 매번 두 번 나가는 걸 줄인다.
        List<DetectionSummaryResponse> items = total == 0
                ? List.of()
                : detectionMapper.search(condition).stream()
                        // 매퍼가 실어 온 건 S3 객체 키다. 여기서 서명해야 브라우저가 연다.
                        .map(row -> row.withImageUrl(imageUrlResolver.resolve(row.imageUrl())))
                        .toList();

        return PageResponse.of(items, page, size, total);
    }

    /**
     * 감지 상세 (7장).
     *
     * <p>목록과 달리 {@code teamId} 파라미터가 없다 — 행에 실린 팀으로 권한을 판단한다.
     * 없는 건은 {@code 404}, 남의 팀 건은 {@code 403 FORBIDDEN_TEAM} 이다
     * (로봇 도메인과 같은 규칙. 명세 8장도 403 으로 못 박혀 있다).
     */
    public DetectionDetailResponse getDetail(Long detectionId, Long userId) {
        DetectionDetailResponse.Row row = detectionMapper.findDetailById(detectionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.DETECTION_NOT_FOUND));

        teamService.requireMember(row.teamId(), userId);

        return DetectionDetailResponse.from(row, imageUrlResolver.resolve(row.imageKey()));
    }

    /**
     * 지도 마커 (5.8).
     *
     * <p>{@code limit + 1} 건을 떠 와서 넘치면 잘라내고 {@code truncated} 로 알린다.
     * COUNT 를 따로 돌리면 2000건 범위에서 스캔이 두 번이라 그만한 값이 없다.
     *
     * <p>이미지는 넣지 않으므로 {@link ImageUrlResolver} 를 부르지 않는다 — 팝업은 상세로 받는다.
     */
    public MapMarkerResponse getMarkers(MapSearchCondition condition, Long userId) {
        teamService.requireMember(condition.teamId(), userId);

        List<MapMarkerResponse.Marker> markers = detectionMapper.findMarkers(condition);

        boolean truncated = markers.size() > condition.limit();
        return new MapMarkerResponse(
                truncated ? markers.subList(0, condition.limit()) : markers,
                truncated);
    }

    /**
     * 히트맵 격자 (5.9).
     *
     * <p>{@code maxCount} 를 서버가 같이 준다. 프론트가 색 농도를 정규화하는 분모라
     * 안 주면 클라이언트가 전체를 다시 훑어야 한다.
     */
    public HeatmapResponse getHeatmap(HeatmapSearchCondition condition, Long userId) {
        teamService.requireMember(condition.teamId(), userId);

        List<HeatmapResponse.Cell> cells = detectionMapper.findHeatmapCells(condition);
        long maxCount = cells.stream()
                .mapToLong(HeatmapResponse.Cell::count)
                .max()
                .orElse(0);

        return new HeatmapResponse(cells, maxCount);
    }

    /** 프론트가 보낸 페이지 크기를 안전한 범위로 자른다. */
    public static int clampSize(int size) {
        if (size <= 0) {
            return 20;
        }
        return Math.min(size, MAX_SIZE);
    }
}
