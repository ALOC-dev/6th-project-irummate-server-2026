package com.irummate.domain.user.scheduler;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.domain.user.service.UserDetailsService;
import java.time.Clock;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import com.irummate.global.logging.Operations;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class IncompleteAccountCleanupScheduler {
    private final UsersRepository usersRepository;
    private final UserDetailsService userDetailsService;
    private final Clock clock;

    @Scheduled(cron = "0 30 4 * * *", zone = "Asia/Seoul")
    public void cleanupIncompleteAccounts() {
        int completed = 0;
        for (Long id : usersRepository.findIncompleteAccountIds(LocalDateTime.now(clock).minusDays(7), PageRequest.of(0, 50))) {
            try {
                userDetailsService.withdraw(id);
                completed++;
            } catch (Exception e) {
                Operations.failure("INCOMPLETE_WITHDRAW", e);
            }
        }
        Operations.batch("INCOMPLETE_WITHDRAW", completed);
    }
}
