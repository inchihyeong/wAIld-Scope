package com.waildscope.backend.domain.detection.mapper;

import com.waildscope.backend.domain.detection.dto.DetectionDetailResponse;
import com.waildscope.backend.domain.species.mapper.SpeciesMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 상세 조회·검수 반영·종 자동 등록 SQL 이 <b>실제 MySQL 에서 도는지</b> 확인한다.
 * 매퍼를 목으로 세우는 단위 테스트로는 컬럼 오타도 조인 실수도 잡히지 않는다.
 *
 * <p><b>쓰기는 전부 롤백된다</b> ({@code @Transactional}). 로컬 더미 데이터를 건드리지 않는다.
 *
 * <p>DB 가 떠 있어야 한다({@code BackendApplicationTests} 와 같은 조건).
 */
@SpringBootTest
@Transactional
class DetectionVerificationMapperIT {

    @Autowired DetectionMapper detectionMapper;
    @Autowired SpeciesMapper speciesMapper;
    @Autowired JdbcTemplate jdbcTemplate;

    /** 더미 데이터에서 아무 감지나 하나. 없으면 테스트를 건너뛴다. */
    private Long anyDetectionId() {
        return jdbcTemplate.query("SELECT id FROM detections LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null);
    }

    @Test
    @DisplayName("상세 조회가 실행되고 팀·로봇이 함께 나온다")
    void findDetailRuns() {
        Long id = anyDetectionId();
        assumeTrue(id != null, "감지 데이터가 없다 (seed_detections.sql 참고)");

        Optional<DetectionDetailResponse.Row> row = detectionMapper.findDetailById(id);

        assertThat(row).isPresent();
        assertThat(row.get().teamId()).isNotNull();
        assertThat(row.get().robotUid()).isNotBlank();
        assertThat(row.get().verificationStatus()).isNotBlank();
        // species 는 COALESCE(정정, 원본) 이라 원본이 있으면 반드시 채워진다.
        assertThat(row.get().species()).isNotBlank();
    }

    @Test
    @DisplayName("없는 id 는 빈 결과다")
    void findDetailMissing() {
        assertThat(detectionMapper.findDetailById(-1L)).isEmpty();
    }

    /** 여기가 틀리면 사람이 고친 종이 저장되지 않거나 원본이 날아간다. */
    @Test
    @DisplayName("검수 반영 후 정정값이 보이고 원본은 남는다")
    void updateVerificationRuns() {
        Long id = anyDetectionId();
        assumeTrue(id != null, "감지 데이터가 없다 (seed_detections.sql 참고)");

        String original = detectionMapper.findVerificationById(id).orElseThrow().originalSpecies();
        Long verifier = jdbcTemplate.query("SELECT id FROM users LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null);
        assumeTrue(verifier != null, "사용자가 없다");

        LocalDateTime at = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        detectionMapper.updateVerification(id, "CORRECTED", "eurasian_otter", verifier, at);

        DetectionMapper.VerificationRow row = detectionMapper.findVerificationById(id).orElseThrow();
        assertThat(row.verificationStatus()).isEqualTo("CORRECTED");
        assertThat(row.species()).isEqualTo("eurasian_otter");
        assertThat(row.originalSpecies()).isEqualTo(original);
        assertThat(row.verifiedById()).isEqualTo(verifier);
        assertThat(row.verifiedAt()).isEqualTo(at);
    }

    @Test
    @DisplayName("null 을 넣으면 정정·검수자가 지워진다")
    void updateVerificationClearsWithNulls() {
        Long id = anyDetectionId();
        assumeTrue(id != null, "감지 데이터가 없다 (seed_detections.sql 참고)");

        detectionMapper.updateVerification(id, "UNVERIFIED", null, null, null);

        DetectionMapper.VerificationRow row = detectionMapper.findVerificationById(id).orElseThrow();
        assertThat(row.verificationStatus()).isEqualTo("UNVERIFIED");
        assertThat(row.verifiedById()).isNull();
        assertThat(row.verifiedAt()).isNull();
        // species 는 COALESCE 라 정정이 지워지면 원본으로 돌아간다.
        assertThat(row.species()).isEqualTo(row.originalSpecies());
    }

    @Test
    @DisplayName("미지 종 자동 등록이 실행되고 재실행해도 터지지 않는다")
    void insertSpeciesIsIdempotent() {
        String code = "it_test_species";
        assumeTrue(!speciesMapper.existsByCode(code), "테스트 종이 이미 있다");

        int slot = speciesMapper.findMaxDisplayOrder() + 1;
        speciesMapper.insertIfAbsent(code, slot);
        assertThat(speciesMapper.existsByCode(code)).isTrue();

        // INSERT IGNORE 라 같은 코드를 다시 넣어도 예외가 아니다 (동시 정정 대비).
        speciesMapper.insertIfAbsent(code, slot + 1);
        assertThat(speciesMapper.existsByCode(code)).isTrue();
    }
}
