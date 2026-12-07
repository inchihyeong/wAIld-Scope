package com.waildscope.backend.domain.detection.mapper;

import com.waildscope.backend.domain.detection.dto.CorrectionItem;
import com.waildscope.backend.domain.detection.dto.DetectionDetailResponse;
import com.waildscope.backend.domain.detection.dto.DetectionSearchCondition;
import com.waildscope.backend.domain.detection.dto.DetectionSummaryResponse;
import com.waildscope.backend.domain.detection.dto.DetectionExportRow;
import com.waildscope.backend.domain.detection.dto.HeatmapResponse;
import com.waildscope.backend.domain.detection.dto.HeatmapSearchCondition;
import com.waildscope.backend.domain.detection.dto.MapMarkerResponse;
import com.waildscope.backend.domain.detection.dto.MapSearchCondition;
import com.waildscope.backend.domain.detection.dto.StatsPeriod;
import com.waildscope.backend.domain.detection.vo.Detection;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.session.ResultHandler;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Mapper
public interface DetectionMapper {

    /**
     * 엣지 장치 ID → 로봇. Core AI 는 {@code deviceId} 만 보내므로 여기서 로봇·팀을 찾는다.
     * 없으면 그 건은 저장할 수 없다 — 팀을 정할 근거가 사라지기 때문이다.
     */
    Optional<RobotRef> findRobotRefByDeviceId(@Param("deviceId") String deviceId);

    /**
     * eventId 기준 upsert. 이미 있으면 <b>AI 원본 컬럼만</b> 갱신한다.
     *
     * <p>반환값(affected rows)으로 신규/재전송을 판단하지 말 것.
     * Connector/J 가 기본적으로 "매칭된 행 수" 를 돌려줘서 재전송에도 1 이 나온다.
     */
    void upsert(@Param("d") Detection detection);

    /** eventId 로 행 id 를 찾는다. 신규/재전송 판단과 응답의 detectionId 에 모두 쓴다. */
    Optional<Long> findIdBySourceEventId(@Param("sourceEventId") String sourceEventId);

    /** 감지 목록 (GET /detections). 조건은 {@link DetectionSearchCondition} 참조. */
    List<DetectionSummaryResponse> search(@Param("c") DetectionSearchCondition condition);

    /** 위와 같은 조건의 전체 건수. 페이징 응답의 totalElements. */
    long countBy(@Param("c") DetectionSearchCondition condition);

    /** 감지 상세 (GET /detections/{id}). 팀 검증용 {@code teamId} 를 같이 싣는다. */
    Optional<DetectionDetailResponse.Row> findDetailById(@Param("id") Long id);

    /**
     * 지도 마커 (GET /detections/map).
     *
     * <p><b>{@code limit + 1} 건을 떠 온다.</b> 넘치면 잘렸다는 뜻이고,
     * 그래야 COUNT 쿼리를 따로 돌리지 않고 {@code truncated} 를 판정할 수 있다.
     */
    List<MapMarkerResponse.Marker> findMarkers(@Param("c") MapSearchCondition condition);

    /** 히트맵 격자. {@code ROUND(lat, precision)} 로 묶는다 — 지오해시는 필요 없다. */
    List<HeatmapResponse.Cell> findHeatmapCells(@Param("c") HeatmapSearchCondition condition);

    /** CSV 상한(50,000행) 검사용. 스트리밍을 시작하기 전에 센다. */
    long countForExport(@Param("p") StatsPeriod period);

    /**
     * CSV 스트리밍.
     *
     * <p><b>{@code List} 로 받지 않는다.</b> 5만 행을 객체로 올리면 수십 MB 가 힙에 뜨고
     * 동시 요청이 겹치면 그대로 위험해진다. {@link ResultHandler} 로 한 행씩 받아
     * 바로 응답 스트림에 쓴다.
     *
     * <p>{@code fetchSize = Integer.MIN_VALUE} 는 MySQL Connector/J 에게
     * <b>행 단위로 흘려 달라</b>고 하는 관용적 신호다. 없으면 드라이버가 결과를 통째로
     * 먼저 받아 버려서 {@code ResultHandler} 를 써도 메모리를 아끼지 못한다.
     */
    @Options(fetchSize = Integer.MIN_VALUE)
    void streamForExport(@Param("p") StatsPeriod period,
                         ResultHandler<DetectionExportRow> handler);

    /**
     * 검수 결과 반영 (PATCH .../verification).
     *
     * <p><b>{@code species} 가 null 이면 정정을 지운다.</b> 정정했다가 "AI 가 맞다"({@code VERIFIED})
     * 로 바꿨는데 정정값이 남아 있으면, 상태는 "AI 가 맞다" 인데 통계는 사람이 고친 종으로
     * 세는 모순이 생긴다.
     *
     * <p><b>{@code verifiedAt} 은 자바가 준다.</b> DB {@code NOW()} 를 쓰면 서버 타임존
     * 설정에 결과가 달라지는데, 그 설정이 어긋나는 건 이 프로젝트가 이미 겪은 함정이다.
     */
    void updateVerification(@Param("id") Long id,
                            @Param("status") String status,
                            @Param("species") String speciesCorrected,
                            @Param("verifiedBy") Long verifiedBy,
                            @Param("verifiedAt") LocalDateTime verifiedAt);

    /** 검수 직후 응답에 쓸 값. 검수자 이름까지 조인해서 한 번에 가져온다. */
    Optional<VerificationRow> findVerificationById(@Param("id") Long id);

    /**
     * Core AI 피드백 pull ({@code GET /internal/v1/corrections}).
     *
     * <p><b>{@code limit + 1} 건을 떠 온다.</b> 넘치면 다음 페이지가 있다는 뜻이라
     * COUNT 쿼리 없이 {@code hasMore} 를 판정할 수 있다 (지도 마커와 같은 수법).
     *
     * <p><b>정렬이 {@code (verified_at, id)} 다.</b> 계약이 요구하는 커서는 {@code verifiedAt}
     * 하나뿐이지만, 같은 초에 검수된 건이 여럿이면 정렬이 흔들려 페이지 경계가 호출마다
     * 달라진다. id 를 붙이면 경계가 고정된다 — 커서 형식은 그대로라 계약은 안 바뀐다.
     *
     * <p>{@code source_event_id} 가 없는 행은 뺀다. Core AI 가 매칭할 키가 그것뿐이라
     * null 을 보내면 저쪽에서 버려진다.
     */
    List<CorrectionItem> findCorrections(@Param("since") LocalDateTime since,
                                         @Param("limit") int limit);

    /**
     * 특정 {@code verifiedAt} 초에 걸린 검수 결과 전부.
     *
     * <p><b>페이지 경계가 한 초를 가를 때만 부른다.</b> 커서가 초 단위라 그 초의 일부만
     * 내보내면 {@code nextSince} 가 입력 커서와 같아지고, Core AI 는 같은 커서로 같은 페이지를
     * <b>영원히 다시 받는다.</b> 실제로 재현했다 — 더미 데이터가 57건을 한 초에 검수해 뒀다.
     */
    List<CorrectionItem> findCorrectionsAt(@Param("verifiedAt") LocalDateTime verifiedAt);

    /**
     * 개체 연결에 필요한 최소 정보 (6.4).
     *
     * <p>{@code individualId} 를 같이 주는 이유: 다른 개체로 옮기면 <b>이전 개체의 통계도
     * 다시 계산해야</b> 한다. 옛 값을 모르면 그쪽 {@code seenCount} 가 1 만큼 부풀어 남는다.
     */
    Optional<IndividualRef> findIndividualRefById(@Param("id") Long id);

    /** 감지 1건의 개체 연결 변경 (6.4). {@code individualId} 가 null 이면 해제다. */
    void updateIndividual(@Param("id") Long id, @Param("individualId") Long individualId);

    /** 병합 시 감지를 통째로 옮긴다 (6.5). 반환값은 옮긴 건수. */
    int moveIndividual(@Param("fromId") Long fromId, @Param("toId") Long toId);

    /** deviceId 조회 결과. 로봇 PK 와 소유 팀을 한 번에 가져온다. */
    record RobotRef(Long robotId, Long teamId) {
    }

    /** 개체 연결 대상 감지 1행. */
    record IndividualRef(Long id, Long teamId, Long individualId) {
    }

    /** 검수 응답 1행. 중첩 객체({@code verifiedBy})는 서비스가 접는다. */
    record VerificationRow(Long id,
                           Long teamId,
                           String verificationStatus,
                           String species,
                           String originalSpecies,
                           Long verifiedById,
                           String verifiedByName,
                           LocalDateTime verifiedAt) {
    }
}
