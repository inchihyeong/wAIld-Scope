package com.waildscope.backend.domain.individual.service;

import com.waildscope.backend.domain.detection.mapper.DetectionMapper;
import com.waildscope.backend.domain.individual.dto.AssignIndividualResponse;
import com.waildscope.backend.domain.individual.dto.CreateIndividualRequest;
import com.waildscope.backend.domain.individual.dto.IndividualCreatedResponse;
import com.waildscope.backend.domain.individual.dto.IndividualSearchCondition;
import com.waildscope.backend.domain.individual.dto.IndividualSummaryResponse;
import com.waildscope.backend.domain.individual.dto.MergeIndividualRequest;
import com.waildscope.backend.domain.individual.dto.MergeIndividualResponse;
import com.waildscope.backend.domain.individual.dto.UpdateIndividualRequest;
import com.waildscope.backend.domain.individual.mapper.IndividualMapper;
import com.waildscope.backend.domain.individual.vo.AnimalIndividual;
import com.waildscope.backend.domain.individual.vo.IndividualStatus;
import com.waildscope.backend.domain.species.service.SpeciesService;
import com.waildscope.backend.domain.team.service.TeamService;
import com.waildscope.backend.global.common.PageResponse;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 개체 식별(re-ID). 정본은 docs/API_SPEC.md 6장.
 *
 * <h2>이 기능이 푸는 문제</h2>
 * {@code detections} 만으로는 <b>"몇 번 봤나"</b> 밖에 못 센다. 멧돼지 감지 17건이
 * 17마리인지 한 마리를 17번 본 것인지 구분이 안 되는데, 야생동물 연구에서 이 둘은
 * 개체수 추정과 활동량이라는 완전히 다른 값이다.
 *
 * <h2>권한은 팀원 전원이다</h2>
 * 개체 라벨링은 연구자의 본업이라 관리자로 묶으면 병목이 된다 — 검수(5.4)와 같은 판단이다.
 *
 * <h2>파생값은 항상 다시 센다</h2>
 * {@code seenCount}·{@code firstSeenAt}·{@code lastSeenAt} 은 detections 에서 재계산한다
 * ({@code refreshStats}). 증감 연산은 해제·병합에서 어긋나고, <b>파생값은 한번 틀어지면
 * 나중에 봐도 틀렸는지 알 수 없다.</b>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IndividualService {

    /** 라벨 채번이 동시에 겹쳤을 때 다시 시도하는 횟수. robotUid 채번과 같은 값이다. */
    private static final int LABEL_RETRY = 3;

    /**
     * 병합 사슬을 따라갈 최대 깊이.
     *
     * <p>A→B 뒤에 B→C 가 가능하므로 사슬은 실제로 생긴다(병합 API 는 <b>대상</b>이 MERGED 인
     * 것만 막는다). 순환은 만들 수 없지만, 데이터가 깨져 A→B→A 가 되면 무한 루프라
     * 상한을 둔다 — 상한에 걸리면 마지막으로 본 개체에 붙인다.
     */
    private static final int MERGE_CHAIN_LIMIT = 10;

    private final IndividualMapper individualMapper;
    private final DetectionMapper detectionMapper;
    private final TeamService teamService;
    private final SpeciesService speciesService;

    /** 개체 목록 (6.1). */
    public PageResponse<IndividualSummaryResponse> search(IndividualSearchCondition condition,
                                                          int page, int size, Long userId) {
        teamService.requireMember(condition.teamId(), userId);

        long total = individualMapper.countBy(condition);
        // 건수가 0 이면 목록 쿼리를 돌릴 이유가 없다. 개체는 기능을 안 켠 팀이 대부분이라
        // 이 분기가 실제로 대부분의 호출을 차지한다.
        List<IndividualSummaryResponse> items =
                total == 0 ? List.of() : individualMapper.search(condition);

        return PageResponse.of(items, page, size, total);
    }

    /**
     * 개체 생성 (6.2).
     *
     * <p>{@code detectionId} 를 주면 그 감지를 곧바로 연결한다. 생성과 연결을 <b>한 트랜잭션</b>으로
     * 묶는 이유는, 개체만 만들어지고 연결이 실패하면 감지 0건짜리 유령 개체가 남기 때문이다.
     *
     * <p><b>종을 마스터에 자동 등록한다.</b> 개체는 사람이 자유 입력한 종으로도 만들 수 있어
     * (AI팀이 전체 어휘를 못 준다) 마스터에 없으면 차트에서 이 종만 색이 빠진다 — 검수 정정과 같은 처리다.
     */
    @Transactional
    public IndividualCreatedResponse create(CreateIndividualRequest request, Long userId) {
        teamService.requireMember(request.teamId(), userId);

        String species = request.normalizedSpecies();
        speciesService.registerIfAbsent(species);

        // 감지를 먼저 검증한다. 개체를 만든 뒤에 감지가 남의 팀 것으로 밝혀지면
        // 롤백은 되지만 라벨 번호는 이미 소모된 상태가 될 수 있다.
        DetectionMapper.IndividualRef detection = findDetectionForLink(request.detectionId(), request.teamId());

        AnimalIndividual individual =
                insertWithLabel(request.teamId(), species, request.normalizedNickname(), null);

        long seenCount = 0;
        if (detection != null) {
            detectionMapper.updateIndividual(detection.id(), individual.getId());
            individualMapper.refreshStats(individual.getId());
            seenCount = 1;
        }

        return new IndividualCreatedResponse(
                individual.getId(), species, individual.getLabel(), individual.getNickname(), seenCount);
    }

    /** 개체 수정 (6.3). {@code label} 은 바꿀 수 없다. */
    @Transactional
    public IndividualSummaryResponse update(Long individualId, UpdateIndividualRequest request, Long userId) {
        AnimalIndividual individual = requireAccessible(individualId, userId);

        // MERGED 는 병합 API 만 만든다. 여기서 열면 merged_into_id 가 빈 채로 상태만 MERGED 인
        // 행이 생겨 목록에서는 사라지는데 어디로 합쳐졌는지는 알 수 없게 된다.
        if (request.status() != null && !request.status().isAssignableByUser()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "MERGED 는 병합 API 로만 지정할 수 있습니다.");
        }
        requireNotMerged(individual);

        individualMapper.update(
                individualId,
                request.changesNickname(),
                request.normalizedNickname(),
                request.status() == null ? null : request.status().name());

        return individualMapper.findSummaryById(individualId)
                .orElseThrow(() -> new IllegalStateException(
                        "수정 직후 개체를 찾지 못했다. individualId=" + individualId));
    }

    /**
     * 감지에 개체 지정·해제 (6.4).
     *
     * <p>★ <b>이전 개체와 새 개체의 통계를 모두 다시 계산한다.</b> 옮기기만 하고 예전 쪽을
     * 안 고치면 그 개체의 {@code seenCount} 가 영구히 1 만큼 부풀어 남는다.
     */
    @Transactional
    public AssignIndividualResponse assign(Long detectionId, Long individualId, Long userId) {
        DetectionMapper.IndividualRef detection = detectionMapper.findIndividualRefById(detectionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.DETECTION_NOT_FOUND));
        teamService.requireMember(detection.teamId(), userId);

        String label = null;
        if (individualId != null) {
            AnimalIndividual target = requireAccessible(individualId, userId);
            requireNotMerged(target);
            // 남의 팀 개체에 우리 팀 감지를 붙이면 두 팀의 집계가 서로 오염된다.
            requireSameTeam(target, detection.teamId());
            label = target.getLabel();
        }

        detectionMapper.updateIndividual(detectionId, individualId);
        refreshBoth(detection.individualId(), individualId);

        return new AssignIndividualResponse(detectionId, individualId, label);
    }

    /**
     * 개체 병합 (6.5).
     *
     * <p>원본을 <b>지우지 않는다.</b> {@code status=MERGED} + {@code merged_into_id} 로 남긴다 —
     * re-ID 는 반드시 틀리므로 "같다고 봤다" 는 판단 자체가 되짚을 수 있어야 한다.
     */
    @Transactional
    public MergeIndividualResponse merge(Long individualId, MergeIndividualRequest request, Long userId) {
        Long targetId = request.targetIndividualId();

        // 자기 자신에 합치면 감지를 전부 옮긴 뒤 그 개체를 MERGED 로 만들어 버린다.
        // 결과적으로 감지가 통째로 목록에서 사라지는데 에러는 안 난다.
        if (individualId.equals(targetId)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "자기 자신과는 병합할 수 없습니다.");
        }

        AnimalIndividual source = requireAccessible(individualId, userId);
        requireNotMerged(source);

        AnimalIndividual target = requireAccessible(targetId, userId);
        // 이미 병합된 개체를 대상으로 삼으면 A→B→C 사슬이 생겨, 감지를 따라가려면
        // merged_into_id 를 몇 번 타야 하는지 알 수 없게 된다.
        requireNotMerged(target);
        requireSameTeam(target, source.getTeamId());

        int moved = detectionMapper.moveIndividual(individualId, targetId);
        individualMapper.markMerged(individualId, targetId);
        refreshBoth(individualId, targetId);

        log.info("개체 병합: from={} into={} movedDetections={}", individualId, targetId, moved);
        return new MergeIndividualResponse(individualId, targetId, moved);
    }

    /**
     * Core AI 의 {@code animalId} 를 개체로 해석한다 (감지 수신 경로). 없으면 만든다.
     *
     * <p><b>권한 검증이 없다.</b> 호출자가 사람이 아니라 Core AI 라 {@code userId} 가 없고,
     * {@code teamId} 는 {@code deviceId → robots.device_id} 매핑에서 이미 확정된 값이다.
     * 그래서 <b>이 메서드를 컨트롤러에서 부르면 안 된다</b> — 팀 검증을 건너뛰는 통로가 된다.
     *
     * <p><b>병합 사슬을 따라간다.</b> 사람이 A 를 B 로 합쳤는데 Core AI 가 아직 그걸 모르고
     * A 의 {@code animalId} 로 계속 보내는 상황이 정상이다(저쪽 merge map 반영에 지연이 있다).
     * 사슬을 안 따라가면 새 감지가 <b>목록에서 사라진 MERGED 개체에 쌓인다</b> — 화면에는
     * 아무것도 안 나오고 에러도 없다.
     *
     * <p><b>실패해도 예외를 던지지 않는다.</b> 개체 연결은 부가 정보고 관측 자체가 아니다.
     * 여기서 터지면 멀쩡한 감지가 통째로 거부돼 SQS 로 되돌아간다 — 개체 하나 때문에
     * 관측을 잃는 건 교환비가 맞지 않는다. null 을 주면 감지는 개체 미지정으로 저장된다.
     *
     * @return 연결할 개체 id. {@code animalId} 가 없거나 해석에 실패하면 null
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long resolveFromCoreAi(Long teamId, String species, String animalId) {
        if (animalId == null || animalId.isBlank()) {
            return null;
        }
        String sourceAnimalId = animalId.trim();
        try {
            return individualMapper.findBySourceAnimalId(teamId, sourceAnimalId)
                    .map(this::followMergeChain)
                    .orElseGet(() -> createFromCoreAi(teamId, species, sourceAnimalId));
        } catch (RuntimeException e) {
            log.error("Core AI 개체 해석 실패. 감지는 개체 미지정으로 저장한다. teamId={} animalId={}",
                    teamId, sourceAnimalId, e);
            return null;
        }
    }

    /**
     * 병합된 개체면 합쳐진 대상까지 따라간다. 아니면 그대로 돌려준다.
     *
     * <p>대상이 소프트 삭제됐거나({@code findById} 가 비어 있음) 상한에 걸리면 <b>마지막으로
     * 확인된 개체</b>를 쓴다. 감지를 아예 못 붙이는 것보다 한 칸 못 간 개체에라도 붙는 편이 낫다.
     */
    private Long followMergeChain(AnimalIndividual found) {
        AnimalIndividual current = found;
        for (int hop = 0; hop < MERGE_CHAIN_LIMIT; hop++) {
            if (current.getStatus() != IndividualStatus.MERGED || current.getMergedIntoId() == null) {
                return current.getId();
            }
            AnimalIndividual next = individualMapper.findById(current.getMergedIntoId()).orElse(null);
            if (next == null) {
                log.warn("병합 대상 개체를 찾지 못했다. individualId={} mergedIntoId={}",
                        current.getId(), current.getMergedIntoId());
                return current.getId();
            }
            current = next;
        }
        log.warn("병합 사슬이 {}단을 넘었다. 데이터가 순환일 수 있다. individualId={}",
                MERGE_CHAIN_LIMIT, current.getId());
        return current.getId();
    }

    /**
     * Core AI 가 처음 보낸 개체를 만든다.
     *
     * <p><b>{@code UNCONFIRMED} 로 만든다.</b> AI 가 붙였다는 것과 사람이 확인했다는 것은
     * 다르다 — re-ID 는 반드시 틀리고, 연구자가 카드에서 "미확인" 배지를 보고 판단해야 한다.
     *
     * <p>경합으로 {@code uk_indiv_source} 가 걸리면 <b>먼저 만든 쪽을 다시 찾아 쓴다.</b>
     * 같은 배치 안에 같은 개체의 트랙이 여럿 있는 게 정상이라 실제로 부딪힌다.
     */
    private Long createFromCoreAi(Long teamId, String species, String sourceAnimalId) {
        speciesService.registerIfAbsent(species);
        try {
            AnimalIndividual created = insertWithLabel(teamId, species, null, sourceAnimalId);
            log.info("Core AI 개체 신규 등록. teamId={} label={} animalId={}",
                    teamId, created.getLabel(), sourceAnimalId);
            return created.getId();
        } catch (DuplicateKeyException e) {
            return individualMapper.findBySourceAnimalId(teamId, sourceAnimalId)
                    .map(this::followMergeChain)
                    .orElse(null);
        }
    }

    /**
     * 라벨을 채번해 저장한다. 형식은 {@code {species}_{n}} — 예 {@code water_deer_3}.
     *
     * <p><b>명세 6.2 의 예시({@code deer_3})를 따르지 않았다.</b> {@code water_deer} 에서
     * {@code deer} 를 뽑는 규칙이 정의된 적 없고, 뽑더라도 {@code roe_deer} 와 충돌한다.
     * 종 코드를 그대로 쓰면 규칙이 하나뿐이라 어긋날 여지가 없다.
     *
     * <p>번호는 <b>삭제·병합된 개체까지 세서</b> 재사용하지 않는다. 동시 생성으로 충돌하면
     * 다시 센다 — {@code uk_indiv_label} 이 최종 방어선이라 경합해도 중복이 새지 않는다.
     */
    private AnimalIndividual insertWithLabel(Long teamId, String species,
                                             String nickname, String sourceAnimalId) {
        for (int attempt = 1; attempt <= LABEL_RETRY; attempt++) {
            int next = individualMapper.countByTeamAndSpecies(teamId, species) + 1;
            AnimalIndividual individual = AnimalIndividual.builder()
                    .teamId(teamId)
                    .species(species)
                    .label(species + "_" + next)
                    .sourceAnimalId(sourceAnimalId)
                    .nickname(nickname)
                    .status(IndividualStatus.UNCONFIRMED)
                    .build();
            try {
                individualMapper.insert(individual);
                return individual;
            } catch (DuplicateKeyException e) {
                // ★ 두 유니크 제약이 같은 예외로 온다 (uk_indiv_label / uk_indiv_source).
                //    구분하지 않으면 animalId 중복이 라벨 재시도 루프에 삼켜져 3번 헛돌고
                //    "라벨 생성 실패"(500)로 나간다. 실제로는 이미 있는 개체를 다시 쓰면 되는 상황이라
                //    호출자(createFromCoreAi)가 잡아 재조회할 수 있게 그대로 올려보낸다.
                requireLabelConflict(e);
                log.warn("개체 라벨 충돌, 재시도 {}/{}: {}", attempt, LABEL_RETRY, individual.getLabel());
            }
        }
        throw new BusinessException(ErrorCode.INTERNAL_ERROR, "개체 라벨 생성에 실패했습니다. 다시 시도해 주세요.");
    }

    /**
     * 라벨 충돌이 아니면 그대로 다시 던진다.
     *
     * <p>제약 이름으로 판단한다 — 로봇의 {@code uk_robots_device} 와 같은 방식이다.
     * <b>{@code schema.sql} 에서 {@code uk_indiv_label} 이름을 바꾸면 여기도 고쳐야 한다.</b>
     * 안 고치면 모든 중복이 재시도 루프로 들어가 500 으로 새어 나간다.
     */
    private void requireLabelConflict(DuplicateKeyException e) {
        String message = e.getMostSpecificCause().getMessage();
        if (message == null || !message.contains("uk_indiv_label")) {
            throw e;
        }
    }

    /** 연결할 감지를 검증한다. {@code detectionId} 가 없으면 null 을 준다(연결 안 함). */
    private DetectionMapper.IndividualRef findDetectionForLink(Long detectionId, Long teamId) {
        if (detectionId == null) {
            return null;
        }
        DetectionMapper.IndividualRef detection = detectionMapper.findIndividualRefById(detectionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.DETECTION_NOT_FOUND));
        if (!detection.teamId().equals(teamId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN_TEAM);
        }
        return detection;
    }

    /**
     * 개체를 찾고 팀 소속을 확인한다.
     *
     * <p>없으면 404, 있는데 남의 팀이면 403 이다 — 로봇과 같은 규칙이다. 개체 id 는
     * 팀 안에서만 의미가 있고 개인정보가 걸려 있지 않아 존재를 숨겨서 얻는 게 없다.
     */
    private AnimalIndividual requireAccessible(Long individualId, Long userId) {
        AnimalIndividual individual = individualMapper.findById(individualId)
                .orElseThrow(() -> new BusinessException(ErrorCode.INDIVIDUAL_NOT_FOUND));
        teamService.requireMember(individual.getTeamId(), userId);
        return individual;
    }

    private void requireNotMerged(AnimalIndividual individual) {
        if (individual.getStatus() == IndividualStatus.MERGED) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "이미 병합된 개체입니다. individualId=" + individual.getId());
        }
    }

    private void requireSameTeam(AnimalIndividual individual, Long teamId) {
        if (!individual.getTeamId().equals(teamId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN_TEAM);
        }
    }

    /** 연결이 바뀐 양쪽 개체의 파생값을 다시 계산한다. 같은 개체면 한 번만 돈다. */
    private void refreshBoth(Long before, Long after) {
        if (before != null) {
            individualMapper.refreshStats(before);
        }
        if (after != null && !after.equals(before)) {
            individualMapper.refreshStats(after);
        }
    }
}
