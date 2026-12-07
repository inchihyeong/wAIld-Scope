package com.waildscope.backend.domain.dashboard.mapper;

import com.waildscope.backend.domain.dashboard.dto.DashboardResponse;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;

@Mapper
public interface DashboardMapper {

    /**
     * 홈 지표 7개를 한 번에.
     *
     * <p>로봇·감지·개체 세 테이블에 걸쳐 있어 쿼리를 나누면 왕복이 일곱 번이다.
     * 스칼라 서브쿼리로 묶어 한 행으로 받는다.
     *
     * @param todayFrom 오늘의 시작(UTC). "오늘" 을 어느 타임존으로 끊을지는 서비스가 정한다 —
     *                  SQL 에서 {@code CURDATE()} 를 쓰면 DB 서버 타임존에 결과가 끌려간다.
     * @param todayTo   오늘의 끝(UTC, 배타적)
     */
    DashboardResponse findByTeamId(@Param("teamId") Long teamId,
                                   @Param("todayFrom") LocalDateTime todayFrom,
                                   @Param("todayTo") LocalDateTime todayTo);
}
