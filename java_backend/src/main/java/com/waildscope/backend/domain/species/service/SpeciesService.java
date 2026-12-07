package com.waildscope.backend.domain.species.service;

import com.waildscope.backend.domain.species.dto.CreateSpeciesRequest;
import com.waildscope.backend.domain.species.dto.SpeciesResponse;
import com.waildscope.backend.domain.species.dto.UpdateSpeciesRequest;
import com.waildscope.backend.domain.species.mapper.SpeciesMapper;
import com.waildscope.backend.domain.species.vo.SpeciesCode;
import com.waildscope.backend.domain.team.service.TeamService;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class SpeciesService {

    private final SpeciesMapper speciesMapper;
    private final TeamService teamService;

    /**
     * 마스터에 없는 종이면 행을 만든다 (TODO.md A-18).
     *
     * <p><b>Core AI 어휘는 열려 있다.</b> BioCLIP 라벨 집합이 릴리스마다 바뀌고
     * 품질 게이트가 실패하면 {@code unknown_animal} 도 온다 — 새 종은 반드시 들어온다.
     * 등록해 두면 <b>국명을 나중에 채워 넣을 자리</b>와 프론트가 색을 고를 순서가 생긴다.
     *
     * <p>진입 경로가 둘이다: <b>Core AI 수신</b>({@code DetectionIngestService})과
     * <b>사람 검수 정정</b>({@code DetectionVerificationService}). 둘 다 여기를 탄다.
     *
     * @return 이번 호출로 <b>새로 만들었으면</b> {@code true}.
     *         프론트가 캐시한 종 마스터를 다시 받아야 하는지 판단하는 신호다 (FE 지적 11번).
     */
    public boolean registerIfAbsent(String code) {
        if (speciesMapper.existsByCode(code)) {
            return false;
        }

        // 프론트가 이 순서로 팔레트를 인덱싱한다. max+1 이라 한번 정해지면 안 바뀐다 —
        // 순서가 흔들리면 같은 종의 색이 배포마다 달라진다.
        speciesMapper.insertIfAbsent(code, speciesMapper.findMaxDisplayOrder() + 1);

        // 동시에 같은 종을 등록하면 둘 다 true 를 받는다. 프론트가 마스터를 한 번 더
        // 받아올 뿐이라 해가 없어서, 여기에 잠금을 걸지 않는다.
        return true;
    }

    /**
     * 종 마스터 조회.
     *
     * @param observedOnly {@code true} 면 그 팀에서 실제 탐지된 종만 + 건수.
     *                     필터 칩처럼 "있는 것만" 보여줄 때 쓴다.
     *                     {@code false} 면 전체 마스터 — 색상 팔레트가 여기서 나온다.
     */
    public List<SpeciesResponse> getSpecies(Long teamId, boolean observedOnly, Long userId) {
        if (!observedOnly) {
            return speciesMapper.findAll();
        }
        // 팀 범위 집계라 소속 확인이 필요하다. teamId 없이 observedOnly 는 성립하지 않는다.
        if (teamId == null) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "observedOnly=true 이면 teamId 가 필요합니다.");
        }
        teamService.requireMember(teamId, userId);
        return speciesMapper.findObservedByTeamId(teamId);
    }

    /**
     * 종 등록 (POST /species). 국명을 <b>사람이 직접 넣는 유일한 생성 경로</b>다.
     *
     * <p><b>권한은 로그인 유저 전체다.</b> 종 마스터에는 {@code team_id} 가 없어 팀 롤을 걸
     * 대상이 없고(한 유저가 A팀 OWNER·B팀 MEMBER 일 수 있다), 무엇보다 <b>검수 정정으로는
     * 이미 팀원 누구나 종을 만들 수 있다.</b> 만드는 건 열어 두고 이름 붙이는 것만 막으면
     * 앞뒤가 안 맞는다.
     *
     * <p><b>이미 있으면 409 다.</b> 자동 등록({@code registerIfAbsent})이 중복을 조용히
     * 삼키는 것과 반대인데, 이쪽은 사용자가 "새로 만들겠다" 고 명시한 요청이라
     * 삼키면 <b>등록됐다고 보는데 국명은 그대로</b>인 상태로 끝난다.
     * 그 경우 안내할 곳은 수정({@link #updateNameKo})이다.
     */
    @Transactional
    public SpeciesResponse create(CreateSpeciesRequest request, Long userId) {
        String code = SpeciesCode.normalize(request.code());

        // 먼저 확인해 분명한 메시지를 준다. 아래 catch 는 동시 등록 경합용이다 —
        // 선확인만으로는 두 사람이 같은 종을 동시에 누를 때 500 이 나간다.
        if (speciesMapper.existsByCode(code)) {
            throw new BusinessException(ErrorCode.DUPLICATE_SPECIES_CODE,
                    "이미 등록된 종입니다: " + code + " (국명을 고치려면 수정을 쓰세요)");
        }

        try {
            // display_order 규칙은 자동 등록과 같아야 한다. 다르면 어느 경로로 등록됐느냐에
            // 따라 프론트 팔레트 인덱스가 달라져 같은 종의 색이 흔들린다.
            speciesMapper.insertWithLabel(code, request.normalizedNameKo(),
                    speciesMapper.findMaxDisplayOrder() + 1);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ErrorCode.DUPLICATE_SPECIES_CODE,
                    "이미 등록된 종입니다: " + code + " (국명을 고치려면 수정을 쓰세요)");
        }

        log.info("종 등록: code={} nameKo={} userId={}", code, request.normalizedNameKo(), userId);
        return findOrThrow(code);
    }

    /**
     * 종 국명 수정 (PUT /species/{code}).
     *
     * <p>★ <b>등록보다 이쪽이 실제로 더 자주 쓰인다.</b> 새 종은 대부분 사람이 등록하기 전에
     * 이미 자동 등록돼 있다 — Core AI 수신과 검수 정정이 {@code label_ko = code} 인 행을
     * 먼저 만들기 때문이다. {@code chicken}·{@code kitchen} 이 그렇게 생겼고,
     * 어휘가 열려 있는 한 같은 행은 계속 생긴다. 그 행들은 등록으로는 못 고친다(409).
     *
     * <p>코드는 바꿀 수 없다. {@code detections.species} 가 문자열로 이 값을 가리키는데
     * FK 가 없어서, 바꾸면 기존 관측이 조용히 마스터에서 떨어져 나간다.
     */
    @Transactional
    public SpeciesResponse updateNameKo(String rawCode, UpdateSpeciesRequest request, Long userId) {
        // 조회에도 정규화를 태운다. 경로변수로 "Water Deer" 가 와도 저장된 키와 맞춰야 한다.
        String code = SpeciesCode.normalize(rawCode);

        if (speciesMapper.updateNameKo(code, request.normalizedNameKo()) == 0) {
            throw new BusinessException(ErrorCode.SPECIES_NOT_FOUND, "등록되지 않은 종입니다: " + code);
        }

        log.info("종 국명 수정: code={} nameKo={} userId={}", code, request.normalizedNameKo(), userId);
        return findOrThrow(code);
    }

    private SpeciesResponse findOrThrow(String code) {
        return speciesMapper.findByCode(code)
                .orElseThrow(() -> new IllegalStateException("쓰기 직후 종을 찾지 못했다. code=" + code));
    }
}
