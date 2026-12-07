package com.waildscope.backend.domain.detection.service;

import com.waildscope.backend.domain.detection.dto.DetectionDetailResponse;
import com.waildscope.backend.domain.detection.dto.DetectionSearchCondition;
import com.waildscope.backend.domain.detection.dto.DetectionSummaryResponse;
import com.waildscope.backend.domain.detection.dto.HeatmapResponse;
import com.waildscope.backend.domain.detection.dto.HeatmapSearchCondition;
import com.waildscope.backend.domain.detection.dto.MapMarkerResponse;
import com.waildscope.backend.domain.detection.dto.MapSearchCondition;
import com.waildscope.backend.domain.detection.mapper.DetectionMapper;
import com.waildscope.backend.global.common.PageResponse;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import com.waildscope.backend.global.storage.ImageUrlResolver;
import com.waildscope.backend.domain.team.service.TeamService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * <b>핵심은 "객체 키가 그대로 프론트로 나가지 않는가" 다.</b>
 * 버킷이 퍼블릭 차단이라 키를 내보내면 이미지가 안 뜨고, 서명을 빠뜨려도
 * 예외가 안 나서 조용히 깨진다 — 그래서 단정으로 못 박는다.
 */
@ExtendWith(MockitoExtension.class)
class DetectionQueryServiceTest {

    private static final Long TEAM_ID = 4L;
    private static final Long USER_ID = 11L;
    private static final String KEY = "observations/device_id=JIRI-CAM-01/date=2026-06-15/abc/01.jpg";
    private static final String SIGNED = "https://bucket.s3.amazonaws.com/" + KEY + "?X-Amz-Signature=sig";

    @Mock DetectionMapper detectionMapper;
    @Mock TeamService teamService;
    @Mock ImageUrlResolver imageUrlResolver;
    @InjectMocks DetectionQueryService service;

    private static DetectionSearchCondition condition() {
        return DetectionSearchCondition.of(TEAM_ID, null, null, null, null, List.of(),
                null, null, false, null, 0, 20);
    }

    /** 매퍼가 실어 오는 값은 서명 전 객체 키다. */
    private static DetectionSummaryResponse rowWithKey() {
        return new DetectionSummaryResponse(
                4821L, "robot-001", "1번 산악로봇", "water_deer", "raccoon_dog",
                new BigDecimal("0.9234"), "UNVERIFIED",
                new BigDecimal("37.8213456"), new BigDecimal("128.5041234"),
                new BigDecimal("18.4"), new BigDecimal("81.2"),
                KEY, null, null, LocalDateTime.parse("2026-07-30T05:00:00"));
    }

    private static DetectionDetailResponse.Row detailRowWithKey() {
        return new DetectionDetailResponse.Row(
                4821L, TEAM_ID, "robot-001", "1번 산악로봇", "water_deer", "raccoon_dog",
                new BigDecimal("0.9234"), new BigDecimal("0.8030"), "UNVERIFIED",
                null, null, null,
                new BigDecimal("37.8213456"), new BigDecimal("128.5041234"),
                new BigDecimal("18.4"), new BigDecimal("81.2"),
                KEY, 1920, 1080, 1761,
                null, null, null,
                LocalDateTime.parse("2026-07-30T05:00:00"),
                LocalDateTime.parse("2026-07-30T05:00:05"));
    }

    @Test
    @DisplayName("목록의 이미지가 서명된 URL 로 바뀐다 — 객체 키가 새어 나가지 않는다")
    void listSignsImageKey() {
        given(detectionMapper.countBy(any())).willReturn(1L);
        given(detectionMapper.search(any())).willReturn(List.of(rowWithKey()));
        given(imageUrlResolver.resolve(KEY)).willReturn(SIGNED);

        PageResponse<DetectionSummaryResponse> page = service.search(condition(), 0, 20, USER_ID);

        assertThat(page.items()).singleElement()
                .extracting(DetectionSummaryResponse::imageUrl)
                .isEqualTo(SIGNED);
    }

    @Test
    @DisplayName("상세의 이미지도 서명된다")
    void detailSignsImageKey() {
        given(detectionMapper.findDetailById(4821L)).willReturn(Optional.of(detailRowWithKey()));
        given(imageUrlResolver.resolve(KEY)).willReturn(SIGNED);

        assertThat(service.getDetail(4821L, USER_ID).imageUrl()).isEqualTo(SIGNED);
    }

    @Test
    @DisplayName("0건이면 서명을 시도하지 않는다")
    void emptyPageSkipsSigning() {
        given(detectionMapper.countBy(any())).willReturn(0L);

        assertThat(service.search(condition(), 0, 20, USER_ID).items()).isEmpty();

        verify(detectionMapper, never()).search(any());
        verify(imageUrlResolver, never()).resolve(any());
    }

    /** 서명은 권한 검증을 통과한 뒤에만 일어나야 한다. 남의 팀 이미지는 URL 자체가 안 생긴다. */
    @Test
    @DisplayName("팀원이 아니면 서명도 조회도 하지 않는다")
    void blocksNonMemberBeforeSigning() {
        willThrow(new BusinessException(ErrorCode.FORBIDDEN_TEAM, "소속 팀이 아닙니다."))
                .given(teamService).requireMember(TEAM_ID, USER_ID);

        assertThatThrownBy(() -> service.search(condition(), 0, 20, USER_ID))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN_TEAM);

        verify(imageUrlResolver, never()).resolve(any());
        verify(detectionMapper, never()).search(any());
    }

    private static MapSearchCondition mapCondition(int limit) {
        return MapSearchCondition.of(TEAM_ID,
                new BigDecimal("37.0"), new BigDecimal("38.0"),
                new BigDecimal("127.0"), new BigDecimal("129.0"),
                null, null, null, limit);
    }

    private static List<MapMarkerResponse.Marker> markers(int count) {
        return java.util.stream.IntStream.range(0, count)
                .mapToObj(i -> new MapMarkerResponse.Marker((long) i, "water_deer",
                        new BigDecimal("37.5"), new BigDecimal("128.0"),
                        LocalDateTime.parse("2026-07-30T05:00:00")))
                .toList();
    }

    /** 잘렸는데 안 알려주면 프론트가 "이 영역엔 3건뿐" 이라고 잘못 읽는다. */
    @Test
    @DisplayName("limit 을 넘으면 잘라내고 truncated=true 를 준다")
    void marksTruncatedWhenOverLimit() {
        // limit 3 이면 매퍼는 4건을 떠 온다 (한 건 더 보고 판정)
        given(detectionMapper.findMarkers(any())).willReturn(markers(4));

        MapMarkerResponse response = service.getMarkers(mapCondition(3), USER_ID);

        assertThat(response.items()).hasSize(3);
        assertThat(response.truncated()).isTrue();
    }

    @Test
    @DisplayName("limit 이하면 그대로 주고 truncated=false 다")
    void notTruncatedWhenWithinLimit() {
        given(detectionMapper.findMarkers(any())).willReturn(markers(3));

        MapMarkerResponse response = service.getMarkers(mapCondition(3), USER_ID);

        assertThat(response.items()).hasSize(3);
        assertThat(response.truncated()).isFalse();
    }

    @Test
    @DisplayName("지도는 이미지를 서명하지 않는다")
    void mapDoesNotSignImages() {
        given(detectionMapper.findMarkers(any())).willReturn(markers(2));

        service.getMarkers(mapCondition(500), USER_ID);

        verify(imageUrlResolver, never()).resolve(any());
    }

    @Test
    @DisplayName("지도도 팀원이 아니면 막힌다")
    void mapBlocksNonMember() {
        willThrow(new BusinessException(ErrorCode.FORBIDDEN_TEAM, "소속 팀이 아닙니다."))
                .given(teamService).requireMember(TEAM_ID, USER_ID);

        assertThatThrownBy(() -> service.getMarkers(mapCondition(500), USER_ID))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN_TEAM);

        verify(detectionMapper, never()).findMarkers(any());
    }

    @Test
    @DisplayName("히트맵은 가장 진한 셀 값을 같이 준다")
    void heatmapReportsMaxCount() {
        given(detectionMapper.findHeatmapCells(any())).willReturn(List.of(
                new HeatmapResponse.Cell(new BigDecimal("37.8213"), new BigDecimal("128.5041"), 23),
                new HeatmapResponse.Cell(new BigDecimal("37.8214"), new BigDecimal("128.5042"), 7)));

        HeatmapResponse response = service.getHeatmap(
                HeatmapSearchCondition.of(TEAM_ID,
                        new BigDecimal("37.0"), new BigDecimal("38.0"),
                        new BigDecimal("127.0"), new BigDecimal("129.0"),
                        null, null, null, null), USER_ID);

        assertThat(response.cells()).hasSize(2);
        assertThat(response.maxCount()).isEqualTo(23);
    }

    @Test
    @DisplayName("히트맵이 0건이면 maxCount 는 0 이다")
    void heatmapEmptyMaxCountIsZero() {
        given(detectionMapper.findHeatmapCells(any())).willReturn(List.of());

        HeatmapResponse response = service.getHeatmap(
                HeatmapSearchCondition.of(TEAM_ID,
                        new BigDecimal("37.0"), new BigDecimal("38.0"),
                        new BigDecimal("127.0"), new BigDecimal("129.0"),
                        null, null, null, null), USER_ID);

        assertThat(response.cells()).isEmpty();
        assertThat(response.maxCount()).isZero();
    }

    @Test
    @DisplayName("없는 건은 404 다")
    void detailNotFound() {
        given(detectionMapper.findDetailById(9999L)).willReturn(Optional.empty());

        assertThatThrownBy(() -> service.getDetail(9999L, USER_ID))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.DETECTION_NOT_FOUND);
    }
}
