package com.waildscope.backend.domain.gold.controller;

import com.waildscope.backend.domain.gold.dto.GoldDateRange;
import com.waildscope.backend.domain.gold.dto.GoldItemsResponse;
import com.waildscope.backend.domain.gold.dto.GoldPageResponse;
import com.waildscope.backend.domain.gold.dto.RobotDailyActivityRow;
import com.waildscope.backend.domain.gold.dto.RobotFaultRow;
import com.waildscope.backend.domain.gold.dto.RobotMissionRow;
import com.waildscope.backend.domain.gold.dto.RobotStatusRow;
import com.waildscope.backend.domain.gold.dto.RobotTelemetryRow;
import com.waildscope.backend.domain.gold.service.GoldQueryService;
import com.waildscope.backend.global.common.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Gold 기반 로봇 운영 데이터. 화면 요구는 docs/CORE_AI_GOLD_API_HANDOFF.md 2.4.
 *
 * <p>★ <b>이 값들은 "지금" 이 아니다.</b> Airflow 가 하루 한 번 미는 스냅샷이라
 * 응답의 {@code snapshot.generatedAt} 이 곧 데이터 기준 시각이다. 로봇이 살아 있는지는
 * 여전히 {@code GET /robots/{robotUid}/devices} 의 {@code lastSeenAt} 으로 본다.
 *
 * <p>★ <b>지금은 전부 빈 값이 정상이다.</b> Core AI 가 보내는 로봇 6모델이 아직 비어 있어
 * ({@code row_count: 0}) 조회해도 행이 없다. 엔드포인트를 먼저 여는 이유는 수신부와 같다 —
 * 스냅샷이 과거를 소급해 주지 않으므로 프론트가 붙을 자리를 미리 만들어 둔다.
 *
 * <p>경로 식별자는 {@code robotUid} 다. 핸드오프 문서는 {@code deviceId} 로 적었지만 REST 경로는
 * 전부 {@code robotUid} 라 여기만 다르면 프론트가 두 식별자를 섞어 들고 다니게 된다 —
 * {@code deviceId} 로의 변환은 서버가 한다.
 */
@RestController
@RequestMapping("/api/v1/robots")
@RequiredArgsConstructor
public class GoldRobotController {

    private final GoldQueryService goldQueryService;

    /**
     * 팀 로봇 전체의 현재 상태 — 위치·배터리·현재 임무·충전 여부·미해제 장애 수.
     *
     * <p>★ <b>목록은 {@code robots} 에서 나온다.</b> 스냅샷에 없는 로봇도 이름만 담긴 행으로
     * 나오므로 로봇 목록 화면과 행 수가 어긋나지 않는다 — 그 대신 <b>대부분의 필드가 nullable</b> 이다.
     *
     * <p>경로가 {@code RobotController} 의 {@code /{robotUid}} 보다 먼저 잡힌다 —
     * 스프링이 리터럴 세그먼트를 경로변수보다 우선 매칭한다. {@code /detections/map} 과 같은 모양이다.
     * ⚠️ 그래서 {@code status} 라는 이름의 로봇이 생기면 그 로봇 상세를 못 부른다.
     * {@code robotUid} 는 서버가 {@code robot-001} 형태로 채번하므로 실제로는 일어나지 않는다.
     */
    @GetMapping("/status")
    public ApiResponse<GoldItemsResponse<RobotStatusRow>> statuses(
            @AuthenticationPrincipal Long userId,
            @RequestParam Long teamId) {
        return ApiResponse.success(goldQueryService.robotStatuses(teamId, userId));
    }

    /**
     * 일별 운영 KPI — 가동·임무 성공률·명령 성공률.
     *
     * <p>★ <b>성공률을 프론트가 다시 계산하지 말 것.</b> 분모가 "종료된 이벤트" 라
     * {@code missionStartedCount} 로 나누면 진행 중 임무가 실패로 잡힌다.
     * <b>{@code null} 은 0% 가 아니라 "셀 것이 없던 날"</b> 이므로 차트에서 선을 끊어야 한다.
     *
     * @param from KST 발생일, 양끝 포함. 생략하면 최근 7일
     */
    @GetMapping("/{robotUid}/daily-activity")
    public ApiResponse<GoldItemsResponse<RobotDailyActivityRow>> dailyActivity(
            @AuthenticationPrincipal Long userId,
            @PathVariable String robotUid,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {

        return ApiResponse.success(
                goldQueryService.robotDailyActivity(robotUid, userId, GoldDateRange.of(from, to)));
    }

    /**
     * 임무 이력. <b>종료된 임무만</b> 있다 — 진행 중인 것은 {@code GET /robots/status} 쪽에 있다.
     *
     * @param status {@code MISSION_COMPLETED} / {@code MISSION_FAILED}. 생략하면 전부
     */
    @GetMapping("/{robotUid}/missions")
    public ApiResponse<GoldPageResponse<RobotMissionRow>> missions(
            @AuthenticationPrincipal Long userId,
            @PathVariable String robotUid,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {

        return ApiResponse.success(
                goldQueryService.robotMissions(robotUid, userId, status, page, size));
    }

    /**
     * 장애 이력. 미해제({@code open: true})가 맨 위로 온다.
     *
     * <p>재발한 고장은 <b>{@code faultId} 가 새로 발급된다.</b> 재발 횟수는 {@code faultCode} 로 묶어 셀 것.
     */
    @GetMapping("/{robotUid}/faults")
    public ApiResponse<GoldItemsResponse<RobotFaultRow>> faults(
            @AuthenticationPrincipal Long userId,
            @PathVariable String robotUid,
            @RequestParam(defaultValue = "false") boolean openOnly) {

        return ApiResponse.success(goldQueryService.robotFaults(robotUid, userId, openOnly));
    }

    /**
     * 분 단위 센서 시계열 — 속도·경사·배터리·CPU온도.
     *
     * <p>★ <b>여기만 {@code from}/{@code to} 가 UTC 시각이다</b>(다른 Gold 조회는 KST 발생일).
     * 원본 버킷이 UTC 분이라 그대로 맞췄다.
     *
     * <p>★ <b>최대 24시간.</b> 넘기면 잘라 주지 않고 400 이다 — 조용히 자르면 없는 구간이
     * "데이터가 없는 시간" 으로 보인다. 생략하면 최근 24시간.
     */
    @GetMapping("/{robotUid}/telemetry")
    public ApiResponse<GoldItemsResponse<RobotTelemetryRow>> telemetry(
            @AuthenticationPrincipal Long userId,
            @PathVariable String robotUid,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to) {

        return ApiResponse.success(goldQueryService.robotTelemetry(robotUid, userId, from, to));
    }
}
