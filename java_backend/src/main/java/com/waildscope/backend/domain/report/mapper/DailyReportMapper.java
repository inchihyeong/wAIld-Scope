package com.waildscope.backend.domain.report.mapper;

import com.waildscope.backend.domain.report.vo.DailyReport;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Mapper
public interface DailyReportMapper {

    /**
     * 저장 전 존재 확인.
     *
     * <p>★ <b>{@code upsert} 의 affected rows 로 신규/갱신을 가르지 않는다.</b>
     * Connector/J 가 기본으로 "매칭된 행 수" 를 돌려줘서 <b>내용이 같은 재전송에도 1</b> 이 나온다
     * — 그걸 믿으면 응답의 {@code CREATED}/{@code UPDATED} 가 늘 거짓말이 된다.
     */
    boolean existsByDate(@Param("reportDate") LocalDate reportDate);

    /**
     * 있으면 덮어쓴다.
     *
     * <p>★ <b>Gold 스냅샷과 정반대다.</b> 저긴 같은 id 로 다른 내용이 오면 409 인데,
     * 리포트는 <b>다시 생성한 최신본이 유효하다</b>(계약 3장). 여기서 409 를 주면
     * Airflow 재시도 루프에 갇힌다(계약 0장).
     *
     * <p>충돌 판정은 {@code uk_daily_report_date} — {@code report_id} 가 아니다.
     * 리포트를 재생성해 id 가 달라져도 그날 것을 덮어써야 한다.
     */
    void upsert(@Param("r") DailyReport report);

    /** 상세. {@code body} 를 포함한다. */
    Optional<DailyReport> findByDate(@Param("reportDate") LocalDate reportDate);

    /**
     * 목록. <b>{@code body} 를 조회하지 않는다</b> — 64KB × 기간이면 응답이 통째로 커진다.
     * 최근 날짜부터 준다.
     */
    List<DailyReport> findSummaries(@Param("from") LocalDate from,
                                    @Param("to") LocalDate to,
                                    @Param("limit") int limit);
}
