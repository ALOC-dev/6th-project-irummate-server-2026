package com.irummate.domain.matching.service;

import com.irummate.domain.matching.dto.MatchingConfigDto;
import com.irummate.domain.matching.dto.MatchingPeriod;
import com.irummate.domain.matching.entity.MatchingConfig;
import com.irummate.domain.matching.repository.MatchingConfigRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class MatchingConfigService {

    private final MatchingConfigRepository matchingConfigRepository;
    private final MatchingPeriodProvider matchingPeriodProvider;


    @Transactional
    @CacheEvict(cacheNames = MatchingPeriodProvider.CACHE_NAME, key = MatchingPeriodProvider.CACHE_KEY)
    public void setMatchDate(LocalDateTime surveyStartDate,
                             LocalDateTime matchStartDate,
                             LocalDateTime matchEndDate){

        if (surveyStartDate == null || matchStartDate == null || matchEndDate == null) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "설문 시작 시각과 매칭 시작 및 종료 시각은 필수입니다.");
        }

        // 분 단위로만 저장하며 종료 시각부터는 매칭을 허용하지 않는다.
        if (!isMinutePrecision(surveyStartDate) || !isMinutePrecision(matchStartDate) || !isMinutePrecision(matchEndDate)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "설문 및 매칭 일정은 분 단위로 설정해주세요.");
        }
        if (!matchStartDate.isBefore(matchEndDate)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "매칭 종료 시각은 시작 시각보다 늦어야 합니다.");
        }

        if (surveyStartDate.isAfter(matchStartDate)){
            throw new BusinessException(ErrorCode.INVALID_INPUT, "설문 시작 시각은 매칭 시작 시각보다 늦을 수 없습니다.");
        }

        MatchingConfig config = matchingConfigRepository.findById(MatchingConfig.SINGLETON_ID)
                .orElseGet(()->new MatchingConfig(surveyStartDate, matchStartDate, matchEndDate));

        config.updateSurveyStartDate(surveyStartDate);
        config.updateMatchStartDate(matchStartDate);
        config.updateMatchEndDate(matchEndDate);
        matchingConfigRepository.save(config);

    }



    private boolean isMinutePrecision(LocalDateTime dateTime) {
        return dateTime.getSecond() == 0 && dateTime.getNano() == 0;
    }

    public MatchingConfigDto getMatchDate(){
        MatchingPeriod matchingPeriod = matchingPeriodProvider.getRequired();

        MatchingConfigDto matchingConfigDto = new MatchingConfigDto();
        matchingConfigDto.setSurveyStartDate(matchingPeriod.surveyStartDate());
        matchingConfigDto.setMatchStartDate(matchingPeriod.matchStartDate());
        matchingConfigDto.setMatchEndDate(matchingPeriod.matchEndDate());

        return matchingConfigDto;
    }


}


