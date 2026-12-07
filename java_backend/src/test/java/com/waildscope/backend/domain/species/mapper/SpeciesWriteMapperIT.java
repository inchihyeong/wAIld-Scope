package com.waildscope.backend.domain.species.mapper;

import com.waildscope.backend.domain.species.dto.SpeciesResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 종 등록·수정 SQL 이 <b>실제 MySQL 에서 도는지</b> 확인한다.
 *
 * <p>매퍼를 목으로 세우는 단위 테스트로는 컬럼 오타도, {@code label_ko} 가 {@code NOT NULL}
 * 인 것도, <b>한글이 utf8mb4 로 왕복하는지</b>도 검증되지 않는다. 마지막 것이 특히 중요하다 —
 * 커넥션 charset 이 어긋나면 예외가 아니라 <b>물음표로 저장</b>되고, 이 기능은 한글을 넣는 게
 * 목적이라 그러면 통째로 무의미해진다.
 *
 * <p><b>쓰기는 전부 롤백된다</b> ({@code @Transactional}). 로컬 마스터를 안 건드린다.
 */
@SpringBootTest
@Transactional
class SpeciesWriteMapperIT {

    /** 마스터에 없는 코드. 롤백되지만 혹시 남아도 실데이터와 안 겹치게 둔다. */
    private static final String CODE = "it_test_species";

    @Autowired SpeciesMapper speciesMapper;

    @Test
    @DisplayName("국명을 받아 등록하고 그대로 다시 읽힌다 — 한글이 깨지지 않는다")
    void insertWithLabelRoundTripsHangul() {
        speciesMapper.insertWithLabel(CODE, "산양", speciesMapper.findMaxDisplayOrder() + 1);

        Optional<SpeciesResponse> found = speciesMapper.findByCode(CODE);

        assertThat(found).isPresent();
        assertThat(found.get().species()).isEqualTo(CODE);
        // ★ charset 이 어긋나면 여기서 "??" 가 나온다. 예외가 아니라 조용히 깨진다.
        assertThat(found.get().nameKo()).isEqualTo("산양");
        assertThat(found.get().displayOrder()).isPositive();
    }

    /**
     * ★ 자동 등록이 만든 "국명 자리에 코드가 든" 행을 고치는 게 이 기능의 실제 목적이다.
     * chicken·kitchen 이 그 상태이고, 어휘가 열려 있는 한 같은 행은 계속 생긴다.
     */
    @Test
    @DisplayName("자동 등록된 행(label_ko=code)의 국명을 고칠 수 있다")
    void updateNameKoFixesAutoRegisteredRow() {
        speciesMapper.insertIfAbsent(CODE, speciesMapper.findMaxDisplayOrder() + 1);
        assertThat(speciesMapper.findByCode(CODE))
                .get().extracting(SpeciesResponse::nameKo).isEqualTo(CODE);

        int updated = speciesMapper.updateNameKo(CODE, "산양");

        assertThat(updated).isEqualTo(1);
        assertThat(speciesMapper.findByCode(CODE))
                .get().extracting(SpeciesResponse::nameKo).isEqualTo("산양");
    }

    /** 서비스가 이 0 으로 404 를 판정한다. 1 이 나오면 없는 종에 성공을 돌려준다. */
    @Test
    @DisplayName("없는 코드를 고치면 0행이다")
    void updateNameKoReturnsZeroForUnknownCode() {
        assertThat(speciesMapper.updateNameKo("no_such_species_it", "없음")).isZero();
    }

    /** display_order 를 건드리면 그 종의 차트 색이 바뀐다. */
    @Test
    @DisplayName("국명 수정이 display_order 를 바꾸지 않는다")
    void updateNameKoKeepsDisplayOrder() {
        speciesMapper.insertWithLabel(CODE, "산양", speciesMapper.findMaxDisplayOrder() + 1);
        Integer before = speciesMapper.findByCode(CODE).orElseThrow().displayOrder();

        speciesMapper.updateNameKo(CODE, "고라니");

        assertThat(speciesMapper.findByCode(CODE).orElseThrow().displayOrder()).isEqualTo(before);
    }

    @Test
    @DisplayName("없는 코드는 빈 결과다")
    void findByCodeMissing() {
        assertThat(speciesMapper.findByCode("no_such_species_it")).isEmpty();
    }
}
