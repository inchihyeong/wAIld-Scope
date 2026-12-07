package com.waildscope.backend.domain.species.service;

import com.waildscope.backend.domain.species.dto.CreateSpeciesRequest;
import com.waildscope.backend.domain.species.dto.SpeciesResponse;
import com.waildscope.backend.domain.species.dto.UpdateSpeciesRequest;
import com.waildscope.backend.domain.species.mapper.SpeciesMapper;
import com.waildscope.backend.domain.team.service.TeamService;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 종 등록·수정. 틀리면 사고가 나는 것만 검증한다.
 *
 * <p>이 API 가 생긴 이유가 <b>자동 등록이 {@code label_ko} 에 코드를 그대로 복사</b>해서다.
 * 여기서 코드 정규화나 중복 판정이 틀어지면 같은 종이 도넛 차트에서 여러 조각으로 갈라지고,
 * <b>에러가 아니라 숫자와 색이 조용히 어긋난다.</b>
 */
@ExtendWith(MockitoExtension.class)
class SpeciesServiceTest {

    private static final Long USER_ID = 7L;

    @Mock SpeciesMapper speciesMapper;
    @Mock TeamService teamService;
    @InjectMocks SpeciesService service;

    private static SpeciesResponse response(String code, String nameKo) {
        return new SpeciesResponse(code, nameKo, null, null, 12, null);
    }

    @Nested
    @DisplayName("등록")
    class Create {

        /**
         * ★ 코드는 차트 색 인덱스이자 마스터 조인의 키다. "Water Deer" 가 그대로 저장되면
         * water_deer 와 다른 종이 되어 도넛 조각이 둘로 갈라진다.
         */
        @Test
        @DisplayName("코드를 정규화해 저장한다 — 표기가 흔들리면 같은 종이 갈라진다")
        void normalizesCode() {
            given(speciesMapper.existsByCode("water_deer")).willReturn(false);
            given(speciesMapper.findMaxDisplayOrder()).willReturn(11);
            given(speciesMapper.findByCode("water_deer"))
                    .willReturn(Optional.of(response("water_deer", "고라니")));

            SpeciesResponse created =
                    service.create(new CreateSpeciesRequest("  Water Deer ", "고라니"), USER_ID);

            assertThat(created.species()).isEqualTo("water_deer");
            verify(speciesMapper).insertWithLabel("water_deer", "고라니", 12);
        }

        /** 국명 앞뒤 공백을 남기면 "고라니" 와 "고라니 " 가 화면에서 다른 이름으로 보인다. */
        @Test
        @DisplayName("국명의 앞뒤 공백을 떼고 저장한다")
        void trimsNameKo() {
            given(speciesMapper.existsByCode("water_deer")).willReturn(false);
            given(speciesMapper.findMaxDisplayOrder()).willReturn(11);
            given(speciesMapper.findByCode(anyString()))
                    .willReturn(Optional.of(response("water_deer", "고라니")));

            service.create(new CreateSpeciesRequest("water_deer", "  고라니  "), USER_ID);

            verify(speciesMapper).insertWithLabel("water_deer", "고라니", 12);
        }

        /**
         * ★ 자동 등록(insertIfAbsent)은 INSERT IGNORE 로 중복을 삼키지만 이쪽은 아니다.
         * 삼키면 사용자는 "등록됐다" 고 보는데 국명은 그대로라 왜 안 바뀌는지 알 수 없다.
         */
        @Test
        @DisplayName("이미 있는 종이면 409 이고 INSERT 를 시도조차 하지 않는다")
        void rejectsDuplicate() {
            given(speciesMapper.existsByCode("water_deer")).willReturn(true);

            assertThatThrownBy(() ->
                    service.create(new CreateSpeciesRequest("water_deer", "고라니"), USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.DUPLICATE_SPECIES_CODE);

            verify(speciesMapper, never()).insertWithLabel(anyString(), anyString(), anyInt());
        }

        /**
         * 선확인만으로는 두 사람이 같은 종을 동시에 누를 때 사이를 비집고 들어온다.
         * 그때 DuplicateKeyException 이 그대로 새면 500 이 나간다 — 사용자가 고칠 수 있는
         * 상황인데 서버 탓으로 읽힌다.
         */
        @Test
        @DisplayName("동시 등록으로 PK 가 걸려도 500 이 아니라 409 다")
        void mapsRaceToConflict() {
            given(speciesMapper.existsByCode("water_deer")).willReturn(false);
            given(speciesMapper.findMaxDisplayOrder()).willReturn(11);
            willThrow(new DuplicateKeyException("Duplicate entry 'water_deer' for key 'PRIMARY'"))
                    .given(speciesMapper).insertWithLabel(anyString(), anyString(), anyInt());

            assertThatThrownBy(() ->
                    service.create(new CreateSpeciesRequest("water_deer", "고라니"), USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.DUPLICATE_SPECIES_CODE);
        }

        /**
         * ★ display_order 는 프론트 팔레트 인덱스다. 자동 등록과 규칙이 다르면
         * 어느 경로로 등록됐느냐에 따라 같은 종의 색이 달라진다.
         */
        @Test
        @DisplayName("display_order 는 자동 등록과 같은 max+1 이다")
        void usesSameDisplayOrderRuleAsAutoRegister() {
            given(speciesMapper.existsByCode(anyString())).willReturn(false);
            given(speciesMapper.findMaxDisplayOrder()).willReturn(30);
            given(speciesMapper.findByCode(anyString()))
                    .willReturn(Optional.of(response("badger", "오소리")));

            service.create(new CreateSpeciesRequest("badger", "오소리"), USER_ID);

            verify(speciesMapper).insertWithLabel("badger", "오소리", 31);
        }

        /** 한글 코드는 거부한다. 코드는 표시명이 아니라 조인 키다 — 국명은 nameKo 가 갖는다. */
        @Test
        @DisplayName("코드에 한글을 넣으면 400 이다")
        void rejectsHangulCode() {
            assertThatThrownBy(() ->
                    service.create(new CreateSpeciesRequest("고라니", "고라니"), USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.INVALID_INPUT);

            verify(speciesMapper, never()).insertWithLabel(anyString(), anyString(), anyInt());
        }
    }

    @Nested
    @DisplayName("국명 수정")
    class UpdateNameKo {

        /**
         * ★ 이게 실제로 더 자주 쓰이는 경로다. 새 종은 대부분 사람이 등록하기 전에
         * 수신·검수에서 자동 등록돼 있어(국명 자리에 코드가 들어간 채로) 등록으로는 409 가 난다.
         */
        @Test
        @DisplayName("자동 등록돼 코드가 국명 자리에 들어간 종을 고칠 수 있다")
        void fixesAutoRegisteredSpecies() {
            given(speciesMapper.updateNameKo("chicken", "닭")).willReturn(1);
            given(speciesMapper.findByCode("chicken"))
                    .willReturn(Optional.of(response("chicken", "닭")));

            SpeciesResponse updated =
                    service.updateNameKo("chicken", new UpdateSpeciesRequest("닭"), USER_ID);

            assertThat(updated.nameKo()).isEqualTo("닭");
        }

        /** 경로변수도 정규화한다. 저장된 키가 스네이크라 그대로 조회하면 못 찾는다. */
        @Test
        @DisplayName("경로변수의 코드도 정규화해 찾는다")
        void normalizesPathCode() {
            given(speciesMapper.updateNameKo("water_deer", "고라니")).willReturn(1);
            given(speciesMapper.findByCode("water_deer"))
                    .willReturn(Optional.of(response("water_deer", "고라니")));

            service.updateNameKo("Water Deer", new UpdateSpeciesRequest("고라니"), USER_ID);

            verify(speciesMapper).updateNameKo("water_deer", "고라니");
        }

        @Test
        @DisplayName("국명의 앞뒤 공백을 떼고 저장한다")
        void trimsNameKo() {
            given(speciesMapper.updateNameKo("chicken", "닭")).willReturn(1);
            given(speciesMapper.findByCode(anyString()))
                    .willReturn(Optional.of(response("chicken", "닭")));

            service.updateNameKo("chicken", new UpdateSpeciesRequest(" 닭 "), USER_ID);

            verify(speciesMapper).updateNameKo("chicken", "닭");
        }

        /**
         * 없는 코드에 조용히 성공을 주면 프론트는 고쳤다고 보는데 아무것도 안 바뀐다.
         * affected rows 0 이 곧 "그 종이 없다" 는 뜻이다.
         */
        @Test
        @DisplayName("없는 종이면 404 다")
        void rejectsUnknownCode() {
            given(speciesMapper.updateNameKo("no_such", "없음")).willReturn(0);

            assertThatThrownBy(() ->
                    service.updateNameKo("no_such", new UpdateSpeciesRequest("없음"), USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.SPECIES_NOT_FOUND);
        }

        /**
         * ★ code 를 바꾸면 detections.species 가 문자열로 가리키던 관측이 통째로
         * 마스터에서 떨어져 나간다 (FK 가 없어 DB 가 안 막아 준다).
         */
        @Test
        @DisplayName("code 와 display_order 는 건드리지 않는다")
        void neverTouchesCodeOrDisplayOrder() {
            given(speciesMapper.updateNameKo(anyString(), anyString())).willReturn(1);
            given(speciesMapper.findByCode(anyString()))
                    .willReturn(Optional.of(response("chicken", "닭")));

            service.updateNameKo("chicken", new UpdateSpeciesRequest("닭"), USER_ID);

            verify(speciesMapper, never()).insertWithLabel(anyString(), anyString(), anyInt());
            verify(speciesMapper, never()).findMaxDisplayOrder();
        }
    }

    @Nested
    @DisplayName("권한")
    class Access {

        /**
         * 종 마스터에는 team_id 가 없다. 팀 검증을 걸면 "어느 팀" 인지 정할 수 없고,
         * 검수 정정으로는 이미 팀원 누구나 종을 만들 수 있어 막을 실익도 없다.
         */
        @Test
        @DisplayName("팀 검증을 타지 않는다 — 종 마스터는 팀 리소스가 아니다")
        void doesNotRequireTeamMembership() {
            given(speciesMapper.existsByCode(anyString())).willReturn(false);
            given(speciesMapper.findMaxDisplayOrder()).willReturn(0);
            given(speciesMapper.findByCode(anyString()))
                    .willReturn(Optional.of(response("badger", "오소리")));

            service.create(new CreateSpeciesRequest("badger", "오소리"), USER_ID);

            verify(teamService, never()).requireMember(any(), eq(USER_ID));
        }
    }
}
