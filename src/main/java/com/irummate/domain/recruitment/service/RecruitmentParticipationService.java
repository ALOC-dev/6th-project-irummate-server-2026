package com.irummate.domain.recruitment.service;

import com.irummate.domain.block.service.UserBlockService;
import com.irummate.domain.chat.service.RecruitmentChatRoomService;
import com.irummate.domain.recruitment.dto.*;
import com.irummate.domain.recruitment.entity.*;
import com.irummate.domain.recruitment.repository.RecruitmentParticipantsRepository;
import com.irummate.domain.recruitment.repository.RecruitmentsRepository;
import com.irummate.domain.recruitment.repository.RecruitmentBookmarksRepository;
import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.moderation.ContentModerationService;
import com.irummate.global.util.HashIdsUtils;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RecruitmentParticipationService {

    private static final int MAX_PAGE_SIZE = 50;

    private final RecruitmentsRepository recruitmentsRepository;
    private final RecruitmentParticipantsRepository recruitmentParticipantsRepository;
    private final UsersRepository usersRepository;
    private final HashIdsUtils hashIdsUtils;
    private final RecruitmentBookmarksRepository recruitmentBookmarksRepository;
    private final Clock clock;
    private final RecruitmentChatRoomService recruitmentChatRooms;
    private final RecruitmentNotificationService recruitmentNotifications;
    private final UserBlockService userBlockService;
    private final ContentModerationService contentModerationService;

    @PersistenceContext
    private EntityManager entityManager;

    // 현재 요청의 트랜잭션에서만 잠금 대기를 1.5초로 제한
    private void applyLockTimeout() {
        entityManager.createNativeQuery("SET LOCAL lock_timeout = '1500ms'")
                .executeUpdate();
    }

    // recruitment에 참여
    @Transactional
    public void joinRecruitment(
            Long userId,
            UUID recruitmentId
    ){
        applyLockTimeout();

        // 탈퇴·제재와 잠금 순서를 맞춰 계정 이용이 종료된 뒤 새 참여가 생기지 않게 한다.
        Users user = usersRepository.findByIdForUpdate(userId)
                .orElseThrow(()->new BusinessException(ErrorCode.USER_NOT_FOUND));
        if (user.getStatus() == UserStatus.WITHDRAWN) {
            throw new BusinessException(ErrorCode.ACCOUNT_WITHDRAWN);
        }
        if (user.getStatus() == UserStatus.BANNED) {
            throw new BusinessException(ErrorCode.ACCOUNT_BANNED);
        }


        // Recruitment 존재 여부를 확인
        Recruitments recruitment = recruitmentsRepository.findByPublicIdForUpdate(recruitmentId)
                .orElseThrow(()->new BusinessException(ErrorCode.RECRUITMENT_NOT_FOUND));

        // 잠금 대기 중 마감될 수 있으므로 잠금 획득 후 현재 시간 확인
        LocalDateTime now = LocalDateTime.now(clock);

        // 숨김 여부를 다른 참여 조건보다 먼저 확인
        if(!recruitment.isVisible() || recruitment.getAuthor().getStatus() == UserStatus.BANNED){
            throw new BusinessException(ErrorCode.RECRUITMENT_NOT_FOUND);
        }


        // recruitment에 참여 가능한지 검증
        // 1. 본인 recruitment에 참여하는 행위 예외 처리
        if(recruitment.getAuthor().getId().equals(userId)){
            throw new BusinessException(ErrorCode.CANNOT_JOIN_OWN_RECRUITMENT);
        }


        // 2. 이전 recruitment 참여 여부를 확인
        boolean participatedBefore = recruitmentParticipantsRepository
                .existsByRecruitment_IdAndUser_Id(recruitment.getId(), userId);

        // 참여한 적이 있으면 예외처리
        // 나갔거나 참여 중이면 재참여/입장 거절
        if(participatedBefore){
            throw new BusinessException(ErrorCode.RECRUITMENT_ALREADY_PARTICIPATED);
        }

        // 3~5. 게시글의 상태 -> 마감 -> 정원 조건을 공통 판정
        // 작성자와 참여 이력 검사가 먼저 실패하도록 기존 예외 우선순위 유지
        ErrorCode joinError = recruitment.findJoinError(now);
        if(joinError != null){
            throw new BusinessException(joinError);
        }


        // 신규 참여는 신청자와 작성자 사이의 양방향 차단만 확인한다.
        // 참여 거절 응답에 차단 사실이나 방향을 노출하지 않는다.
        if (userBlockService.isBlockedBetween(userId, recruitment.getAuthor().getId())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "현재 이 모집에 참여할 수 없어요.");
        }

        // 참여 기록 생성
        RecruitmentParticipants participant = RecruitmentParticipants.joinAsMember(
                recruitment,
                user,
                now
        );


        // recruitment 참여 인원 증가
        // 최대 참여 인원 충족 시 closed
        recruitment.increaseParticipants(now);

        // 참여 기록 저장
        recruitmentParticipantsRepository.save(participant);
        recruitmentChatRooms.join(recruitment.getId(), user, now);
        recruitmentNotifications.participantJoined(recruitment, userId, recruitment.getStatus() == RecruitmentStatus.CLOSED);
    }


    @Transactional
    public RecruitmentLeaveResponseDto leaveRecruitment(
            Long userId,
            UUID recruitmentId
    ){
        applyLockTimeout();

        // recruitment 잠금
        Recruitments recruitment = recruitmentsRepository.findByPublicIdForUpdate(recruitmentId)
                .orElseThrow(()->new BusinessException(ErrorCode.RECRUITMENT_NOT_FOUND));


        // 숨겨진 게시글인지 확인
        if (recruitment.getVisibility() != RecruitmentVisibility.VISIBLE) {
            throw new BusinessException(ErrorCode.RECRUITMENT_NOT_FOUND);
        }

        // 참여 이력 확인
        RecruitmentParticipants participant = recruitmentParticipantsRepository
                .findByRecruitment_IdAndUser_Id(recruitment.getId(), userId)
                .orElseThrow(()-> new BusinessException(ErrorCode.RECRUITMENT_PARTICIPANT_NOT_FOUND));


        // 만약 작성자면 거부
        if(participant.getRole() == RecruitmentParticipantRole.HOST){
            throw new BusinessException(ErrorCode.RECRUITMENT_HOST_CANNOT_LEAVE);
        }

        // 참여 상태 확인
        if(participant.getStatus() != RecruitmentParticipantStatus.JOINED){
            throw new BusinessException(ErrorCode.RECRUITMENT_PARTICIPANT_NOT_ACTIVE);
        }

        // 참여 상태 변경
        LocalDateTime now = LocalDateTime.now(clock);
        if ((recruitment.getStatus() != RecruitmentStatus.OPEN
                && recruitment.getStatus() != RecruitmentStatus.CLOSED)
                || !recruitment.getActivityAt().isAfter(now)) {
            throw new BusinessException(ErrorCode.INVALID_RECRUITMENT_STATUS_TRANSITION);
        }
        participant.leave(now);
        recruitmentChatRooms.leave(recruitment.getId(), userId, now);


        // 게시글 참여자 수 감소
        RecruitmentStatus previousStatus = recruitment.getStatus();
        recruitment.decreaseParticipants(now);
        if (previousStatus == RecruitmentStatus.CLOSED && recruitment.getStatus() == RecruitmentStatus.OPEN) {
            recruitmentNotifications.reopenedAfterLeave(recruitment, userId);
        }


        return RecruitmentLeaveResponseDto.from(participant);

    }


    // 로그인 사용자의 전체 모집글 참여 이력 조회
    @Transactional(readOnly = true)
    public List<RecruitmentResponseDto> getMyParticipation(
            Long userId,
            int page,
            int size
    ) {
        validatePageRequest(page, size);

        var participations = recruitmentParticipantsRepository
                .findAllByUser_IdOrderByJoinedAtDescIdDesc(userId, PageRequest.of(page, size));
        if (participations.isEmpty()) {
            return List.of();
        }

        // 작성자 표시가 바뀔 수 있는 공개 글만 모아 차단 여부를 확인한다.
        List<Long> authorIds = participations.stream()
                .map(RecruitmentParticipants::getRecruitment)
                .filter(Recruitments::isVisible)
                .map(recruitment -> recruitment.getAuthor().getId())
                .filter(authorId -> !authorId.equals(userId))
                .distinct()
                .toList();
        Set<Long> blockedAuthorIds = userBlockService.findBlockedIdsAmong(userId, authorIds);

        // 글마다 조회하지 않고 현재 페이지의 즐겨찾기만 한 번에 조회
        Set<Long> bookmarkedIds = new HashSet<>(
                recruitmentBookmarksRepository.findBookmarkedRecruitmentIds(userId,
                        participations.stream().map(participant -> participant.getRecruitment().getId()).toList()));

        // 목록 전체에 같은 기준 시각으로 참여 가능 여부를 판단
        LocalDateTime now = LocalDateTime.now(clock);

        return participations.stream()
                .map(participant ->{
                    Recruitments recruitment = participant.getRecruitment();

                    Long authorId = recruitment.getAuthor().getId();
                    boolean mine = authorId.equals(userId);
                    RecruitmentParticipationView participating =
                            RecruitmentParticipationView.from(mine, participant.getStatus());

                    boolean hidden = !mine && !recruitment.isVisible();
                    boolean bookmarked = bookmarkedIds.contains(recruitment.getId());

                    // 차단 또는 작성자 탈퇴로 가려진 글은 필요한 참여 이력만 남긴다.
                    if (hidden || blockedAuthorIds.contains(authorId)) {
                        var masked = RecruitmentResponseDto.builder()
                                .recruitmentId(recruitment.getPublicId())
                                .title(hidden ? Recruitments.HIDDEN_TITLE : recruitment.getTitle())
                                .authorNickname(hidden ? null : "차단한 사용자")
                                .visibility(recruitment.getVisibility())
                                .participating(participating)
                                .joinable(false)
                                .bookmarked(bookmarked);
                        if (recruitment.getHiddenReason() == RecruitmentHiddenReason.AUTHOR_WITHDRAWN) {
                            masked.title(recruitment.getTitle())
                                    .authorNickname("탈퇴한 사용자")
                                    .authorWithdrawn(true)
                                    .status(recruitment.getStatus())
                                    .hiddenReason(recruitment.getHiddenReason());
                        } else if (recruitment.getHiddenReason() == RecruitmentHiddenReason.AUTHOR_BANNED) {
                            Users author = recruitment.getAuthor();
                            masked.title(recruitment.getTitle())
                                    .status(recruitment.getStatus())
                                    .hiddenReason(recruitment.getHiddenReason());
                            // 해제 후에는 취소 이력을 복구하지 않고 현재 작성자 표시만 복원한다.
                            if (author.isWithdrawn()) {
                                masked.authorNickname("탈퇴한 사용자").authorWithdrawn(true);
                            } else if (author.getStatus() == UserStatus.BANNED) {
                                masked.authorNickname(RecruitmentResponseDto.BANNED_AUTHOR_NICKNAME);
                            } else {
                                masked.authorNickname(author.getNickname()).authorProfileImageUrl(author.getProfileImageUrl());
                            }
                        } else if (recruitment.getAuthor().getStatus() == UserStatus.BANNED) {
                            masked.authorNickname(RecruitmentResponseDto.BANNED_AUTHOR_NICKNAME);
                        }
                        return masked.build();
                    }

                    return RecruitmentResponseDto.from(
                            recruitment, participating, bookmarked, now,
                            hashIdsUtils.encode(authorId));
                })
                .toList();
    }

    // 잘못된 페이지 값과 과도한 조회 크기는 DB 조회 전에 거부
    private void validatePageRequest(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
    }

    @Transactional
    public RecruitmentParticipantRemoveResponseDto removeParticipant(
            Long userId,
            UUID recruitmentId,
            RecruitmentParticipantRemoveRequestDto request
    ){
        applyLockTimeout();
        
        // 게시글 조회
        Recruitments recruitment = recruitmentsRepository.findByPublicIdForUpdate(recruitmentId)
                .orElseThrow(()->new BusinessException(ErrorCode.RECRUITMENT_NOT_FOUND));

        // 게시글이 숨김 처리되어 있으면 거부
        if(recruitment.getVisibility() == RecruitmentVisibility.HIDDEN){
            throw new BusinessException(ErrorCode.RECRUITMENT_HIDDEN);
        }

        // HOST인지 검증
        if(!recruitment.getAuthor().getId().equals(userId)){
            throw new BusinessException(ErrorCode.NOT_RECRUITMENT_AUTHOR);
        }

        // 권한 확인 후 게시글 상태 검증
        LocalDateTime now = LocalDateTime.now(clock);
        if ((recruitment.getStatus() != RecruitmentStatus.OPEN
                && recruitment.getStatus() != RecruitmentStatus.CLOSED)
                || !recruitment.getActivityAt().isAfter(now)) {
            throw new BusinessException(ErrorCode.INVALID_RECRUITMENT_STATUS_TRANSITION);
        }

        // 공개 ID를 내부 ID로 변환. 형식이 잘못되면 INVALID_INPUT(400)
        Long targetUserId = hashIdsUtils.decode(request.getTargetUserId());

        // 제외할 User의 참여 정보를 검색
        RecruitmentParticipants participant = recruitmentParticipantsRepository
                .findByRecruitment_IdAndUser_Id(recruitment.getId(), targetUserId)
                .orElseThrow(()->new BusinessException(ErrorCode.RECRUITMENT_PARTICIPANT_NOT_FOUND));


        // 제외할 User의 참여 상태를 검증
        if(participant.getStatus() != RecruitmentParticipantStatus.JOINED){
            throw new BusinessException(ErrorCode.RECRUITMENT_PARTICIPANT_NOT_ACTIVE);
        }


        // 사용자 참여 취소
        contentModerationService.validateClean(request.getRemovalReason());
        participant.remove(request.getRemovalReason(), now);
        recruitmentChatRooms.leave(recruitment.getId(), targetUserId, now);


        // 게시글 참여 인원 감소
        recruitment.decreaseParticipants(now);
        recruitmentNotifications.participantRemoved(recruitment, targetUserId);


        return RecruitmentParticipantRemoveResponseDto.from(
                participant,
                hashIdsUtils.encode(targetUserId)
        );
    }

    @Transactional(readOnly = true)
    public RecruitmentParticipantsResponseDto getRecruitmentParticipants(
            Long userId,
            UUID recruitmentId
    ){

        Recruitments recruitment = recruitmentsRepository.findByPublicId(recruitmentId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RECRUITMENT_NOT_FOUND));

        // 상세 조회와 같은 기준으로 내가 차단한 작성자의 참여자 목록도 가린다.
        Long authorId = recruitment.getAuthor().getId();
        boolean mine = authorId.equals(userId);
        if (!mine && (!recruitment.isVisible() || userBlockService.isBlockedBy(userId, authorId))) {
            throw new BusinessException(ErrorCode.RECRUITMENT_NOT_FOUND);
        }

        List<RecruitmentParticipantsResponseDto.Participant> participants = recruitmentParticipantsRepository
                .findParticipantRows(recruitment.getId(), RecruitmentParticipantStatus.JOINED)
                .stream()
                .map(row -> RecruitmentParticipantsResponseDto.Participant.builder()
                        .userId(hashIdsUtils.encode(row.getUserId()))
                        .nickname(row.getNickname())
                        .withdrawn(row.isWithdrawn())
                        .profileImageUrl(row.getProfileImageUrl())
                        .role(row.getRole())
                        .joinedAt(row.getJoinedAt())
                        .me(row.getUserId().equals(userId))
                        .build())
                .toList();

        return RecruitmentParticipantsResponseDto.builder()
                .recruitmentId(recruitment.getPublicId())
                .nowParticipants(recruitment.getNowParticipants())
                .maxParticipants(recruitment.getMaxParticipants())
                .participants(participants)
                .build();


    }

}
