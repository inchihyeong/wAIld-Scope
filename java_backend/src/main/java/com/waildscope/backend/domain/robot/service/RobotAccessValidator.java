package com.waildscope.backend.domain.robot.service;

import com.waildscope.backend.domain.robot.mapper.RobotMapper;
import com.waildscope.backend.domain.robot.vo.Robot;
import com.waildscope.backend.domain.team.service.TeamService;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 로봇 관련 모든 요청의 관문. 팀 API 의 {@link TeamService#requireMember} 와 같은 모양이다.
 *
 * <p><b>검증을 여기 한 곳에 모은다.</b> 컨트롤러마다 흩뿌리면 새 엔드포인트를 추가할 때
 * 한 군데 빠뜨리고, 그 구멍으로 남의 팀 로봇을 조종할 수 있게 된다.
 *
 * <p>로봇이 없으면 404, 있는데 소속이 아니면 403 으로 구분한다.
 * 존재 자체를 숨길 필요는 없다 — {@code robotUid} 는 팀 안에서만 의미 있는 값이고
 * 초대·가입신청과 달리 개인정보가 걸려 있지 않다.
 */
@Component
@RequiredArgsConstructor
public class RobotAccessValidator {

    private final RobotMapper robotMapper;
    private final TeamService teamService;

    /** 조회·조종 — 팀원이면 누구나. */
    public Robot requireMember(String robotUid, Long userId) {
        Robot robot = findOrThrow(robotUid);
        teamService.requireMember(robot.getTeamId(), userId);
        return robot;
    }

    /** 등록·수정·삭제 — OWNER 또는 MANAGER (API_SPEC 0.3 권한표). */
    public Robot requireManage(String robotUid, Long userId) {
        Robot robot = findOrThrow(robotUid);
        teamService.requireManage(robot.getTeamId(), userId);
        return robot;
    }

    /** 조종 강제 회수 — OWNER 전용. 비상구라 최종 책임자 1명에게만 연다. */
    public Robot requireOwner(String robotUid, Long userId) {
        Robot robot = findOrThrow(robotUid);
        teamService.requireOwner(robot.getTeamId(), userId);
        return robot;
    }

    private Robot findOrThrow(String robotUid) {
        return robotMapper.findByUid(robotUid)
                .orElseThrow(() -> new BusinessException(ErrorCode.ROBOT_NOT_FOUND));
    }
}
