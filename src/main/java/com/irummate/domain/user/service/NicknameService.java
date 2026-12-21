package com.irummate.domain.user.service;

import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class NicknameService {
    private final UsersRepository usersRepository;

    public String validateForUpdate(String nickname, Long userId) {
        String normalized = nickname;
        if (normalized == null || !normalized.matches("[\uAC00-\uD7A3a-zA-Z0-9]{2,10}")) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        if (usersRepository.isNicknameTaken(normalized, userId)) {
            throw new BusinessException(ErrorCode.DUPLICATE_NICKNAME);
        }
        return normalized;
    }

}
