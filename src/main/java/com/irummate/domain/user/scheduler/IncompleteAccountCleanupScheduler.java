package com.irummate.domain.user.scheduler;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.domain.user.service.UserDetailsService;
import java.time.Clock;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
@Component @RequiredArgsConstructor @Slf4j
public class IncompleteAccountCleanupScheduler {
 private final UsersRepository usersRepository; private final UserDetailsService userDetailsService; private final Clock clock;
 @Scheduled(cron="0 30 4 * * *", zone="Asia/Seoul") public void cleanupIncompleteAccounts() { for (Long id : usersRepository.findIncompleteAccountIds(LocalDateTime.now(clock).minusDays(7), PageRequest.of(0,50))) try { userDetailsService.withdraw(id); } catch(Exception e) { log.warn("Failed to withdraw incomplete account. id={}", id, e); } }
}
