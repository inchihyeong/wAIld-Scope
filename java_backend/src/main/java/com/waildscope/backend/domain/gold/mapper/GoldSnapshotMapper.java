package com.waildscope.backend.domain.gold.mapper;

import com.waildscope.backend.domain.gold.vo.GoldProjectionRun;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Mapper
public interface GoldSnapshotMapper {

    /** {@code gold_run_id} 로 기존 run 을 찾는다. 멱등 판정의 시작점이다. */
    Optional<GoldProjectionRun> findByRunId(@Param("goldRunId") String goldRunId);

    /** 새 run 을 {@code LOADING} 으로 만든다. */
    void insertRun(@Param("r") GoldProjectionRun run);

    /**
     * 모델 행 bulk insert.
     *
     * <p>⚠️ {@code table}·{@code columns} 가 {@code ${}} 로 꽂힌다 — SQL 인젝션이 되는 자리다.
     * <b>둘 다 {@code GoldModel} enum 상수에서만 온다</b>(요청 본문의 문자열이 여기 닿는 경로가 없다).
     * 감지 목록의 {@code ORDER BY ${sortColumn}} 과 같은 화이트리스트 패턴이다.
     *
     * @param rows 행마다 <b>{@code columns} 와 같은 순서</b>의 값 리스트.
     *             순서가 어긋나면 값이 엉뚱한 컬럼에 들어가는데 타입만 맞으면 DB 도 안 막아 준다
     */
    void insertRows(@Param("table") String table,
                    @Param("columns") List<String> columns,
                    @Param("goldRunId") String goldRunId,
                    @Param("rows") List<List<Object>> rows);

    /**
     * 새 run 을 {@code ACTIVE} 로 올린다.
     *
     * @return 바뀐 행 수. 0 이면 그 사이 다른 요청이 상태를 바꿨다는 뜻이다
     */
    int activate(@Param("goldRunId") String goldRunId,
                 @Param("activatedAt") LocalDateTime activatedAt,
                 @Param("totalRows") int totalRows);

    /** 기존 {@code ACTIVE} 를 전부 {@code SUPERSEDED} 로 내린다. 새 run 은 건드리지 않는다. */
    int supersedeOthers(@Param("goldRunId") String goldRunId);

    /** 실패한 run 에 사유를 남긴다. 왜 안 바뀌었는지가 로그에만 남으면 나중에 못 찾는다. */
    void markFailed(@Param("goldRunId") String goldRunId, @Param("reason") String reason);

    /**
     * 더 이상 조회되지 않는 run 의 행을 지운다.
     *
     * <p>조회는 {@code ACTIVE} 만 보므로 {@code SUPERSEDED}·{@code FAILED} 행은 죽은 무게다.
     * 텔레메트리가 로봇당 1440행/일이라 안 지우면 금방 커진다.
     */
    int deleteRowsOfRun(@Param("table") String table, @Param("goldRunId") String goldRunId);

    /** 그 run 에 실제로 들어간 행 수. 멱등 재응답에서 {@code loaded_rows} 를 만들 때 쓴다. */
    int countRowsOfRun(@Param("table") String table, @Param("goldRunId") String goldRunId);

    /** 정리 대상 run id. 지금 ACTIVE 인 것과 방금 만든 것은 제외한다. */
    List<String> findStaleRunIds(@Param("keepRunId") String keepRunId);

    /** 정리가 끝난 run 행 자체를 지운다. 이력이 필요하면 이 호출만 빼면 된다. */
    void deleteRuns(@Param("goldRunIds") List<String> goldRunIds);
}
