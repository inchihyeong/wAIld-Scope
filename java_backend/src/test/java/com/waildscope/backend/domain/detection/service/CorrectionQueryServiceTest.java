package com.waildscope.backend.domain.detection.service;

import com.waildscope.backend.domain.detection.dto.CorrectionItem;
import com.waildscope.backend.domain.detection.dto.CorrectionsResponse;
import com.waildscope.backend.domain.detection.mapper.DetectionMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

/**
 * 틀리면 사고가 나는 것들만 —
 * 커서가 뒤로 가서 전부 다시 긁는 것, hasMore 오판, limit 상한 무시.
 */
@ExtendWith(MockitoExtension.class)
class CorrectionQueryServiceTest {

    private static final LocalDateTime T1 = LocalDateTime.parse("2026-08-03T02:11:05");
    private static final LocalDateTime T2 = LocalDateTime.parse("2026-08-03T02:11:09");

    @Mock DetectionMapper detectionMapper;
    @InjectMocks CorrectionQueryService service;

    private static CorrectionItem item(String eventId, LocalDateTime verifiedAt) {
        return new CorrectionItem(eventId, "CORRECTED", "water_deer", verifiedAt);
    }

    private static List<CorrectionItem> items(int count) {
        return IntStream.range(0, count)
                .mapToObj(i -> item("evt-" + i, T1.plusSeconds(i)))
                .toList();
    }

    @Test
    @DisplayName("마지막 항목의 verifiedAt 이 nextSince 가 된다")
    void nextSinceIsLastVerifiedAt() {
        given(detectionMapper.findCorrections(any(), eq(501)))
                .willReturn(List.of(item("evt-1", T1), item("evt-2", T2)));

        CorrectionsResponse response = service.getCorrections(null, null);

        assertThat(response.items()).hasSize(2);
        assertThat(response.nextSince()).isEqualTo(T2);
        assertThat(response.hasMore()).isFalse();
    }

    /**
     * ★ 비었다고 null 을 돌려주면 저쪽 커서가 초기화돼 다음 호출이 처음부터 전부 다시 긁는다.
     * 에러가 안 나고 낭비만 커지는 종류라 테스트로 못 박는다.
     */
    @Test
    @DisplayName("결과가 비면 받은 커서를 그대로 돌려준다")
    void echoesCursorWhenEmpty() {
        given(detectionMapper.findCorrections(eq(T1), eq(501))).willReturn(List.of());

        CorrectionsResponse response = service.getCorrections(T1, null);

        assertThat(response.items()).isEmpty();
        assertThat(response.nextSince()).isEqualTo(T1);
        assertThat(response.hasMore()).isFalse();
    }

    @Test
    @DisplayName("최초 호출(since 없음)에 결과가 없으면 nextSince 도 null 이다")
    void nullCursorStaysNull() {
        given(detectionMapper.findCorrections(any(), eq(501))).willReturn(List.of());

        CorrectionsResponse response = service.getCorrections(null, null);

        assertThat(response.nextSince()).isNull();
    }

    /**
     * limit + 1 을 떠서 넘치는 1건으로 hasMore 를 판정하고, 응답에서는 잘라낸다.
     * 안 자르면 요청한 것보다 1건 더 나가고, 그 1건의 verifiedAt 이 nextSince 가 되어
     * 다음 페이지가 한 건씩 밀린다.
     */
    @Test
    @DisplayName("limit 을 넘치면 잘라내고 hasMore 를 켠다")
    void trimsOverflowAndFlagsHasMore() {
        given(detectionMapper.findCorrections(any(), eq(3))).willReturn(items(3));

        CorrectionsResponse response = service.getCorrections(null, 2);

        assertThat(response.items()).hasSize(2);
        assertThat(response.hasMore()).isTrue();
        assertThat(response.nextSince()).isEqualTo(items(3).get(1).verifiedAt());
    }

    @Test
    @DisplayName("정확히 limit 만큼이면 hasMore 는 꺼진다")
    void exactLimitIsNotMore() {
        given(detectionMapper.findCorrections(any(), eq(3))).willReturn(items(2));

        CorrectionsResponse response = service.getCorrections(null, 2);

        assertThat(response.items()).hasSize(2);
        assertThat(response.hasMore()).isFalse();
    }

    @Test
    @DisplayName("limit 이 없거나 0 이하면 기본 500")
    void defaultsLimit() {
        given(detectionMapper.findCorrections(any(), eq(501))).willReturn(List.of());

        service.getCorrections(null, null);
        service.getCorrections(null, 0);
        service.getCorrections(null, -1);

        verify(detectionMapper, org.mockito.Mockito.times(3)).findCorrections(any(), eq(501));
    }

    @Test
    @DisplayName("limit 상한 2000 을 넘겨도 잘린다")
    void clampsLimit() {
        given(detectionMapper.findCorrections(any(), eq(2001))).willReturn(List.of());

        service.getCorrections(null, 999_999);

        verify(detectionMapper).findCorrections(any(), eq(2001));
    }

    /**
     * ★★ 여기가 이 클래스에서 제일 중요한 검증이다.
     *
     * <p>커서가 초 단위라 같은 초의 일부만 내보내면 {@code nextSince} 가 입력 커서와 같아져
     * Core AI 가 <b>같은 페이지를 영원히 다시 받는다.</b> 실측으로 재현한 사고다 —
     * 더미 데이터가 57건을 한 초에 검수해 뒀고 {@code limit=3} 에서 걸렸다.
     */
    @Test
    @DisplayName("★ 페이지 경계가 한 초를 가르면 그 초를 마저 채운다 — 커서가 안 멈춘다")
    void completesSplitInstant() {
        // 3건 모두 같은 초. limit=2 면 경계가 그 초 한가운데 떨어진다.
        List<CorrectionItem> sameInstant = List.of(
                item("evt-1", T1), item("evt-2", T1), item("evt-3", T1));
        given(detectionMapper.findCorrections(eq(T1), eq(3))).willReturn(sameInstant);
        given(detectionMapper.findCorrectionsAt(T1)).willReturn(sameInstant);

        // 그 초 뒤에는 아무것도 없다.
        given(detectionMapper.findCorrections(eq(T1.plusSeconds(1)), eq(1))).willReturn(List.of());

        CorrectionsResponse response = service.getCorrections(T1, 2);

        // limit 을 넘더라도 그 초를 통째로 내보낸다. 안 그러면 다음 호출이 제자리걸음이다.
        assertThat(response.items()).hasSize(3);
        assertThat(response.items()).extracting(CorrectionItem::eventId)
                .containsExactly("evt-1", "evt-2", "evt-3");

        // ★★ 그 초를 다 내보냈으므로 hasMore 는 꺼져야 한다.
        //    켜진 채로 두면 Core AI 가 같은 커서로 영원히 다시 호출한다.
        assertThat(response.hasMore()).isFalse();
        assertThat(response.nextSince()).isEqualTo(T1);
    }

    @Test
    @DisplayName("경계 초를 채운 뒤에도 뒤에 데이터가 있으면 hasMore 는 켜진 채다")
    void keepsHasMoreWhenDataFollows() {
        List<CorrectionItem> sameInstant = List.of(
                item("evt-1", T1), item("evt-2", T1), item("evt-3", T1));
        given(detectionMapper.findCorrections(eq(T1), eq(3))).willReturn(sameInstant);
        given(detectionMapper.findCorrectionsAt(T1)).willReturn(sameInstant);
        given(detectionMapper.findCorrections(eq(T1.plusSeconds(1)), eq(1)))
                .willReturn(List.of(item("evt-9", T2)));

        CorrectionsResponse response = service.getCorrections(T1, 2);

        assertThat(response.items()).hasSize(3);
        assertThat(response.hasMore()).isTrue();
    }

    @Test
    @DisplayName("경계가 이미 초 사이에 떨어지면 추가 조회를 하지 않는다")
    void skipsCompletionWhenBoundaryIsClean() {
        given(detectionMapper.findCorrections(any(), eq(3)))
                .willReturn(List.of(item("evt-1", T1), item("evt-2", T1), item("evt-3", T2)));

        CorrectionsResponse response = service.getCorrections(null, 2);

        assertThat(response.items()).hasSize(2);
        assertThat(response.nextSince()).isEqualTo(T1);
        verify(detectionMapper, org.mockito.Mockito.never()).findCorrectionsAt(any());
    }

    /**
     * 경계 초를 채울 때 앞부분에서 그 초를 걷어내고 통째로 갈아끼운다.
     * 안 그러면 그 초의 앞 몇 건이 응답에 두 번 들어간다.
     */
    @Test
    @DisplayName("경계 초를 채워도 같은 건이 중복되지 않는다")
    void completionDoesNotDuplicate() {
        given(detectionMapper.findCorrections(any(), eq(3)))
                .willReturn(List.of(item("evt-0", T1), item("evt-1", T2), item("evt-2", T2)));
        given(detectionMapper.findCorrectionsAt(T2))
                .willReturn(List.of(item("evt-1", T2), item("evt-2", T2), item("evt-3", T2)));

        CorrectionsResponse response = service.getCorrections(null, 2);

        assertThat(response.items()).extracting(CorrectionItem::eventId)
                .containsExactly("evt-0", "evt-1", "evt-2", "evt-3");
        assertThat(response.nextSince()).isEqualTo(T2);
    }
}
