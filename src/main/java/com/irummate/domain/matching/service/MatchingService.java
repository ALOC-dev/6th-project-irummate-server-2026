package com.irummate.domain.matching.service;

import com.irummate.domain.chat.service.ChatService;
import com.irummate.domain.certification.repository.CertificationRepository;
import com.irummate.domain.matching.dto.ConfirmedContactResponseDto;
import com.irummate.domain.matching.dto.MatchingResponseDto;
import com.irummate.domain.matching.dto.PreferredAnswerDto;
import com.irummate.domain.matching.entity.MatchRequests;
import com.irummate.domain.matching.entity.MatchStatus;
import com.irummate.domain.matching.repository.MatchRepository;
import com.irummate.domain.notification.entity.NotificationCategory;
import com.irummate.domain.notification.service.NotificationEvent;
import com.irummate.domain.notification.service.NotificationService;
import com.irummate.domain.survey.entity.UserPreferences;
import com.irummate.domain.survey.repository.UserPreferencesRepository;
import com.irummate.domain.user.entity.UserDetails;
import com.irummate.domain.user.entity.UserRole;
import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.util.HashIdsUtils;
import com.irummate.global.util.SemesterUtils;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cglib.core.Local;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

import static com.irummate.domain.matching.util.MatchingDtoMapper.toCardStatus;

@Slf4j
@Service
@RequiredArgsConstructor
public class MatchingService {

    private static final int EXISTING_CANDIDATE_LIMIT = 20;

    private final MatchRepository matchRepository;
    private final UserPreferencesRepository userPreferencesRepository;
    private final CertificationRepository certificationRepository;
    private final UsersRepository usersRepository;
    private final ChatService chatService;
    private final NotificationService notificationService;
    private final HashIdsUtils hashIdsUtils;
    private final Clock clock;

    @PersistenceContext
    private EntityManager entityManager;

    // 현재 트랜잭션의 잠금 대기를 1.5초로 제한
    private void applyLockTimeout() {
        entityManager.createNativeQuery("SET LOCAL lock_timeout = '1500ms'")
                .executeUpdate();
    }

    @Transactional
    public void confirm(Long userId, Long receiverId){
        // 트랜잭션 잠금 대기 제한
        applyLockTimeout();

        if (userId.equals(receiverId)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        List<Long> ids = List.of(userId, receiverId)
                .stream()
                .sorted()
                .toList();

        List<UserPreferences> lockedPrefs =
                userPreferencesRepository.findAllByIdsForUpdate(ids);

        // 이미 잠금 조회한 본인 설문으로 완료 여부 확인
        UserPreferences myPreference = lockedPrefs.stream()
                .filter(pref -> userId.equals(pref.getUserId()))
                .findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.SURVEY_REQUIRED));
        validateSurveyCompleted(myPreference);

        if (lockedPrefs.size() != 2) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }

        if (lockedPrefs.stream()
                .anyMatch(pref -> Boolean.TRUE.equals(pref.getIsMatched()))) {
            throw new BusinessException(ErrorCode.ALREADY_CONFIRMED);
        }

        MatchRequests myMatchRequest = matchRepository.findByIds(userId, receiverId)
                .orElseThrow(() -> new BusinessException(ErrorCode.MATCH_REQUEST_NOT_FOUND));

        validateReceiverAvailable(myMatchRequest, receiverId, ErrorCode.NOT_CONFIRMABLE_STATUS);
        validateReceiverCertification(receiverId, ErrorCode.NOT_CONFIRMABLE_STATUS);

        MatchStatus myStatus = myMatchRequest.getStatusOf(userId);
        MatchStatus otherStatus = myMatchRequest.getStatusOf(receiverId);

        if (myStatus == MatchStatus.CLOSED || otherStatus == MatchStatus.CLOSED) {
            throw new BusinessException(ErrorCode.NOT_CONFIRMABLE_STATUS);
        }

        if(
                (myStatus.equals(MatchStatus.HEART) && otherStatus.equals(MatchStatus.HEART))
                || (myStatus.equals(MatchStatus.HEART) && otherStatus.equals(MatchStatus.FINAL_CONFIRMED))
        ){
            myMatchRequest.updateStatusOf(userId, MatchStatus.FINAL_CONFIRMED);
            if(myMatchRequest.isConfirmed()){
                myMatchRequest.getUserHighPreferences().updateIsMatched();
                myMatchRequest.getUserLowPreferences().updateIsMatched();

                // 거절과 동일하게 매칭 관계를 먼저 변경한 뒤 채팅방 종료
                // 두 사용자의 다른 요청을 한 쿼리로 id 순서대로 잠근 뒤 닫음(동시 확정 시 데드락 방지)
                closeOtherMatchRequests(userId, receiverId, myMatchRequest);

                chatService.closeOtherMatchRoomsByUserId(userId, myMatchRequest.getId());
                chatService.closeOtherMatchRoomsByUserId(receiverId, myMatchRequest.getId());

                publishMatchingNotification(myMatchRequest.getId(), "MATCH_CONFIRMED",
                        "룸메이트가 확정됐어요", "서로 확정을 완료했어요. 매칭 화면에서 확인해 보세요.",
                        "MATCHING", null, List.of(receiverId));
            } else {
                publishMatchingNotification(myMatchRequest.getId(), "MATCH_CONFIRM_REQUESTED",
                        "룸메이트 확정 요청이 왔어요", "상대가 룸메이트 확정을 눌렀어요. 매칭 화면에서 확인해 보세요.",
                        "MATCHING", null, List.of(receiverId));
            }

            return;
        }

        throw new BusinessException(ErrorCode.NOT_CONFIRMABLE_STATUS);
    }

    @Transactional(readOnly = true)
    public ConfirmedContactResponseDto getConfirmedContact(Long userId, Long receiverId) {
        if (userId.equals(receiverId)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        MatchRequests matchRequest = matchRepository.findByIdsWithoutLock(userId, receiverId)
                .orElseThrow(() -> new BusinessException(ErrorCode.MATCH_REQUEST_NOT_FOUND));

        if (!matchRequest.isConfirmed()) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "서로 최종 확정된 상대의 연락처만 조회할 수 있습니다.");
        }

        Users partner = matchRequest.getUserLow().getId().equals(userId)
                ? matchRequest.getUserHigh()
                : matchRequest.getUserLow();

        UserDetails partnerDetails = partner.getUserDetails();
        if (partnerDetails == null) {
            throw new BusinessException(ErrorCode.USER_DETAILS_REQUIRED);
        }

        return new ConfirmedContactResponseDto(
                partnerDetails.getRealName(),
                partnerDetails.getPhoneNumber()
        );
    }



    @Transactional
    public void heart(Long userId, Long receiverId){
        applyLockTimeout();

        MatchRequests myMatchRequest = matchRepository.findByIds(userId, receiverId)
                .orElseThrow(() -> new BusinessException(ErrorCode.MATCH_REQUEST_NOT_FOUND));

        validateReceiverAvailable(myMatchRequest, receiverId, ErrorCode.NOT_HEARTABLE_STATUS);
        validateReceiverCertification(receiverId, ErrorCode.NOT_HEARTABLE_STATUS);

        // 나 또는 상대가 이미 다른 사람과 최종 확정됐으면 하트 거부
        // (확정 처리와 추천이 겹쳐 CLOSED되지 않고 남은 매칭 요청 방어)
        if (userPreferencesRepository.existsByUserIdInAndIsMatchedTrue(List.of(userId, receiverId))) {
            throw new BusinessException(ErrorCode.NOT_HEARTABLE_STATUS);
        }

        MatchStatus myStatus = myMatchRequest.getStatusOf(userId);
        MatchStatus otherStatus = myMatchRequest.getStatusOf(receiverId);


        if (myStatus == MatchStatus.CLOSED || otherStatus == MatchStatus.CLOSED) {
            throw new BusinessException(ErrorCode.NOT_HEARTABLE_STATUS);
        }


        if(
                (myStatus.equals(MatchStatus.RECOMMENDED) && otherStatus.equals(MatchStatus.NONE))
                || (myStatus.equals(MatchStatus.RECOMMENDED) && otherStatus.equals(MatchStatus.RECOMMENDED))
                || (myStatus.equals(MatchStatus.RECOMMENDED) && otherStatus.equals(MatchStatus.HEART))
                || (myStatus.equals(MatchStatus.NONE) && otherStatus.equals(MatchStatus.HEART))
        ){
            myMatchRequest.updateStatusOf(userId, MatchStatus.HEART);
            if(myMatchRequest.isHeartMatched()) {
                var chatRoom = chatService.createChatRoomIfNotExists(myMatchRequest.getId());
                publishMatchingNotification(myMatchRequest.getId(), "MATCH_CHAT_OPENED",
                        "매칭 채팅방이 열렸어요", "서로 하트를 보냈어요. 채팅을 시작해 보세요.",
                        "CHAT_ROOM", chatRoom.getId().toString(), List.of(userId, receiverId));
            } else {
                publishMatchingNotification(myMatchRequest.getId(), "MATCH_HEART_RECEIVED",
                        "하트가 도착했어요", "매칭 화면에서 하트를 보낸 상대를 확인해 보세요.",
                        "MATCHING", null, List.of(receiverId));
            }
            return;
        }


        throw new BusinessException(ErrorCode.NOT_HEARTABLE_STATUS);

    }

    // 매칭 상태 변경과 같은 트랜잭션에서 알림함 기록과 푸시 발송 작업을 저장
    // 매칭 요청 ID와 알림 유형으로 같은 알림의 중복 저장을 방지
    private void publishMatchingNotification(Long matchRequestId, String type, String title, String body,
                                             String targetType, String targetId, List<Long> recipientIds) {
        var event = new NotificationEvent(NotificationCategory.MATCHING, type, matchRequestId.toString(),
                title, body, targetType, targetId);
        notificationService.publish(event, recipientIds);
    }



    @Transactional
    public void reject(Long userId, Long receiverId){
        applyLockTimeout();

        MatchRequests targetMatchRequest = matchRepository.findByIds(userId, receiverId)
                .orElseThrow(()->new BusinessException(ErrorCode.MATCH_REQUEST_NOT_FOUND));

        validateReceiverAvailable(targetMatchRequest, receiverId, ErrorCode.NOT_REJECTABLE_STATUS);

        MatchStatus myStatus = targetMatchRequest.getStatusOf(userId);
        MatchStatus otherStatus = targetMatchRequest.getStatusOf(receiverId);


        if (myStatus == MatchStatus.CLOSED || otherStatus == MatchStatus.CLOSED) {
            throw new BusinessException(ErrorCode.NOT_REJECTABLE_STATUS);
        }


        if(otherStatus == MatchStatus.REJECTED){
            throw new BusinessException(ErrorCode.NOT_REJECTABLE_STATUS);
        }

        // 상대가 아직 확정하지 않았다면 내가 보낸 확정 요청도 거절로 종료할 수 있다.
        boolean canRejectAfterRequestingConfirmation = myStatus == MatchStatus.FINAL_CONFIRMED
                && otherStatus == MatchStatus.HEART;

        if(myStatus != MatchStatus.HEART
                && myStatus != MatchStatus.RECOMMENDED
                && !(myStatus == MatchStatus.NONE && otherStatus == MatchStatus.HEART)
                && !canRejectAfterRequestingConfirmation){
            throw new BusinessException(ErrorCode.NOT_REJECTABLE_STATUS);
        }

        targetMatchRequest.updateStatusOf(userId, MatchStatus.REJECTED);
        chatService.closeMatchRoomByMatchRequestId(targetMatchRequest.getId());
    }



    @Transactional(readOnly = true)
    public List<MatchingResponseDto> getMatchingStatus(Long userId){

        // 조회를 위한 날짜 확인
        // 오늘 추천받은 카드들은 상태 관계없이 조회하기 위함(탈퇴/제재 등의 사유로 인한 카드는 예외)
        LocalDate now = LocalDate.now(clock);

        LocalDateTime startOfToday = now.atStartOfDay();
        LocalDateTime startOfTomorrow = now.plusDays(1).atStartOfDay();


        // 전체 리스트 조회
        List<MatchRequests> myMatchRequests = matchRepository.findAllVisibleByUserId(
                userId,
                startOfToday,
                startOfTomorrow
                );


        // 매칭 카드가 없으면 빈 리스트 전달
        if(myMatchRequests.isEmpty()){
            return List.of();
        }

        // 반환 형식 변환 준비
        List<MatchingResponseDto> matchingResponseDtos = new ArrayList<>();

        // 형식 변환
        for(MatchRequests matchRequest : myMatchRequests){

            // high, low로 id가 구분되어 저장된 matchRequest에서
            // 사용자와 상대방 구분
            boolean isLowUser = matchRequest.getUserLow().getId().equals(userId);
            Users me = isLowUser ? matchRequest.getUserLow() : matchRequest.getUserHigh();
            Users other = isLowUser ? matchRequest.getUserHigh() : matchRequest.getUserLow();

            // 사용자와 상대방의 매칭 상태 조회
            MatchStatus myStatus = matchRequest.getStatusOf(userId);
            MatchStatus otherStatus = matchRequest.getStatusOf(other.getId());

            // user가 추천받은 시각 조회
            LocalDateTime recommendedAt = matchRequest.getUserLow().getId().equals(userId)
                    ? matchRequest.getUserLowRecommendedAt()
                    : matchRequest.getUserHighRecommendedAt();

            // dto 형식에 맞게 전환
            MatchingResponseDto matchingResponseDto = MatchingResponseDto.builder()
                    .userId(hashIdsUtils.encode(other.getId()))
                    .name(other.getNickname())
                    .gender(other.getUserDetails().getGender())
                    .age(other.getUserDetails().getAge())
                    .introduce(other.getUserPreferences().getIntroduce())
                    .imageUrl(other.getProfileImageUrl())
                    .department(other.getUserDetails().getDepartment())
                    .matchPercentage(matchRequest.getMatchPercentage())
                    .matchStatus(toCardStatus(myStatus, otherStatus))
                    .smokingStatus(other.getUserPreferences().getSmokingStatus())
                    .preferredAnswers(me.getUserPreferences().getVisibleProfileFields().stream()
                            .distinct()
                            .limit(3)
                            .map(field -> PreferredAnswerDto.builder()
                                    .field(field)
                                    .value(field.getValueFrom(other.getUserPreferences().getAnswers()))
                                    .build())
                            .toList()
                    )
                    .matchDate(recommendedAt)
                    .build();

            matchingResponseDtos.add(matchingResponseDto);
        }

        return matchingResponseDtos;
    }


    @Transactional
    public void match(Long userId){
        applyLockTimeout();

        // 가장 먼저 본인 preferences 잠금
        UserPreferences myPreference;
        // 잠금 실패 시 대기 없이 바로 예외
        // 연속 매칭 시도에 빠르게 대응
        try {
            myPreference =
                    userPreferencesRepository.findByUserIdForUpdate(userId)
                            .orElseThrow(() ->
                                    new BusinessException(ErrorCode.SURVEY_REQUIRED));
        } catch (PessimisticLockingFailureException e) {
            throw new BusinessException(
                    ErrorCode.MATCH_IN_PROGRESS
            );
        }

        // 잠금 조회한 설문으로 완료 여부 확인
        validateSurveyCompleted(myPreference);

        // User 데이터
        Users me = myPreference.getUser();


        // 이미 최종확정을 지은 상태인지 확인
        if(myPreference.getIsMatched()){
            throw new BusinessException(ErrorCode.ALREADY_CONFIRMED);
        }

        // 오늘 이미 매칭을 돌렸는지 확인
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        String semester = SemesterUtils.currentSemester(clock);

        LocalDateTime startOfToday = today.atStartOfDay();
        LocalDateTime startOfTomorrow = today.plusDays(1).atStartOfDay();

        LocalDateTime myRerolledAt = me.getUserPreferences().getRerolledAt();

        boolean isRerolledToday = myRerolledAt != null
                && !myRerolledAt.isBefore(startOfToday)
                && myRerolledAt.isBefore(startOfTomorrow);

        if (isRerolledToday) {
            throw new BusinessException(ErrorCode.MATCH_ALREADY_REROLLED_TODAY);
        }



        // 사용자에게 추천되지 않은 Match 관계 조회
        // 높은 매칭 점수의 사용자가 후보자가 되어있을 가능성이 높으므로
        // 후보자들을 우선적으로 고려
        List<MatchRequests> candidates =
                matchRepository.findAvailableCandidates(
                        userId,
                        semester,
                        now,
                        PageRequest.of(0, EXISTING_CANDIDATE_LIMIT)
                );


        // 만약 후보자가 10명보다 적으면 후보자를 추가(10명 추가)
        // 흡연 조건이 걸린 후보자 탐색
        if(candidates.size() < 10){

            // L2 거리 후보자 탐색을 위한 기본 정보 세팅
            String gender = me.getUserDetails().getGender();
            Integer smokingStatus = myPreference.getSmokingStatus();
            float[] vec = myPreference.getLifestyleVector();
            String vector = Arrays.toString(vec).replace(" ", "");

            // 후보자 탐색
            // L2 점수까지 계산(보정 50 + L2 점수 40)
            List<UserPreferencesRepository.RecommendationCandidate> recommendationCandidates = userPreferencesRepository.findNewRecommendationCandidates(
                userId,
                gender,
                smokingStatus,
                vector,
                semester,
                now,
                10
            );


            // 추가할 MatchRequest
            // 점수까지 계산된 후보자들
            // L2 거리로 가져온 후보자들의 점수에 가중치 부여 후 MatchRequest로 변환하는 createCandidates 함수 호출
            List<MatchRequests> newMatchRequests =
                    createCandidates(me, recommendationCandidates);


            // 후보자가 추가되었으면 저장 및 후보자 재탐색 수행
            if(!newMatchRequests.isEmpty()) {

                // 추가된 후보자들을 한 번의 INSERT로 저장
                // 이미 존재하는 쌍은 ON CONFLICT로 건너뜀
                insertCandidatesIfAbsent(newMatchRequests, now);


                // 후보자들을 다시 정렬해 탐색
                candidates =
                        matchRepository.findAvailableCandidates(
                                userId,
                                semester,
                                now,
                                PageRequest.of(0, EXISTING_CANDIDATE_LIMIT)
                        );
            }

        }

        // 흡연 조건을 걸고 후보자 탐색을 진행했음에도 후보자가 10명이 넘지 않으면
        // 흡연 조건을 완화시키고 후보자 탐색
        if(candidates.size() < 10){
            // L2 거리 후보자 탐색을 위한 기본 정보 세팅
            String gender = me.getUserDetails().getGender();
            float[] vec = myPreference.getLifestyleVector();
            String vector = Arrays.toString(vec).replace(" ", "");

            // 후보자 탐색
            // L2 점수까지 계산(보정 50 + L2 점수 40)
            List<UserPreferencesRepository.RecommendationCandidate> recommendationCandidates = userPreferencesRepository.findNewRecommendationCandidatesIgnoringSmoking(
                    userId,
                    gender,
                    vector,
                    semester,
                    now,
                    10
            );


            // 추가할 MatchRequest
            // 점수까지 계산된 후보자들
            // L2 거리로 가져온 후보자들의 점수에 가중치 부여 후 MatchRequest로 변환하는 createCandidates 함수 호출
            List<MatchRequests> newMatchRequests =
                    createCandidates(me, recommendationCandidates);



            // 후보자가 추가되었으면 저장 및 후보자 재탐색 수행
            if(!newMatchRequests.isEmpty()) {

                // 추가된 후보자들을 한 번의 INSERT로 저장
                // 이미 존재하는 쌍은 ON CONFLICT로 건너뜀
                insertCandidatesIfAbsent(newMatchRequests, now);


                // 후보자들을 다시 정렬해 탐색
                candidates =
                        matchRepository.findAvailableCandidates(
                                userId,
                                semester,
                                now,
                                PageRequest.of(0, EXISTING_CANDIDATE_LIMIT)
                        );
            }

        }

        // 추천해줄 후보자가 1명도 없으면 예외 발생
        // 한명이라도 존재하면 추천
        if(candidates.size() <= 0) {
            throw new BusinessException(ErrorCode.MATCH_CANDIDATE_NOT_FOUND);
        }


        // 후보자들 중 최상위 후보자 3명을 추천
        // 후보자 리스트들 중 다양한 상황(동시 요청, 추천 update 실패 등)을 고려하여
        // 3명을 확보할 때까지 반복(변수 상황으로 인해 최상위 후보자 3명이 아닐 수도 있음)
        int recommendedCount = 0;

        for (MatchRequests candidate : candidates) {
            if (recommendedCount >= 3) {
                break;
            }

            int updatedCount =
                    recommendCandidateIfAvailable(candidate, userId, semester, now);

            // 후보자 업데이트를 실패하면,
            // 추천 후보자 수를 늘리지 않고 continue
            if (updatedCount == 0) {
                // 다른 요청으로 상태가 변경된 후보
                continue;
            }

            recommendedCount++;
        }


        // 추천할 후보가 하나도 없으면 예외 발생
        // 후보자가 있었어도 동시 요청 등의 문제로 인해
        // 후보자 상태를 업데이트 하지 못했을 때 발생
        if (recommendedCount == 0) {
            throw new BusinessException(
                    ErrorCode.MATCH_CANDIDATE_NOT_FOUND
            );
        }


        // 오늘 매칭을 돌렸음을 update
        myPreference.updateIsRerolled(now);

    }

    // 새 후보자 MatchRequest들을 배열로 펼쳐 한 번의 INSERT로 저장하는 함수
    // 후보자마다 INSERT를 따로 보내지 않도록 묶어서 DB 왕복을 1회로 줄임
    private void insertCandidatesIfAbsent(List<MatchRequests> newMatchRequests, LocalDateTime now) {
        int size = newMatchRequests.size();
        Long[] userLowIds = new Long[size];
        Long[] userHighIds = new Long[size];
        Long[] userLowPreferencesIds = new Long[size];
        Long[] userHighPreferencesIds = new Long[size];
        Double[] matchPercentages = new Double[size];

        for (int i = 0; i < size; i++) {
            MatchRequests newMatchRequest = newMatchRequests.get(i);
            userLowIds[i] = newMatchRequest.getUserLow().getId();
            userHighIds[i] = newMatchRequest.getUserHigh().getId();
            userLowPreferencesIds[i] = newMatchRequest.getUserLowPreferences().getUserId();
            userHighPreferencesIds[i] = newMatchRequest.getUserHighPreferences().getUserId();
            matchPercentages[i] = newMatchRequest.getMatchPercentage();
        }

        matchRepository.insertCandidatesIfAbsent(
                userLowIds,
                userHighIds,
                userLowPreferencesIds,
                userHighPreferencesIds,
                matchPercentages,
                now
        );
    }

    // L2로 뽑아온 후보자들을 MatchRequest에 저장시키기 위한 함수
    // 가중치(나 5점, 상대방 5점)를 부여하며 계산하여 None-None 관계로 저장
    private List<MatchRequests> createCandidates(
            Users me,
            List<UserPreferencesRepository.RecommendationCandidate> recommendationCandidates
    ){

        // 먼저 후보자 리스트가 비어있는지 확인
        if(recommendationCandidates.isEmpty()){
            return List.of();
        }


        // 후보자들의 userId를 필터링
        List<Long> candidateUserIds = recommendationCandidates.stream()
                .map(UserPreferencesRepository.RecommendationCandidate :: getUserId)
                .toList();


        // 상대방 Users와 UserPreferences를 모두 fetch
        Map<Long, Users> usersById = usersRepository.findAllByIdsWithPreferences(candidateUserIds)
                .stream()
                .collect(Collectors.toMap(
                        Users::getId,
                        user->user
                ));

        // 반환용 빈 List 생성
        List<MatchRequests> newMatchRequests = new ArrayList<>();

        for(UserPreferencesRepository.RecommendationCandidate recommendationCandidate : recommendationCandidates){

            // 후보자를 한명씩 꺼냄
            Users other = usersById.get(recommendationCandidate.getUserId());

            if(other == null){
                continue;
            }

            // 가중치 부여를 위한 매칭 점수 변수
            Double matchPercentage = recommendationCandidate.getMatchPercentage();


            // 흡연 조건 완화 시
            // 흡연 여부가 일치하지 않는지 확인
            boolean smokingMismatch = !Objects.equals(
                    me.getUserPreferences().getSmokingStatus(),
                    other.getUserPreferences().getSmokingStatus()
            );

            // 흡연 여부가 일치하지 않으면
            // 2점 감점
            if(smokingMismatch){
                 matchPercentage -= 2.0;
            }

            // MatchRequest 저장을 위한 ID 대소 구분
            Users higher = (me.getId() >= other.getId())? me:other;
            Users lower = (me.getId() >= other.getId())? other:me;


            // lower가 중요하게 생각하는 항목 일치 여부 확인
            long lowUserImportantFieldMatchCount = lower.getUserPreferences().getVisibleProfileFields().stream()
                    .distinct()
                    .limit(3)
                    .filter(field -> {
                        Integer lowerValue =
                                field.getValueFrom(lower.getUserPreferences().getAnswers());

                        Integer higherValue =
                                field.getValueFrom(higher.getUserPreferences().getAnswers());

                        return Objects.equals(lowerValue, higherValue);
                    })
                    .count();


            // 항목 일치 개수에 따른 가중치 부여
            switch ((int) lowUserImportantFieldMatchCount){
                case 1: matchPercentage += 1.5; break;
                case 2: matchPercentage += 3.0; break;
                case 3: matchPercentage += 5.0; break;
                default: break;
            }


            // higher가 중요하게 생각하는 항목 일치 여부 확인
            long highUserImportantFieldMatchCount = higher.getUserPreferences().getVisibleProfileFields().stream()
                    .distinct()
                    .limit(3)
                    .filter(field -> {
                        Integer lowerValue =
                                field.getValueFrom(lower.getUserPreferences().getAnswers());

                        Integer higherValue =
                                field.getValueFrom(higher.getUserPreferences().getAnswers());

                        return Objects.equals(lowerValue, higherValue);
                    })
                    .count();

            // 항목 일치 개수에 따른 가중치 부여
            switch ((int) highUserImportantFieldMatchCount){
                case 1: matchPercentage += 1.5; break;
                case 2: matchPercentage += 3.0; break;
                case 3: matchPercentage += 5.0; break;
                default: break;
            }


            newMatchRequests.add(MatchRequests.builder()
                    .userHigh(higher)
                    .userLow(lower)
                    .userHighPreferences(higher.getUserPreferences())
                    .userLowPreferences(lower.getUserPreferences())
                    .matchPercentage(matchPercentage)
                    .userHighStatus(MatchStatus.NONE)
                    .userLowStatus(MatchStatus.NONE)
                    .build()
            );

        }

        return newMatchRequests;
    }


    /**
     * 역할: match request 상대방(receiver)이 여전히 매칭 가능한 유저인지 검증합니다.
     * 상대가 정지/탈퇴 등으로 ACTIVE·USER가 아니면 액션을 막습니다. (상태 변화에 대한 방어)
     */
    private void validateReceiverAvailable(MatchRequests matchRequest, Long receiverId, ErrorCode errorCode) {
        Users receiver = matchRequest.getUserLow().getId().equals(receiverId)
                ? matchRequest.getUserLow()
                : matchRequest.getUserHigh();

        if (receiver.getStatus() != UserStatus.ACTIVE || receiver.getRole() != UserRole.USER) {
            throw new BusinessException(errorCode);
        }
    }

    // 이미 조회한 설문은 추가 쿼리 없이 확인
    private void validateSurveyCompleted(UserPreferences userPreferences) {
        if (!Boolean.TRUE.equals(userPreferences.getIsCompleted())) {
            throw new BusinessException(ErrorCode.SURVEY_REQUIRED);
        }
    }

    // 추천 이후 인증이 만료되었으면 하트·확정 거부
    private void validateReceiverCertification(Long receiverId, ErrorCode errorCode) {
        if (!certificationRepository.existsApprovedCertification(
                receiverId,
                SemesterUtils.currentSemester(clock),
                LocalDateTime.now(clock)
        )) {
            throw new BusinessException(errorCode);
        }
    }


    // 최종 매칭 확정 시 확정된 MatchRequest를 제외한
    // 두 사용자의 다른 MatchRequest 상태를 한 번에 CLOSED 처리
    private void closeOtherMatchRequests(Long userId, Long receiverId, MatchRequests confirmedMatchRequest){
        matchRepository.closeOtherMatchRequestsForUsers(
                userId,
                receiverId,
                confirmedMatchRequest.getId()
        );
    }


    // 추천을 위한 update 쿼리
    // 성공 실패 여부를 반환
    private int recommendCandidateIfAvailable(
            MatchRequests candidate,
            Long userId,
            String semester,
            LocalDateTime recommendedAt
    ) {
        return matchRepository.recommendCandidateIfAvailable(
                candidate.getId(),
                userId,
                semester,
                recommendedAt
        );
    }


    // 정지 등의 사유로 사용자의 진행 중인 MatchRequest를 CLOSED 처리
    // 사용자와 관련된 채팅방도 함께 종료
    // 단, 양쪽 모두 최종 확정된 MatchRequest는 제외
    @Transactional
    public void closeAllMatchRequestsByUserId(Long userId){
        applyLockTimeout();

        // 1. confirm/match()/설문 수정처럼 사용자의 설문 행을 가장 먼저 잠금
        //    → 같은 사용자가 포함된 확정 처리와 순서대로 실행되어 데드락 방지
        //    → NOWAIT이 아닌 대기 버전(lock_timeout까지): 사용자의 match()가 잠깐 잡고 있어도 기다림
        //    → 설문이 없는 사용자는 매칭 요청도 없으므로 잠글 행이 없으면 그대로 진행
        userPreferencesRepository.findByUserIdForUpdateWaiting(userId);

        // 2. 매칭 요청을 먼저 닫음(id 순서로 잠금)
        matchRepository.closeUnconfirmedMatchRequestsForUser(userId);

        // 3. 채팅방은 마지막에 닫음(엔티티 변경 → 커밋 시 UPDATE)
        //    → 확정 처리와 같은 테이블 순서(match_requests → chat_rooms)
        chatService.closeMatchRoomsByUserId(userId);
    }


}
