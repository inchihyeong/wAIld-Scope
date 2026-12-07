package com.waildscope.backend.domain.robot.service;

import com.waildscope.backend.domain.control.mapper.ControlSessionMapper;
import com.waildscope.backend.domain.control.mqtt.RobotCommandPublisher;
import com.waildscope.backend.domain.control.vo.ActiveSession;
import com.waildscope.backend.domain.robot.dto.CreateRobotRequest;
import com.waildscope.backend.domain.robot.dto.ForceReleaseResponse;
import com.waildscope.backend.domain.robot.dto.RobotCreatedResponse;
import com.waildscope.backend.domain.robot.dto.RobotDetailResponse;
import com.waildscope.backend.domain.robot.dto.RobotSummaryResponse;
import com.waildscope.backend.domain.robot.mapper.RobotMapper;
import com.waildscope.backend.domain.robot.vo.Robot;
import com.waildscope.backend.domain.team.service.TeamService;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class RobotService {

    /** 등록이 동시에 겹쳐 uid 가 충돌했을 때 다시 시도하는 횟수. */
    private static final int UID_RETRY = 3;

    private final RobotMapper robotMapper;
    private final ControlSessionMapper controlSessionMapper;
    private final RobotAccessValidator accessValidator;
    private final TeamService teamService;
    private final RobotCommandPublisher commandPublisher;

    /** 로봇 목록 (4.1). 팀원이면 조회 가능. */
    public List<RobotSummaryResponse> getRobots(Long teamId, Long userId) {
        teamService.requireMember(teamId, userId);
        return robotMapper.findSummariesByTeamId(teamId, userId);
    }

    /** 로봇 상세 (4.2). */
    public RobotDetailResponse getDetail(String robotUid, Long userId) {
        accessValidator.requireMember(robotUid, userId);
        return robotMapper.findDetailByUid(robotUid, userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.ROBOT_NOT_FOUND));
    }

    /**
     * 로봇 등록 (4.3, OWNER·MANAGER).
     *
     * <p><b>네트워크로는 아무 일도 하지 않는다.</b> 로봇은 서버에 접속하지 않고
     * 브로커에서 만나기 때문에, 등록이 만드는 건 {@code robotUid}(= MQTT 토픽 이름)와
     * 팀 소유권(= 권한 판단 근거)뿐이다. 로봇이 꺼져 있어도 등록된다.
     */
    @Transactional
    public RobotCreatedResponse create(CreateRobotRequest request, Long userId) {
        teamService.requireManage(request.teamId(), userId);

        // uid 는 조회+INSERT 사이가 원자적이지 않다. 충돌은 uk_robots_uid 가 막고 여기서 재시도한다.
        for (int attempt = 1; attempt <= UID_RETRY; attempt++) {
            Robot robot = Robot.builder()
                    .teamId(request.teamId())
                    .robotUid(nextRobotUid())
                    .name(request.name())
                    .deviceId(request.deviceId())
                    .build();
            try {
                robotMapper.insert(robot);
                return new RobotCreatedResponse(robot.getId(), robot.getRobotUid(),
                        robot.getName(), robot.getDeviceId());
            } catch (DuplicateKeyException e) {
                // ★ 두 유니크 제약이 같은 예외로 온다. 구분하지 않으면 deviceId 중복이
                //    uid 재시도 루프에 삼켜져 3번 헛돌고 "식별자 생성 실패"(500)로 나간다 —
                //    사용자는 고칠 수 있는 입력 오류인데 서버 탓으로 읽는다.
                requireNotDuplicateDevice(e);
                log.warn("robotUid 충돌, 재시도 {}/{}: {}", attempt, UID_RETRY, robot.getRobotUid());
            }
        }
        throw new BusinessException(ErrorCode.INTERNAL_ERROR, "로봇 식별자 생성에 실패했습니다. 다시 시도해 주세요.");
    }

    /**
     * {@code uk_robots_device} 위반이면 409 로 즉시 끊는다.
     *
     * <p>제약 이름으로 판단한다. DB 가 알려주는 유일한 단서라 어쩔 수 없지만,
     * <b>{@code schema.sql} 에서 이 제약 이름을 바꾸면 여기도 같이 고쳐야 한다.</b>
     * 안 고치면 deviceId 중복이 다시 500 으로 새어 나간다.
     */
    private void requireNotDuplicateDevice(DuplicateKeyException e) {
        String message = e.getMostSpecificCause().getMessage();
        if (message != null && message.contains("uk_robots_device")) {
            throw new BusinessException(ErrorCode.DUPLICATE_DEVICE_ID);
        }
    }

    /**
     * 로봇 수정 (4.4, OWNER·MANAGER). 표시명과 엣지 장치 ID.
     *
     * <h2>★ {@code deviceId} 는 한 번만 정할 수 있다 (2026-08-04)</h2>
     * <b>이미 값이 있으면 바꿀 수 없다.</b> {@code deviceId} 가 LiveKit 룸 이름이자
     * MQTT 토픽 키가 됐기 때문이다. 바꾸는 순간:
     * <ul>
     *   <li>로봇은 <b>옛 토픽을 구독한 채</b> 남아 START·estop 을 못 받는다</li>
     *   <li>시청자는 새 룸으로, 라파는 옛 룸으로 들어가 영상이 안 붙는다</li>
     *   <li>AWS IoT 정책이 {@code deviceId} 기준이라 인증도 어긋난다</li>
     * </ul>
     * 셋 다 <b>에러가 하나도 안 나고 "안 된다" 로만 보인다.</b> 로봇 설정을 같이 바꾸지 않는
     * 한 되돌릴 방법이 화면에 없으므로 아예 막는다.
     *
     * <p><b>{@code null} 이던 값을 채우는 것은 허용한다.</b> 등록 시 필수로 바뀌기 전에 만들어진
     * 옛 로봇이 남아 있고, 그건 아직 어느 토픽에도 묶여 있지 않아 위험이 없다.
     * 장치를 진짜로 교체해야 하면 로봇을 새로 등록하는 게 맞다 — 감지 이력이 섞이지 않는다.
     */
    @Transactional
    public RobotDetailResponse update(String robotUid, String name, String deviceId, Long userId) {
        Robot robot = accessValidator.requireManage(robotUid, userId);
        requireDeviceIdNotChanged(robot, deviceId);
        try {
            robotMapper.update(robotUid, name, deviceId);
        } catch (DuplicateKeyException e) {
            requireNotDuplicateDevice(e);
            throw e;
        }
        return getDetail(robotUid, userId);
    }

    /**
     * 이미 정해진 {@code deviceId} 를 다른 값으로 바꾸려 하면 막는다.
     *
     * <p>{@code null}(안 보냄)과 같은 값 재전송은 통과시킨다 — 이름만 바꾸려는 요청이
     * 장치 필드를 같이 실어 보내는 건 정상이고, 거기서 400 을 내면 이름도 못 고친다.
     */
    private void requireDeviceIdNotChanged(Robot robot, String deviceId) {
        String current = robot.getDeviceId();
        if (deviceId == null || current == null || current.equals(deviceId)) {
            return;
        }
        throw new BusinessException(ErrorCode.INVALID_INPUT,
                "장치 ID 는 등록 후 변경할 수 없습니다. 영상 룸 이름과 MQTT 토픽이 이 값이라"
                        + " 바꾸면 로봇이 신호를 받지 못합니다. 장치를 교체했다면 로봇을 새로 등록해 주세요."
                        + " (현재: " + current + ")");
    }

    /**
     * 로봇 삭제 (4.5, OWNER·MANAGER). 소프트 삭제라 감지 이력은 남는다.
     *
     * <p><b>조종 중이면 거부한다.</b> 삭제해도 로봇은 여전히 브로커에 붙어 명령을 기다리는데,
     * 서버 쪽 권한 검증만 사라지면 "관리 대상이 아닌데 움직이는 로봇"이 된다.
     */
    @Transactional
    public void delete(String robotUid, Long userId) {
        Robot robot = accessValidator.requireManage(robotUid, userId);

        if (controlSessionMapper.findLiveByRobotId(robot.getId()).isPresent()) {
            throw new BusinessException(ErrorCode.CONTROL_OCCUPIED);
        }
        robotMapper.softDelete(robotUid);
    }

    /**
     * 조종 강제 회수 (7.4, OWNER 전용). 세션이 꼬였을 때의 비상구다.
     *
     * <p>해제할 세션이 없어도 200 을 준다 — <b>비상구는 멱등해야 한다.</b>
     * 급할 때 두 번 누르는 건 정상 행동이고, 두 번째에 에러를 띄우면 사용자는
     * 첫 번째도 실패한 줄 안다.
     *
     * <p>세션을 닫은 뒤 정지를 보낸다. 순서가 중요하다 — 정지를 먼저 보내면
     * 아직 살아 있는 옛 조종자의 MOVE 가 그 뒤에 도착해 로봇이 다시 움직인다.
     *
     * <p>★ <b>정지를 E-stop 으로 보낸다.</b> 예전엔 {@code robot/{uid}/cmd} 로 중립 주행값을
     * 보냈는데, LiveKit 전환으로 그 토픽이 폐기되면서 <b>아무도 구독하지 않는 곳에 쏘고 있었다</b> —
     * 로그에는 "정지 발행"이 찍히는데 로봇은 그대로 굴러간다. 조종 명령이 DataChannel 로
     * 옮겨간 지금, 서버가 로봇을 세울 수 있는 살아 있는 경로는 {@code estop} 하나뿐이다.
     */
    @Transactional
    public ForceReleaseResponse forceRelease(String robotUid, Long userId) {
        Robot robot = accessValidator.requireOwner(robotUid, userId);

        Optional<ActiveSession> live = controlSessionMapper.findLiveByRobotId(robot.getId());
        if (live.isEmpty()) {
            emergencyStop(robot.getDeviceId());
            return new ForceReleaseResponse(robotUid, null, null);
        }

        ActiveSession session = live.get();
        if (controlSessionMapper.forceRelease(session.id()) == 0) {
            // 다른 관리자가 방금 회수했다. 이미 목적은 달성됐으므로 성공으로 본다.
            emergencyStop(robot.getDeviceId());
            return new ForceReleaseResponse(robotUid, null, null);
        }

        // MQTT 토픽 키는 deviceId 다 (2026-08-04). robotUid 로 쏘면 라파가 구독하지 않는
        // 토픽에 나가 로그엔 성공이 찍히고 로봇은 안 선다 — 폐기된 cmd 토픽 사고(A-20)와 같다.
        emergencyStop(robot.getDeviceId());
        log.info("조종 강제 회수: robotUid={}, sessionId={}, from={}",
                robotUid, session.id(), session.userName());
        return new ForceReleaseResponse(robotUid, session.id(), session.userName());
    }

    /**
     * 비상정지 발행. <b>실패해도 예외를 밖으로 내보내지 않는다.</b>
     *
     * <p>{@code publishEstop} 은 원래 던지도록 만들어져 있다(안 가면 로봇이 계속 움직이므로
     * 호출자가 알아야 한다). 그런데 여기서 그대로 터지면 {@code @Transactional} 이 말려
     * <b>방금 닫은 세션이 되살아난다</b> — 브로커가 죽어 있는 동안 회수 버튼을 몇 번을 눌러도
     * 같은 지점에서 막히고, 조종권은 옛 사용자에게 남는다.
     *
     * <p>세션을 닫는 것과 로봇을 세우는 것 중 <b>DB 쪽은 반드시 성공시키고</b>,
     * 정지 실패는 에러 로그로 남긴다. 로봇을 세우는 최종 책임은 어차피 라파 워치독에 있다.
     */
    private void emergencyStop(String deviceId) {
        try {
            commandPublisher.publishEstop(deviceId);
        } catch (BusinessException e) {
            log.error("강제 회수 중 비상정지 발행 실패 — 로봇이 계속 움직일 수 있다: deviceId={}", deviceId);
        }
    }

    /** {@code robot-001} 형식. 사람이 옮겨 적어야 하는 값이라 짧고 규칙적으로 만든다. */
    private String nextRobotUid() {
        return String.format("robot-%03d", robotMapper.findNextUidSequence());
    }
}
