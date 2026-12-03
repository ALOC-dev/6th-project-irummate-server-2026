package com.irummate.domain.chat.service;

import com.irummate.domain.chat.repository.ChatRoomRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class RecruitmentChatRoomExpiryService {

    private static final int BATCH_SIZE = 50;

    private final ChatRoomRepository rooms;
    private final EntityManager entityManager;
    private final Clock clock;

    @Transactional
    public int closeExpiredRooms() {
        // SKIP LOCKED skips row locks. Limit waits for other locks, such as table locks.
        entityManager.createNativeQuery("SET LOCAL lock_timeout = '1s'").executeUpdate();
        return rooms.closeExpiredRecruitmentRoomsInBatch(LocalDateTime.now(clock), BATCH_SIZE);
    }
}
