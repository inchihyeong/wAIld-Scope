package com.waildscope.backend.domain.detection.dto;

/**
 * 이벤트 1건의 처리 결과. 정본은 docs/CORE_AI_SYNC.md 4.5.
 *
 * <p>{@code status} 는 셋뿐이다.
 * <ul>
 *   <li>{@code CREATED} — 새로 저장됨</li>
 *   <li>{@code UPDATED} — 이미 있던 {@code eventId} 라 원본 컬럼만 갱신 (사람의 정정은 유지)</li>
 *   <li>{@code REJECTED} — 이 건만 저장 실패. {@code error.code} 로 원인을 준다</li>
 * </ul>
 *
 * <p>거부 사유는 전부 <b>영구 오류</b>다. 재시도해도 같은 결과이므로 Core AI 는
 * 재전송하지 말고 로그를 봐야 한다.
 *
 * <p>성공 건의 {@code error} 와 거부 건의 {@code detectionId} 는 {@code null} 로 나간다.
 * 필드를 지우지 않는 이유는 응답 모양이 건마다 달라지면 파서가 분기를 더 타야 하기 때문이다.
 */
public record DetectionIngestResult(
        String eventId,
        Long detectionId,
        String status,
        Error error
) {

    /**
     * 거부 상태값. {@code isRejected()} 같은 헬퍼를 두지 않는다 —
     * Jackson 이 그걸 getter 로 잡아 계약에 없는 {@code "rejected": false} 필드를 응답에 끼워 넣는다.
     */
    public static final String REJECTED = "REJECTED";

    public record Error(String code, String message) {
    }

    public static DetectionIngestResult created(String eventId, Long detectionId) {
        return new DetectionIngestResult(eventId, detectionId, "CREATED", null);
    }

    public static DetectionIngestResult updated(String eventId, Long detectionId) {
        return new DetectionIngestResult(eventId, detectionId, "UPDATED", null);
    }

    public static DetectionIngestResult rejected(String eventId, String code, String message) {
        return new DetectionIngestResult(eventId, null, REJECTED, new Error(code, message));
    }
}
