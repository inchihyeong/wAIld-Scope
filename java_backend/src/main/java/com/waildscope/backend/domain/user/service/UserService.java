package com.waildscope.backend.domain.user.service;

import com.waildscope.backend.domain.user.mapper.UserMapper;
import com.waildscope.backend.domain.user.vo.User;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class UserService {

    private final UserMapper userMapper;

    public User getById(Long id) {
        return userMapper.findById(id)
                .orElseThrow(() -> new BusinessException(
                        ErrorCode.UNAUTHORIZED, "사용자를 찾을 수 없습니다."));
    }
}
