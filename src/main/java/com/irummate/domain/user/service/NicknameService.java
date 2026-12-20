package com.irummate.domain.user.service;

import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class NicknameService {
    private final UsersRepository usersRepository;

    public String validateForUpdate(String nickname, Long userId) {
        String normalized = normalize(nickname);
        if (normalized.isBlank() || normalized.length() > 255) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        if (usersRepository.isNicknameTaken(normalized, userId)) {
            throw new BusinessException(ErrorCode.NICKNAME_ALREADY_EXISTS);
        }
        return normalized;
    }

    public String generateForRegistration(String nickname) {
        String base = nickname == null ? "이룸이" : normalize(nickname);
        if (base.isBlank()) base = "이룸이";
        if (base.length() > 218) base = base.substring(0, 218);
        String candidate = base;
        while (usersRepository.isNicknameTaken(candidate, -1L)) {
            candidate = base + "_" + UUID.randomUUID();
        }
        return candidate;
    }

    private String normalize(String nickname) {
        return nickname.replaceAll("^ +| +$", "");
    }
}
