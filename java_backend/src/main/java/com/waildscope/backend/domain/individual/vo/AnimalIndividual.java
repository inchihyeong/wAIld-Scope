package com.waildscope.backend.domain.individual.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * animal_individuals 테이블에 대응하는 POJO.
 *
 * <p>같은 종이라도 생김새로 개체를 구분해 라벨을 붙인다. <b>"몇 번 봤나"(detections)와
 * "몇 마리인가"(여기)는 다른 숫자다</b> — 멧돼지 감지 17건이 17마리인지 한 마리를 17번 본
 * 것인지는 이 테이블 없이는 영원히 알 수 없다.
 *
 * <p><b>{@code teamId} 로 묶는 이유</b>: 로봇 1번이 본 검은 고양이와 로봇 2번이 본 검은 고양이가
 * 같은 개체일 수 있는데, {@code robotId} 에 묶으면 그걸 표현할 방법이 없다.
 *
 * <p><b>{@code firstSeenAt}/{@code lastSeenAt}/{@code seenCount} 는 파생값이다.</b>
 * 감지 연결이 바뀔 때마다 detections 에서 다시 계산한다({@code refreshStats}) —
 * 증감 연산으로 맞추면 해제·병합에서 어긋나고, 한번 어긋나면 되돌릴 방법이 없다.
 *
 * <p>{@code embedding} 은 지금 쓰지 않는다. MySQL 은 벡터 검색을 못 해서,
 * 자동 re-ID 로 갈 때는 애플리케이션 계산이나 별도 벡터 DB 가 필요하다.
 */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AnimalIndividual {
    private Long id;
    private Long teamId;
    private String species;
    private String label;

    /**
     * Core AI 의 {@code animalId}. 사람이 손으로 만든 개체는 null 이다.
     *
     * <p>{@code uk_indiv_source (team_id, source_animal_id)} 로 팀 안에서 유일하다.
     * MySQL 의 UNIQUE 는 NULL 을 서로 다른 값으로 보므로 수동 생성 개체(전부 null)와 공존한다.
     */
    private String sourceAnimalId;

    private String nickname;
    private IndividualStatus status;
    private Integer seenCount;
    private LocalDateTime firstSeenAt;
    private LocalDateTime lastSeenAt;
    private Long mergedIntoId;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime deletedAt;
}
