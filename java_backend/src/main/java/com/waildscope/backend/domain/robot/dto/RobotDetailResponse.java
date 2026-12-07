package com.waildscope.backend.domain.robot.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 로봇 상세 (API_SPEC 4.2). 목록에 팀 정보·방위각·오늘 탐지 수를 더한 형태.
 *
 * <p>⚠️ <b>{@code heading} 은 항상 null 이다.</b> 명세 4.2 는 값을 약속하는데
 * {@code robots} 테이블에 저장할 컬럼이 없다. 그리고 애초에 <b>라파가 방위각을 주는지가
 * 미결</b>이다 (`EMBEDDED_SYNC.md` T-1 질문 3 — GPS 모듈 유무부터 확인 대기).
 * 데이터 출처가 정해지면 컬럼을 추가한다. 시각화 명세 3.1 도 heading 을 nullable 로
 * 잡아 뒀으므로 null 응답 자체는 계약 위반이 아니다.
 */
public record RobotDetailResponse(
        Long id,
        String robotUid,
        String name,
        /**
         * 엣지 장치 ID. Core AI 가 감지를 보낼 때 쓰는 매핑 키다.
         * <b>null 이면 그 로봇의 감지는 전부 거부된다</b>({@code UNKNOWN_DEVICE}) —
         * 화면에서 "장치 미연결" 로 눈에 띄게 보여줄 것.
         */
        String deviceId,
        Long teamId,
        String teamName,
        Integer batteryLevel,
        BigDecimal lat,
        BigDecimal lng,
        BigDecimal heading,
        LocalDateTime lastSeenAt,
        String occupiedBy,
        boolean occupiedByMe,
        int todayDetectionCount,
        LocalDateTime createdAt
) {}
