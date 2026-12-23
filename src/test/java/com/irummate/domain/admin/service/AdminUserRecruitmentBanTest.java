package com.irummate.domain.admin.service;

import com.irummate.domain.admin.dto.AdminUserBanRequestDto;
import com.irummate.domain.admin.entity.UserBan;
import com.irummate.domain.admin.repository.UserBanRepository;
import com.irummate.domain.auth.repository.LoginSessionRepository;
import com.irummate.domain.certification.repository.CertificationRepository;
import com.irummate.domain.matching.service.MatchingService;
import com.irummate.domain.recruitment.service.RecruitmentAccountCleanupService;
import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.util.HashIdsUtils;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AdminUserRecruitmentBanTest {
    private final UsersRepository users = mock(UsersRepository.class);
    private final HashIdsUtils ids = mock(HashIdsUtils.class);
    private final MatchingService matching = mock(MatchingService.class);
    private final LoginSessionRepository sessions = mock(LoginSessionRepository.class);
    private final UserBanRepository bans = mock(UserBanRepository.class);
    private final RecruitmentAccountCleanupService recruitment = mock(RecruitmentAccountCleanupService.class);
    private final AdminUserService service = new AdminUserService(users, mock(CertificationRepository.class), ids,
            matching, sessions, bans, recruitment);

    @Test
    void banLocksAccountAndCleansRecruitmentsWithoutRepeatingBanRecord() {
        Users target = user(2L);
        Users admin = user(1L);
        when(ids.decode("target")).thenReturn(2L);
        when(users.findByIdForUpdate(2L)).thenReturn(Optional.of(target));
        when(users.findById(1L)).thenReturn(Optional.of(admin));
        AdminUserBanRequestDto request = mock(AdminUserBanRequestDto.class);
        when(request.getReason()).thenReturn("관리자 확인 사유");
        doAnswer(invocation -> {
            assertThat(target.getStatus()).isEqualTo(UserStatus.BANNED);
            return null;
        }).when(recruitment).ban(2L);

        service.banUser(1L, "target", request);
        service.banUser(1L, "target", request);

        verify(users, times(2)).findByIdForUpdate(2L);
        verify(recruitment, times(2)).ban(2L);
        verify(bans).save(any(UserBan.class));
        verify(matching, times(2)).closeAllMatchRequestsByUserId(2L);
    }

    @Test
    void unbanRestoresAccountOnlyWithoutUndoingRecruitmentCleanup() {
        Users target = user(2L);
        target.ban();
        Users admin = user(1L);
        UserBan ban = new UserBan(target, admin, "관리자 확인 사유", null);
        when(ids.decode("target")).thenReturn(2L);
        when(users.findByIdForUpdate(2L)).thenReturn(Optional.of(target));
        when(users.findById(1L)).thenReturn(Optional.of(admin));
        when(bans.findTopByUser_IdAndLiftedAtIsNullOrderByBannedAtDesc(2L)).thenReturn(Optional.of(ban));

        assertThat(service.unbanUser(1L, "target").getStatus()).isEqualTo("ACTIVE");
        assertThat(ban.getLiftedAt()).isNotNull();
        verifyNoInteractions(recruitment, matching, sessions);
    }

    private Users user(long id) {
        Users user = Users.builder().nickname("사용자" + id).build();
        ReflectionTestUtils.setField(user, "id", id);
        return user;
    }
}
