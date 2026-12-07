package com.waildscope.backend.domain.user.mapper;

import com.waildscope.backend.domain.user.vo.AuthProvider;
import com.waildscope.backend.domain.user.vo.User;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Optional;

@Mapper
public interface UserMapper {

    // 소셜 로그인 식별 — 핵심 조회 (provider + provider_id)
    Optional<User> findByProviderAndProviderId(
            @Param("provider") AuthProvider provider,
            @Param("providerId") String providerId);

    Optional<User> findById(@Param("id") Long id);

    /**
     * 비밀번호 로그인용 조회 (데모·시연 계정).
     *
     * <p>★ <b>{@code password_hash IS NOT NULL} 이 조건에 박혀 있다.</b> 구글로 가입한 계정은
     * 그 값이 없으므로 <b>비밀번호를 무엇으로 보내든 이 쿼리에 잡히지 않는다</b> —
     * 소셜 계정이 비밀번호 경로로 뚫릴 여지를 SQL 단에서 없앤다.
     *
     * <p>⚠️ {@code users.email} 은 UNIQUE 가 아니다. 같은 이메일에 해시가 둘 이상 달려 있으면
     * 어느 계정인지 정할 수 없으므로 {@code id} 순으로 하나만 집는다 — 애초에 그런 상태를
     * 만들지 않는 것이 맞다(해시는 시연 계정 하나에만 넣는다).
     */
    Optional<User> findByEmailForPasswordLogin(@Param("email") String email);

    void insert(User user);   // useGeneratedKeys로 id 채움

    void updateLastLoginAt(@Param("id") Long id);
}
