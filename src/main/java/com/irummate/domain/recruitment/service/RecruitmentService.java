package com.irummate.domain.recruitment.service;

import com.irummate.domain.chat.service.RecruitmentChatRoomService;
import com.irummate.domain.recruitment.dto.*;
import com.irummate.domain.recruitment.entity.*;
import com.irummate.domain.recruitment.repository.RecruitmentParticipantsRepository;
import com.irummate.domain.recruitment.repository.RecruitmentsRepository;
import com.irummate.domain.recruitment.repository.RecruitmentBookmarksRepository;
import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.util.HashIdsUtils;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.moderation.ContentModerationService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor(onConstructor_ = @Autowired)
public class RecruitmentService {
    private final ContentModerationService contentModerationService;
    public RecruitmentService(RecruitmentsRepository a, RecruitmentParticipantsRepository b, UsersRepository c, RecruitmentBookmarksRepository d, Clock e, RecruitmentChatRoomService f, RecruitmentNotificationService g, HashIdsUtils h) { this(new ContentModerationService(),a,b,c,d,e,f,g,h); }

    private static final int MAX_PAGE_SIZE = 50;

    private final RecruitmentsRepository recruitmentsRepository;
    private final RecruitmentParticipantsRepository recruitmentParticipantsRepository;
    private final UsersRepository usersRepository;
    private final RecruitmentBookmarksRepository recruitmentBookmarksRepository;
    private final Clock clock;
    private final RecruitmentChatRoomService recruitmentChatRooms;
    private final RecruitmentNotificationService recruitmentNotifications;
    private final HashIdsUtils hashIdsUtils;

    @PersistenceContext
    private EntityManager entityManager;


    // 모든 DB 상태 update 간 적용
    // 현재 요청의 트랜잭션에서만 잠금 대기를 1.5초로 제한
    private void applyLockTimeout() {
        entityManager.createNativeQuery("SET LOCAL lock_timeout = '1500ms'")
                .executeUpdate();
    }


    @Transactional(readOnly = true)
    public RecruitmentDetailResponseDto getRecruitment(Long userId, UUID recruitmentId) {
        // 공개 범위를 적용하고 내 참여 상태, 즐겨찾기, 차단 여부를 한 번에 조회한다.
        var row = recruitmentsRepository.findVisibleDetail(userId, recruitmentId, RecruitmentVisibility.VISIBLE)
                .orElseThrow(() -> new BusinessException(ErrorCode.RECRUITMENT_NOT_FOUND));
        Recruitments recruitment = row.getRecruitment();
        Long authorId = recruitment.getAuthor().getId();

        return RecruitmentDetailResponseDto.from(
                recruitment,
                RecruitmentParticipationView.from(authorId.equals(userId), row.getParticipantStatus()),
                row.getRemovalReason(),
                row.isBookmarked(),
                LocalDateTime.now(clock),
                hashIdsUtils.encode(authorId),
                row.isBlockedByAuthor()
        );
    }


    @Transactional(readOnly = true)
    public RecruitmentListResponseDto getRecruitments(
            Long userId,
            RecruitmentCategory category,
            RecruitmentSort sort,
            LocalDateTime cursorCreatedAt,
            LocalDateTime cursorDeadlineAt,
            UUID cursorId,
            int size
    ){
        validateCursorRequest(sort, cursorCreatedAt, cursorDeadlineAt, cursorId, size);

        // 다음 목록 유무 확인용 1건만 추가 조회. 오프셋은 항상 0으로 유지
        Pageable pageable = PageRequest.of(0, size + 1);

        // 한 요청 안에서는 같은 시각을 기준으로 마감 여부, 24시간 범위, 참여 가능 여부를 판단
        LocalDateTime now = LocalDateTime.now(clock);

        List<RecruitmentsRepository.RecruitmentListRow> rows;
        if (sort == RecruitmentSort.CLOSING_SOON) {
            rows = recruitmentsRepository.findClosingSoonRecruitmentList(
                    userId, category, RecruitmentVisibility.VISIBLE, RecruitmentStatus.OPEN,
                    now, now.plusHours(24), cursorDeadlineAt, cursorId, pageable);
        } else {
            rows = recruitmentsRepository.findRecruitmentList(
                    userId, category, RecruitmentVisibility.VISIBLE, cursorCreatedAt, cursorId, pageable);
        }

        boolean hasNext = rows.size() > size;
        List<RecruitmentsRepository.RecruitmentListRow> selectedRows = hasNext ? rows.subList(0, size) : rows;
        List<RecruitmentResponseDto> items = selectedRows.stream()
                .map(row -> RecruitmentResponseDto.from(
                        row.getRecruitment(),
                        RecruitmentParticipationView.from(
                                userId.equals(row.getAuthorId()),
                                row.getParticipantStatus()
                        ),
                        hashIdsUtils.encode(row.getAuthorId()), row.getAuthorNickname(), row.isAuthorWithdrawn(), row.isAuthorBanned(),
                        row.getAuthorProfileImageUrl(), row.isBookmarked(),
                        now, row.isBlockedByAuthor()
                ))
                .toList();

        // 확인용 추가 행이 아닌, 실제 반환한 마지막 행을 다음 커서로 사용
        RecruitmentCursorDto nextCursor = hasNext
                ? RecruitmentCursorDto.from(selectedRows.getLast().getRecruitment(), sort) : null;

        return RecruitmentListResponseDto.builder()
                .items(items)
                .hasNext(hasNext)
                .nextCursor(nextCursor)
                .build();
    }


    @Transactional
    public RecruitmentCreateResponseDto createRecruitment(
            Long userId,
            RecruitmentCreateRequestDto request){
        validatePostText(request.getCategory(), request.getTitle(), request.getPlace());

        // 탈퇴 또는 제재가 진행되는 동안 새 모집글을 생성할 수 없게 한다.
        Users user = usersRepository.findByIdForUpdate(userId)
                .orElseThrow(()->new BusinessException(ErrorCode.USER_NOT_FOUND));
        if (user.getStatus() == UserStatus.WITHDRAWN) {
            throw new BusinessException(ErrorCode.ACCOUNT_WITHDRAWN);
        }
        if (user.getStatus() == UserStatus.BANNED) {
            throw new BusinessException(ErrorCode.ACCOUNT_BANNED);
        }


        LocalDateTime now = LocalDateTime.now(clock);

        // 게시글 생성
        // 카테고리별 사용 attribute 다르기에 category에 따라 일부 attribute null값 적용
        Recruitments recruitment = createRecruitmentEntity(user, request, now);

        // 게시글 작성자 참여
        RecruitmentParticipants participant = RecruitmentParticipants.createHost(recruitment, user, now);

        // 게시글 DB에 저장
        Recruitments savedRecruitment = recruitmentsRepository.save(recruitment);

        // 작성자 DB에 저장
        recruitmentParticipantsRepository.save(participant);
        recruitmentChatRooms.create(savedRecruitment, user, now);

        return RecruitmentCreateResponseDto.from(savedRecruitment);
    }


    private void validatePostText(RecruitmentCategory category, String title, String place) {
        contentModerationService.validateClean(title);
        contentModerationService.validateClean(place);
        if (category == RecruitmentCategory.GROUP_BUY) {
            contentModerationService.validateTrade(title);
            contentModerationService.validateTrade(place);
        }
    }

    @Transactional
    public boolean hideByAdmin(UUID recruitmentId) {
        applyLockTimeout();
        Recruitments recruitment = recruitmentsRepository.findByPublicIdForUpdate(recruitmentId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RECRUITMENT_NOT_FOUND));
        if (!recruitment.hideByAdmin()) {
            return false;
        }
        recruitmentChatRooms.closeIfPresent(recruitment.getId());
        recruitmentNotifications.redactHiddenPost(recruitment);
        return true;
    }

    // 게시글 생성 용 DtoToEntity 함수
    private Recruitments createRecruitmentEntity(
            Users author,
            RecruitmentCreateRequestDto request,
            LocalDateTime now
    ) {
        Recruitments recruitment = Recruitments.builder()
                .author(author)
                .category(request.getCategory())
                .maxParticipants(includeHostInCapacity(request.getMaxParticipants()))
                .status(RecruitmentStatus.OPEN)
                .visibility(RecruitmentVisibility.VISIBLE)
                .nowParticipants(1)
                .build();
        // 활동까지 최소 1시간 확보. 모집 마감은 활동 30분 전으로 자동 계산
        recruitment.configureSchedule(request.getActivityAt(), now);
        recruitment.configureText(request.getTitle(), request.getPlace());
        recruitment.configurePrice(request.getPriceType(), request.getAmount());
        return recruitment;
    }


    // 정렬별 시각과 ID를 함께 전달. 정렬이 다른 커서를 섞으면 거부
    private void validateCursorRequest(RecruitmentSort sort, LocalDateTime cursorCreatedAt,
                                       LocalDateTime cursorDeadlineAt, UUID cursorId, int size) {
        LocalDateTime cursorTime = sort == RecruitmentSort.CLOSING_SOON ? cursorDeadlineAt : cursorCreatedAt;
        if (sort == null || size < 1 || size > MAX_PAGE_SIZE
                || (sort == RecruitmentSort.LATEST && cursorDeadlineAt != null)
                || (sort == RecruitmentSort.CLOSING_SOON && cursorCreatedAt != null)
                || (cursorTime == null) != (cursorId == null)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
    }

    private int includeHostInCapacity(int requestedParticipants) {
        if (requestedParticipants < 1 || requestedParticipants > Recruitments.MAX_ADDITIONAL_PARTICIPANTS) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        return requestedParticipants + 1;
    }

    // 게시글 수정
    @Transactional
    public RecruitmentDetailResponseDto updateRecruitment(
            Long userId,
            UUID recruitmentId,
            RecruitmentUpdateRequestDto request
    ){
        applyLockTimeout();

        // 게시글 조회
        Recruitments recruitment = recruitmentsRepository.findByPublicIdForUpdate(recruitmentId)
                .orElseThrow(()-> new BusinessException(ErrorCode.RECRUITMENT_NOT_FOUND));


        // 게시글이 숨김 처리되어 있으면 거부
        if(recruitment.getVisibility() == RecruitmentVisibility.HIDDEN){
            throw new BusinessException(ErrorCode.RECRUITMENT_HIDDEN);
        }


        // 요청한 user가 author인지 검증
        if(!recruitment.getAuthor().getId().equals(userId)){
            throw new BusinessException(ErrorCode.NOT_RECRUITMENT_AUTHOR);
        }

        // update request가 제대로 도착했는지
        if (!request.isUpdateRequested()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        // 부분 수정 요청에는 카테고리가 없으므로 잠근 게시글의 실제 유형을 사용한다.
        validatePostText(recruitment.getCategory(), request.getTitle(), request.getPlace());

        // 현재 시간
        LocalDateTime now = LocalDateTime.now(clock);

        // 게시글 update
        LocalDateTime previousActivityAt = recruitment.getActivityAt();
        String previousPlace = recruitment.getPlace();
        RecruitmentPriceType previousPriceType = recruitment.getPriceType();
        Integer previousAmount = recruitment.getAmount();
        recruitment.update(
                request.getTitle(),
                request.getPlace(),
                request.getActivityAt(),
                request.getMaxParticipants() == null
                        ? null : includeHostInCapacity(request.getMaxParticipants()),
                request.getPriceType(),
                request.getAmount(),
                now
        );
        boolean activityAtChanged = !previousActivityAt.equals(recruitment.getActivityAt());
        if (activityAtChanged) {
            recruitmentChatRooms.reschedule(recruitment.getId(), recruitment.getActivityAt());
        }

        recruitmentsRepository.flush();

        // 일정, 장소, 비용 중 실제로 변경된 항목이 있으면 참가자에게 한 번만 전달
        if (activityAtChanged || !Objects.equals(previousPlace, recruitment.getPlace())
                || previousPriceType != recruitment.getPriceType()
                || !Objects.equals(previousAmount, recruitment.getAmount())) {
            recruitmentNotifications.activityDetailsChanged(recruitment);
        }

        return RecruitmentDetailResponseDto.from(
                recruitment,
                RecruitmentParticipationView.MINE,
                null,
                recruitmentBookmarksRepository.existsByUser_IdAndRecruitment_Id(userId, recruitment.getId()),
                now,
                hashIdsUtils.encode(recruitment.getAuthor().getId())
                );
    }


    @Transactional
    public RecruitmentDetailResponseDto closeRecruitment(
            Long userId,
            UUID recruitmentId
    ){
        applyLockTimeout();

        // 게시글 조회
        Recruitments recruitment = recruitmentsRepository.findByPublicIdForUpdate(recruitmentId)
                .orElseThrow(()-> new BusinessException(ErrorCode.RECRUITMENT_NOT_FOUND));


        // 게시글이 숨김 처리되어 있으면 거부
        if(recruitment.getVisibility() == RecruitmentVisibility.HIDDEN){
            throw new BusinessException(ErrorCode.RECRUITMENT_HIDDEN);
        }



        // user가 게시글의 Author인지 확인
        if(!recruitment.getAuthor().getId().equals(userId)){
            throw new BusinessException(ErrorCode.NOT_RECRUITMENT_AUTHOR);
        }


        // 현재 시간
        LocalDateTime now = LocalDateTime.now(clock);

        // 닫을 수 있는 상태인지 검증하고 게시글 close
        recruitment.close(now);


        // 적용
        recruitmentsRepository.flush();


        // 결과 반환
        return RecruitmentDetailResponseDto.from(
                recruitment,
                RecruitmentParticipationView.MINE,
                null,
                recruitmentBookmarksRepository.existsByUser_IdAndRecruitment_Id(userId, recruitment.getId()),
                now,
                hashIdsUtils.encode(recruitment.getAuthor().getId())
        );

    }


    @Transactional
    public RecruitmentDetailResponseDto reopenRecruitment(
            Long userId,
            UUID recruitmentId
    ){
        applyLockTimeout();

        // recruitment 조회
        Recruitments recruitment = recruitmentsRepository.findByPublicIdForUpdate(recruitmentId)
                .orElseThrow(()->new BusinessException(ErrorCode.RECRUITMENT_NOT_FOUND));

        // 게시글이 숨김 처리되어 있으면 거부
        if(recruitment.getVisibility() == RecruitmentVisibility.HIDDEN){
            throw new BusinessException(ErrorCode.RECRUITMENT_HIDDEN);
        }


        // user가 게시글의 author인지 확인
        if(!recruitment.getAuthor().getId().equals(userId)){
            throw new BusinessException(ErrorCode.NOT_RECRUITMENT_AUTHOR);
        }


        // 현재 시간
        LocalDateTime now = LocalDateTime.now(clock);

        // 게시글 모집 재개
        recruitment.reopen(now);

        recruitmentsRepository.flush();

        return RecruitmentDetailResponseDto.from(
                recruitment,
                RecruitmentParticipationView.MINE,
                null,
                recruitmentBookmarksRepository.existsByUser_IdAndRecruitment_Id(userId, recruitment.getId()),
                now,
                hashIdsUtils.encode(recruitment.getAuthor().getId())
        );
    }



    @Transactional
    public RecruitmentDetailResponseDto cancelRecruitment(
            Long userId,
            UUID recruitmentId,
            RecruitmentCancelRequestDto request
    ){
        applyLockTimeout();

        // 게시글 조회
        Recruitments recruitment = recruitmentsRepository.findByPublicIdForUpdate(recruitmentId)
                .orElseThrow(()->new BusinessException(ErrorCode.RECRUITMENT_NOT_FOUND));


        // 게시글이 숨김 처리되어 있으면 거부
        if(recruitment.getVisibility() == RecruitmentVisibility.HIDDEN){
            throw new BusinessException(ErrorCode.RECRUITMENT_HIDDEN);
        }


        // user가 게시글의 author인지 확인
        if(!recruitment.getAuthor().getId().equals(userId)){
            throw new BusinessException(ErrorCode.NOT_RECRUITMENT_AUTHOR);
        }

        // 현재 시간
        LocalDateTime now = LocalDateTime.now(clock);

        // 취소
        contentModerationService.validateClean(request.getCancelReason());
        recruitment.cancel(request.getCancelReason(), now);
        recruitmentChatRooms.close(recruitment.getId());

        recruitmentsRepository.flush();
        recruitmentNotifications.cancelled(recruitment);

        return RecruitmentDetailResponseDto.from(
                recruitment,
                RecruitmentParticipationView.MINE,
                null,
                recruitmentBookmarksRepository.existsByUser_IdAndRecruitment_Id(userId, recruitment.getId()),
                now,
                hashIdsUtils.encode(recruitment.getAuthor().getId())
        );
    }

    @Transactional
    public RecruitmentDetailResponseDto endRecruitment(
            Long userId,
            UUID recruitmentId
    ){
        applyLockTimeout();

        // 게시글 조회
        Recruitments recruitment = recruitmentsRepository.findByPublicIdForUpdate(recruitmentId)
                .orElseThrow(()->new BusinessException(ErrorCode.RECRUITMENT_NOT_FOUND));


        // 게시글이 숨김 처리되어 있으면 거부
        if(recruitment.getVisibility() == RecruitmentVisibility.HIDDEN){
            throw new BusinessException(ErrorCode.RECRUITMENT_HIDDEN);
        }



        // user가 게시글의 author인지 확인
        if(!recruitment.getAuthor().getId().equals(userId)){
            throw new BusinessException(ErrorCode.NOT_RECRUITMENT_AUTHOR);
        }


        // 현재 시간
        LocalDateTime now = LocalDateTime.now(clock);

        // 활동 시작 이후 게시판 처리 종료
        recruitment.end(now);

        recruitmentsRepository.flush();

        return RecruitmentDetailResponseDto.from(
                recruitment,
                RecruitmentParticipationView.MINE,
                null,
                recruitmentBookmarksRepository.existsByUser_IdAndRecruitment_Id(userId, recruitment.getId()),
                now,
                hashIdsUtils.encode(recruitment.getAuthor().getId())
        );

    }



}
