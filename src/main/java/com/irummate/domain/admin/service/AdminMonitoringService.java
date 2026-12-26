package com.irummate.domain.admin.service;

import com.irummate.domain.admin.dto.AdminMonitoringSummaryResponseDto;
import com.irummate.domain.admin.dto.AdminMonitoringUserResponseDto;
import com.irummate.domain.admin.dto.AdminMonitoringUsersResponseDto;
import com.irummate.domain.admin.repository.AdminMonitoringRepository;
import com.irummate.domain.admin.repository.AdminMonitoringRepository.ChatCounts;
import com.irummate.domain.admin.repository.AdminMonitoringRepository.MatchCounts;
import com.irummate.domain.chat.entity.ChatRoomStatus;
import com.irummate.domain.chat.repository.ChatMessageRepository;
import com.irummate.domain.chat.repository.ChatRoomRepository;
import com.irummate.domain.matching.repository.MatchRepository;
import com.irummate.domain.user.entity.UserRole;
import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.util.HashIdsUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AdminMonitoringService {

    private static final ZoneId SERVICE_ZONE = ZoneId.of("Asia/Seoul");

    private final MatchRepository matchRepository;
    private final ChatRoomRepository chatRoomRepository;
    private final ChatMessageRepository chatMessageRepository;
    private final UsersRepository usersRepository;
    private final AdminMonitoringRepository monitoringRepository;
    private final HashIdsUtils hashIdsUtils;

    public AdminMonitoringSummaryResponseDto getSummary() {
        LocalDateTime todayStart = LocalDate.now(SERVICE_ZONE).atStartOfDay();

        return new AdminMonitoringSummaryResponseDto(
                new AdminMonitoringSummaryResponseDto.MatchingSummary(
                        matchRepository.countHeartSent(),
                        matchRepository.countHeartMatched(),
                        matchRepository.countConfirmPending(),
                        matchRepository.countFinalConfirmed(),
                        matchRepository.countClosed()
                ),
                new AdminMonitoringSummaryResponseDto.ChatSummary(
                        chatRoomRepository.countActiveUserRooms(),
                        chatRoomRepository.countActiveUserRoomsByStatus(ChatRoomStatus.OPEN),
                        chatRoomRepository.countActiveUserRoomsByStatus(ChatRoomStatus.CLOSED),
                        chatMessageRepository.countActiveUserRoomMessages(),
                        chatMessageRepository.countActiveUserRoomMessagesByCreatedAtGreaterThanEqual(todayStart)
                ),
                LocalDateTime.now(SERVICE_ZONE)
        );
    }

    public AdminMonitoringUsersResponseDto getUsers() {
        var users = usersRepository.findAllByRoleAndStatusWithDetails(UserRole.USER, UserStatus.ACTIVE);
        if (users.isEmpty()) {
            return new AdminMonitoringUsersResponseDto(List.of());
        }

        var userIds = users.stream().map(Users::getId).toArray(Long[]::new);
        var matchCounts = monitoringRepository.findMatchCountsForUsers(userIds).stream()
                .collect(Collectors.toMap(MatchCounts::getUserId, Function.identity()));
        var chatCounts = monitoringRepository.findChatCountsForUsers(userIds).stream()
                .collect(Collectors.toMap(ChatCounts::getUserId, Function.identity()));

        return new AdminMonitoringUsersResponseDto(users.stream()
                .map(user -> toMonitoringUser(user, matchCounts.get(user.getId()), chatCounts.get(user.getId())))
                .toList());
    }

    private AdminMonitoringUserResponseDto toMonitoringUser(Users user, MatchCounts matching, ChatCounts chat) {
        return new AdminMonitoringUserResponseDto(
                hashIdsUtils.encode(user.getId()),
                user.getUserDetails() == null ? null : user.getUserDetails().getRealName(),
                user.getNickname(),
                matching == null ? 0 : matching.getHeartSentCount(),
                matching == null ? 0 : matching.getHeartReceivedCount(),
                matching == null ? 0 : matching.getHeartMatchedCount(),
                matching != null && matching.getFinalConfirmed(),
                chat == null ? 0 : chat.getOpenChatRoomCount(),
                chat == null ? 0 : chat.getClosedChatRoomCount()
        );
    }
}
