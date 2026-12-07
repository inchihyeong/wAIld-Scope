package com.waildscope.backend.domain.detection.service;

import com.waildscope.backend.domain.detection.dto.CorrectionItem;
import com.waildscope.backend.domain.detection.dto.CorrectionsResponse;
import com.waildscope.backend.domain.detection.mapper.DetectionMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 사람 검수 결과를 Core AI 가 당겨간다. 정본은 docs/other/Java-내부-API-구현-요청-계약.md 2장.
 *
 * <h2>이 API 가 성립하는 이유</h2>
 * 검수가 원본 {@code species} 를 덮어쓰지 않고 {@code species_corrected} 에 따로 쌓이기 때문이다.
 * 한 컬럼에 덮어썼다면 <b>"AI 가 뭐라고 했었는지" 가 사라져</b> 재학습 피드백 자체가 불가능하다.
 * 저장은 이미 돼 있어서 여기서 만드는 건 <b>내보내는 조회 하나뿐</b>이다.
 *
 * <h2>커서 규칙</h2>
 * {@code since} 는 <b>inclusive</b> 다. 경계에 걸친 건이 다음 호출에 다시 나가지만
 * Core AI 가 {@code (eventId, status, verifiedAt)} 로 멱등 처리한다 —
 * <b>중복은 허용하고 유실은 막는</b> 쪽으로 계약이 잡혀 있다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CorrectionQueryService {

    /** 계약 2장 기본값. */
    private static final int DEFAULT_LIMIT = 500;
    /** 계약 2장 상한. 한 번에 더 달라고 해도 여기서 자른다. */
    private static final int MAX_LIMIT = 2000;

    private final DetectionMapper detectionMapper;

    public CorrectionsResponse getCorrections(LocalDateTime since, Integer limit) {
        int safeLimit = clampLimit(limit);

        // limit + 1 을 떠서 넘치면 다음 페이지가 있다고 판정한다. COUNT 를 따로 돌리지 않는다.
        List<CorrectionItem> rows = detectionMapper.findCorrections(since, safeLimit + 1);

        boolean hasMore = rows.size() > safeLimit;
        List<CorrectionItem> items = hasMore ? rows.subList(0, safeLimit) : rows;
        if (hasMore) {
            int beforeCompletion = items.size();
            items = completeLastInstant(items, rows.get(safeLimit));

            // ★ 경계 초를 채웠으면 hasMore 를 다시 판정해야 한다.
            //   limit+1 로 본 "더 있다" 는 그 초 안의 나머지였을 수 있고, 그걸 방금 다 내보냈다.
            //   그대로 true 로 두면 Core AI 가 "아직 남았다" 고 믿고 같은 커서로 다시 호출하는데
            //   결과가 같아서 영원히 반복한다 - 커서만 고치고 이걸 안 고쳐서 실제로 재현됐다.
            if (items.size() != beforeCompletion) {
                hasMore = existsAfter(items.get(items.size() - 1).verifiedAt());
            }
        }

        // ★ 결과가 비면 받은 커서를 그대로 돌려준다. null 을 주면 저쪽 커서가 초기화돼
        //   다음 호출이 처음부터 전부 다시 긁는다 - 조용히 도는데 낭비만 커진다.
        LocalDateTime nextSince = items.isEmpty()
                ? since
                : items.get(items.size() - 1).verifiedAt();

        log.info("정정 피드백 제공: since={} limit={} items={} hasMore={} nextSince={}",
                since, safeLimit, items.size(), hasMore, nextSince);

        return new CorrectionsResponse(items, nextSince, hasMore);
    }

    /**
     * ★ <b>페이지가 한 초를 가르지 않게 만든다.</b>
     *
     * <p>커서가 {@code verifiedAt}(초 단위) 하나뿐이라, 같은 초의 일부만 내보내면
     * {@code nextSince} 가 <b>방금 받은 {@code since} 와 같은 값</b>이 된다.
     * 그러면 Core AI 는 같은 커서로 같은 페이지를 <b>영원히 다시 받는다</b> —
     * 에러도 안 나고 Airflow 태스크만 계속 돈다.
     *
     * <p>가설이 아니라 <b>실측</b>이다: 더미 데이터가 57건을 한 초에 검수해 둬서
     * {@code limit=3} 으로 재현했다. 사람이 클릭하는 검수로는 안 생기지만
     * <b>일괄 검수·데이터 이관은 한 초에 수백 건</b>을 만든다.
     *
     * <p>그 초를 통째로 채워 페이지가 항상 초 경계에서 끝나게 한다. 페이지가 {@code limit} 을
     * 잠깐 넘지만, 계약이 {@code limit} 을 상한이 아니라 <b>페이지 크기 힌트</b>로 쓰고
     * 중복 수신을 허용하므로 이쪽이 안전하다. 커서 형식은 그대로라 <b>계약은 안 바뀐다.</b>
     */
    private List<CorrectionItem> completeLastInstant(List<CorrectionItem> items, CorrectionItem overflow) {
        LocalDateTime boundary = items.get(items.size() - 1).verifiedAt();
        if (!boundary.equals(overflow.verifiedAt())) {
            return items;   // 경계가 이미 초 사이에 떨어져 있다. 손댈 것이 없다.
        }

        // 경계 초에 걸린 건 전부를 다시 읽어 앞부분과 이어 붙인다.
        // 앞부분에서 그 초를 걷어내고 통째로 갈아끼우는 편이 중복을 안 만든다.
        List<CorrectionItem> before = items.stream()
                .filter(item -> item.verifiedAt().isBefore(boundary))
                .toList();

        List<CorrectionItem> completed = new ArrayList<>(before);
        completed.addAll(detectionMapper.findCorrectionsAt(boundary));

        log.info("페이지 경계가 한 초를 가르고 있어 그 초를 마저 채웠다. boundary={} {}건 -> {}건",
                boundary, items.size(), completed.size());
        return completed;
    }

    /**
     * 이 시각 <b>뒤에</b> 남은 정정이 있는가.
     *
     * <p>{@code verified_at} 은 초 정밀도({@code DATETIME}, fsp=0)라 {@code +1초} 가
     * 그 다음으로 가능한 값이다. 1건만 떠 보면 되므로 {@code idx_det_verified_at} 를 타고 즉시 끝난다.
     */
    private boolean existsAfter(LocalDateTime verifiedAt) {
        return !detectionMapper.findCorrections(verifiedAt.plusSeconds(1), 1).isEmpty();
    }

    /**
     * {@code limit} 정규화.
     *
     * <p>상한을 두는 이유는 이 응답이 페이징 없이 한 번에 나가기 때문이다 —
     * 값을 크게 넣으면 그만큼 메모리에 올라간다.
     */
    private static int clampLimit(Integer limit) {
        if (limit == null || limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }
}
