package com.irummate.domain.matching.service;

import com.irummate.domain.matching.dto.MatchingPeriod;
import com.irummate.domain.matching.entity.MatchingConfig;
import com.irummate.domain.matching.repository.MatchingConfigRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class MatchingConfigServiceTest {
    private static final LocalDateTime SURVEY = LocalDateTime.of(2027, 2, 1, 9, 30);
    private static final LocalDateTime START = LocalDateTime.of(2027, 2, 1, 14, 15);
    private static final LocalDateTime END = LocalDateTime.of(2027, 2, 1, 18, 45);

    private final MatchingConfigRepository repository = mock(MatchingConfigRepository.class);
    private final MatchingPeriodProvider periods = mock(MatchingPeriodProvider.class);
    private final MatchingConfigService service = new MatchingConfigService(repository, periods);

    @Test
    void supportsStartAndEndOnTheSameDayWithMinutePrecision() {
        when(repository.findById(MatchingConfig.SINGLETON_ID)).thenReturn(Optional.empty());

        service.setMatchDate(SURVEY, START, END);

        var captor = ArgumentCaptor.forClass(MatchingConfig.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().getSurveyStartDate()).isEqualTo(SURVEY);
        assertThat(captor.getValue().getMatchStartDate()).isEqualTo(START);
        assertThat(captor.getValue().getMatchEndDate()).isEqualTo(END);
    }

    @Test
    void supportsSurveyAndMatchingStartingAtTheSameMinute() {
        when(repository.findById(MatchingConfig.SINGLETON_ID)).thenReturn(Optional.empty());
        service.setMatchDate(START, START, END);
        verify(repository).save(any(MatchingConfig.class));
    }

    @Test
    void rejectsZeroOrNegativeMatchingDuration() {
        assertInvalid(SURVEY, START, START);
        assertInvalid(SURVEY, START, START.minusMinutes(1));
    }

    @Test
    void rejectsSurveyStartingAfterMatchingStarts() {
        assertInvalid(START.plusMinutes(1), START, END);
    }

    @Test
    void rejectsSecondsFractionalSecondsAndMissingValues() {
        assertInvalid(SURVEY.plusSeconds(1), START, END);
        assertInvalid(SURVEY, START.plusNanos(1), END);
        assertInvalid(SURVEY, START, END.plusSeconds(1));
        assertInvalid(null, START, END);
    }

    @Test
    void readsTimesFromConfiguredPeriod() {
        when(periods.getRequired()).thenReturn(new MatchingPeriod(SURVEY, START, END));
        var result = service.getMatchDate();
        assertThat(result.getSurveyStartDate()).isEqualTo(SURVEY);
        assertThat(result.getMatchStartDate()).isEqualTo(START);
        assertThat(result.getMatchEndDate()).isEqualTo(END);
    }

    private void assertInvalid(LocalDateTime survey, LocalDateTime start, LocalDateTime end) {
        var exception = assertThrows(BusinessException.class, () -> service.setMatchDate(survey, start, end));
        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
        verifyNoInteractions(repository);
    }
}
