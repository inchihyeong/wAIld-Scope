package com.waildscope.backend.domain.auth.mapper;

import com.waildscope.backend.domain.auth.vo.RefreshToken;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Optional;

@Mapper
public interface RefreshTokenMapper {

    void insert(RefreshToken refreshToken);

    Optional<RefreshToken> findByToken(@Param("token") String token);

    void revokeByToken(@Param("token") String token);

    void revokeAllByUserId(@Param("userId") Long userId);
}
