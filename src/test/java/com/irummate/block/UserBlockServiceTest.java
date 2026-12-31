package com.irummate.block;

import com.irummate.domain.block.repository.UserBlockRepository;
import com.irummate.domain.block.service.UserBlockService;
import com.irummate.domain.matching.repository.MatchRepository;
import com.irummate.domain.survey.repository.UserPreferencesRepository;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.util.HashIdsUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserBlockServiceTest {
    @Mock UserBlockRepository blocks;
    @Mock UsersRepository users;
    @Mock UserPreferencesRepository preferences;
    @Mock MatchRepository matches;
    @Mock HashIdsUtils hashIds;
    @Mock com.irummate.domain.privacy.service.ConsentEffects effects;
    @InjectMocks UserBlockService service;

    @org.junit.jupiter.api.BeforeEach
    void injectEffects() {
        org.springframework.test.util.ReflectionTestUtils.setField(service, "effects", effects);
    }

    @Test void blocksExistingUser() {
        when(users.existsById(1L)).thenReturn(true);
        when(users.existsById(2L)).thenReturn(true);
        when(blocks.insertIfAbsent(eq(1L), eq(2L), any())).thenReturn(1);
        service.block(1L, 2L);
        verify(blocks).insertIfAbsent(eq(1L), eq(2L), any(LocalDateTime.class));
    }

    @Test void rejectsSelfBlockBeforeWriting() {
        assertCode(ErrorCode.SELF_BLOCK_NOT_ALLOWED, () -> service.block(1L, 1L));
        verifyNoInteractions(users, blocks);
    }

    @Test void rejectsMissingTarget() {
        when(users.existsById(1L)).thenReturn(true);
        assertCode(ErrorCode.USER_NOT_FOUND, () -> service.block(1L, 2L));
        verifyNoInteractions(blocks);
    }

    @Test void duplicateInsertIsSuccessfulNoOp() {
        when(users.existsById(anyLong())).thenReturn(true);
        when(blocks.insertIfAbsent(eq(1L), eq(2L), any())).thenReturn(1, 0);
        assertDoesNotThrow(() -> { service.block(1L, 2L); service.block(1L, 2L); });
        verify(blocks, times(2)).insertIfAbsent(eq(1L), eq(2L), any());
    }

    @Test void unblocksOnlyCallersDirectionAndMissingRelationIsNoOp() {
        service.unblock(1L, 2L);
        verify(blocks).deleteBlock(1L, 2L);
        verify(blocks, never()).deleteBlock(2L, 1L);
    }

    @Test void directionalStatusNeverChecksReverseDirection() {
        when(users.existsById(2L)).thenReturn(true);
        when(blocks.existsByBlocker_IdAndBlocked_Id(1L, 2L)).thenReturn(false);
        assertFalse(service.getMyBlockStatus(1L, 2L));
        verify(blocks, never()).existsBetween(anyLong(), anyLong());
        verify(blocks, never()).existsByBlocker_IdAndBlocked_Id(2L, 1L);
    }

    @Test void commonValidationRejectsEitherDirectionAndAllowsNoBlock() {
        when(blocks.existsBetween(1L, 2L)).thenReturn(true, false);
        assertTrue(service.isBlockedBetween(1L, 2L));
        assertDoesNotThrow(() -> service.validateNotBlocked(1L, 2L));
        when(blocks.existsBetween(2L, 1L)).thenReturn(true);
        assertCode(ErrorCode.USER_BLOCKED, () -> service.validateNotBlocked(2L, 1L));
    }

    @Test void distinguishesWithdrawnAccountsFromUnnamedUsers() {
        var active = mock(UserBlockRepository.BlockedUserView.class);
        var withdrawn = mock(UserBlockRepository.BlockedUserView.class);
        when(active.getUserId()).thenReturn(2L);
        when(withdrawn.getUserId()).thenReturn(3L);
        when(withdrawn.isWithdrawn()).thenReturn(true);
        when(blocks.findBlockedUsers(1L, PageRequest.of(0, 20)))
                .thenReturn(new PageImpl<>(List.of(active, withdrawn)));
        var content = service.findMyBlocks(1L, 0, 20).content();
        assertFalse(content.getFirst().withdrawn());
        assertTrue(content.getLast().withdrawn());
        verifyNoInteractions(users);
    }

    @Test void listUsesProjectionAndEncodedUserId() {
        var row = mock(UserBlockRepository.BlockedUserView.class);
        when(row.getUserId()).thenReturn(2L);
        when(row.getNickname()).thenReturn("상대방");
        when(row.getCreatedAt()).thenReturn(LocalDateTime.of(2026, 11, 7, 12, 0));
        when(hashIds.encode(2L)).thenReturn("encoded-user");
        when(blocks.findBlockedUsers(1L, PageRequest.of(0, 20)))
                .thenReturn(new PageImpl<>(List.of(row), PageRequest.of(0, 20), 1));
        var result = service.findMyBlocks(1L, 0, 20);
        assertEquals("encoded-user", result.content().getFirst().userId());
        assertEquals(1, result.totalElements());
        verifyNoInteractions(users);
    }

    @Test void rejectsInvalidIdsAndPagination() {
        assertCode(ErrorCode.INVALID_INPUT, () -> service.block(null, 2L));
        assertCode(ErrorCode.INVALID_INPUT, () -> service.isBlockedBetween(1L, 0L));
        assertCode(ErrorCode.INVALID_INPUT, () -> service.findMyBlocks(1L, -1, 20));
        assertCode(ErrorCode.INVALID_INPUT, () -> service.findMyBlocks(1L, 0, 101));
        assertCode(ErrorCode.INVALID_INPUT, () -> service.findMyBlocks(1L, Integer.MAX_VALUE, 20));
        verifyNoInteractions(blocks);
    }

    private void assertCode(ErrorCode expected, Runnable action) {
        assertEquals(expected, assertThrows(BusinessException.class, action::run).getErrorCode());
    }
}
