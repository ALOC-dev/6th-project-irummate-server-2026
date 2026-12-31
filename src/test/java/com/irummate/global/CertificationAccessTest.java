package com.irummate.global;

import com.irummate.domain.certification.entity.Certification;
import com.irummate.domain.certification.entity.CertificationStatus;
import com.irummate.domain.certification.repository.CertificationRepository;
import com.irummate.domain.certification.service.CertificationService;
import com.irummate.domain.matching.controller.MatchingController;
import com.irummate.domain.matching.dto.MatchConfirmRequestDto;
import com.irummate.domain.matching.dto.MatchingPeriod;
import com.irummate.domain.matching.service.MatchingPeriodProvider;
import com.irummate.domain.matching.service.MatchingService;
import com.irummate.domain.user.controller.UserDetailsController;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UserDetailsRepository;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.domain.user.service.UserDetailsService;
import com.irummate.global.aop.CertificationAspect;
import com.irummate.global.aop.ValidationAspect;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.util.HashIdsUtils;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.*;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CertificationAccessTest {
    @EnableAspectJAutoProxy
    static class Proxies {}

    private final Clock clock = Clock.fixed(Instant.parse("2030-06-30T15:00:00Z"), ZoneId.of("Asia/Seoul"));
    private final LocalDateTime now = LocalDateTime.now(clock);
    private final CertificationRepository records = mock(CertificationRepository.class);
    private final MatchingPeriodProvider periods = mock(MatchingPeriodProvider.class);
    private final MatchingService matching = mock(MatchingService.class);
    private final UsersRepository users = mock(UsersRepository.class);
    private final HashIdsUtils ids = mock(HashIdsUtils.class);
    private final CertificationService status = new CertificationService(records, users, null, ids, null, clock);
    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();

    @BeforeEach
    void setUp() {
        context.register(Proxies.class);
        context.registerBean(ValidationAspect.class, () -> new ValidationAspect(mock(UserDetailsRepository.class), periods, clock));
        context.getBeanFactory().registerSingleton("consentService", mock(com.irummate.domain.privacy.service.PrivacyConsentService.class));
        context.registerBean(CertificationAspect.class, () -> new CertificationAspect(records, clock));
        context.registerBean(MatchingController.class, () -> new MatchingController(matching, ids));
        context.registerBean(UserDetailsController.class, () -> new UserDetailsController(mock(UserDetailsService.class)));
        context.refresh();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(1L, null));
        when(users.findById(1L)).thenReturn(Optional.of(Users.builder().build()));
    }

    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    @Test
    void profileIsAccessibleWithoutCertification() {
        assertThat(context.getBean(UserDetailsController.class).getProfile(1L).getStatusCode().value()).isEqualTo(200);
        verifyNoInteractions(records);
    }

    @Test
    void previousSemesterOnlyIsNoneAndFailsBeforePeriodCheck() {
        when(records.existsApprovedCertification(1L, "2030-1", now)).thenReturn(true);
        assertThat(status.getLatestCertificationStatus(1L).getStatus()).isEqualTo("NONE");
        MatchingController api = context.getBean(MatchingController.class);
        for (Runnable call : new Runnable[]{() -> api.match(1L),
                () -> api.replenish(1L), () -> api.sendHeartOrRejectToReceiver(1L, null),
                () -> api.sendConfirm(1L, null), () -> api.getConfirmedContact(1L, "receiver")}) {
            assertThatThrownBy(call::run).isInstanceOfSatisfying(BusinessException.class,
                    e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.CERTIFICATION_REQUIRED));
        }
        verify(records, times(5)).existsApprovedCertification(1L, "2030-2", now);
        verifyNoInteractions(periods, matching);
    }

    @Test
    void statusDelegatesCertificationAndConfirmedPairChecksToService() {
        when(periods.getRequired()).thenReturn(new MatchingPeriod(now.minusHours(1), now, now.plusHours(1)));
        context.getBean(MatchingController.class).getMatchingStatus(1L);
        verify(matching).getMatchingStatus(1L);
        verifyNoInteractions(records);
    }

    @Test
    void validApprovalStillRequiresOpenPeriod() {
        when(records.existsApprovedCertification(1L, "2030-2", now)).thenReturn(true);
        when(periods.getRequired()).thenReturn(new MatchingPeriod(now.minusHours(1), now.plusMinutes(1), now.plusHours(2)),
                new MatchingPeriod(now.minusHours(1), now, now.plusMinutes(1)));
        MatchingController api = context.getBean(MatchingController.class);
        assertThatThrownBy(() -> api.match(1L)).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.MATCH_NOT_OPEN));
        api.match(1L);
        verify(matching).match(1L);
    }

    @Test
    void confirmAndContactRequireOpenPeriod() {
        when(records.existsApprovedCertification(1L, "2030-2", now)).thenReturn(true);
        MatchingPeriod closedPeriod = new MatchingPeriod(now.minusDays(1), now.minusHours(1), now);
        MatchingPeriod openPeriod = new MatchingPeriod(now.minusDays(1), now, now.plusMinutes(1));
        when(periods.getRequired()).thenReturn(closedPeriod, closedPeriod, openPeriod, openPeriod);
        when(ids.decode("receiver")).thenReturn(2L);
        MatchingController api = context.getBean(MatchingController.class);
        MatchConfirmRequestDto request = new MatchConfirmRequestDto("receiver");

        assertThatThrownBy(() -> api.sendConfirm(1L, request))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.MATCH_NOT_OPEN));
        assertThatThrownBy(() -> api.getConfirmedContact(1L, "receiver"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.MATCH_NOT_OPEN));
        verifyNoInteractions(matching);

        assertThat(api.getConfirmedContact(1L, "receiver").getStatusCode().value()).isEqualTo(200);
        verify(matching).getConfirmedContact(1L, 2L);

        assertThat(api.sendConfirm(1L, request).getStatusCode().value()).isEqualTo(200);
        verify(matching).confirm(1L, 2L);
        verify(periods, times(4)).getRequired();
    }

    @ParameterizedTest
    @EnumSource(CertificationStatus.class)
    void reportsCurrentSemesterStatus(CertificationStatus state) {
        Certification entry = Certification.builder().semester("2030-2").certificationStatus(state).build();
        when(records.findByUser_IdAndSemester(1L, "2030-2")).thenReturn(Optional.of(entry));
        assertThat(status.getLatestCertificationStatus(1L).getStatus()).isEqualTo(state.name());
    }

    @Test
    void approvalExpiresAtExactDeadline() {
        Certification entry = Certification.builder().semester("2030-2").build();
        entry.approve(null, null, now);
        when(records.findByUser_IdAndSemester(1L, "2030-2")).thenReturn(Optional.of(entry));
        assertThat(status.getLatestCertificationStatus(1L).getStatus()).isEqualTo("EXPIRED");
    }
}
