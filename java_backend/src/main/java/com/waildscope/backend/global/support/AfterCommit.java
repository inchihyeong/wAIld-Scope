package com.waildscope.backend.global.support;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 트랜잭션이 커밋된 <b>뒤에</b> 실행한다. 없으면 그냥 바로 실행한다.
 *
 * <h2>왜 필요한가 — 트랜잭션 안에서 네트워크를 기다리면 안 된다</h2>
 * MQTT 발행은 브로커가 죽어 있거나 자격증명이 틀리면 수 초를 기다린다. 그걸
 * {@code @Transactional} 메서드 안에서 하면 그동안 <b>DB 커넥션을 쥐고 있다.</b>
 * 요청이 몰리면 커넥션 풀(기본 10)이 말라 <b>MQTT 와 아무 상관 없는 API 까지 통째로
 * 멈춘다</b> — 밖에서 보면 데드락과 구분되지 않는다. 실제로 이 경로로 한 번 겪었다.
 *
 * <p><b>커밋 뒤로 미루는 것이 의미상으로도 맞다.</b> 예전 코드에도 "MQTT START 는 세션을
 * 넣은 뒤에 보낸다 — 순서가 반대면 라파가 붙었는데 DB 저장이 실패해 아무도 안 보는 상태로
 * 송출이 남는다"는 주석이 있었다. 커밋 후 실행은 그걸 더 확실하게 지킨다:
 * <b>롤백되면 발행 자체가 일어나지 않는다.</b>
 *
 * <p>⚠️ <b>커밋 후라 실패해도 되돌릴 수 없다.</b> 여기 넘기는 작업은 실패가 안전한 쪽으로
 * 기울어야 한다 — START 가 유실되면 갱신 스케줄러가 다시 밀고, STOP 이 유실되면
 * 라파 자체 타임아웃이 받아 준다. 던진 예외는 호출자에게 전달되지 않으므로
 * <b>작업 스스로 로그를 남겨야 한다.</b>
 */
public final class AfterCommit {

    private AfterCommit() {
    }

    public static void run(Runnable action) {
        // 트랜잭션 밖에서 부르는 경우(테스트, 스케줄러의 비트랜잭션 경로)에는 그대로 실행한다.
        // 여기서 조용히 건너뛰면 START 가 영영 안 나가고 원인을 찾을 단서도 없다.
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }
}
