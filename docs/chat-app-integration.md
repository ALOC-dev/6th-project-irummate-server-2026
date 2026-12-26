# 채팅 앱 연동 및 실기기 확인

매칭·모집 채팅방의 앱 연동 절차와 Android·iOS 실기기 확인 항목이다. 백엔드 구현은 완료됐으며 앱 연동과 실기기 검증은 진행 전이다.

[채팅 설계와 구독 결정](chat-recruitment-design.md#채팅-이벤트-구독-통합) · [채팅과 FCM 성능 측정](chat-performance.md)

## STOMP 구독과 읽음 동기화

`/ws/chat`에 연결하고 메시지는 `/app/chat/send`로 보낸다. 연결마다 아래 채널을 한 번씩 구독한다. 메시지·읽음·개인 알림은 각 이벤트의 `roomId`로 방을 구분한다. [채팅 WebSocket 계약](../README.md#채팅-apichat)

| 구독 경로 | 앱에서 사용하는 데이터 |
|---|---|
| `/user/queue/chat-events` | `MESSAGE`, `READ`, `NOTIFICATION`, `SEND_ACK` 수신 |
| `/user/queue/chat-errors` | 전송을 요청한 연결에만 전달되는 오류. 응답은 `errorCode`, `message`와 요청에 포함된 `roomId`, `clientMessageId`를 담는다. |

새 앱은 최초 전송 전에 UUID를 만들고 `/app/chat/send`에 `roomId`, `message`, `clientMessageId`를 보낸다. 같은 전송을 재시도하거나 재연결 후 다시 보낼 때에는 같은 UUID를 사용한다. 저장 확인은 `/user/queue/chat-events`의 `SEND_ACK`로 받는다. 앱은 `clientMessageId`와 `messageId`를 연결해 대기 메시지를 확정한다. 재연결 시에는 기존 REST 조회로 메시지와 읽음 상태를 맞춘다.

서버는 같은 방·발신자·전송 ID를 재시도하면 기존 `messageId`로 확인만 돌려준다. 같은 전송 ID에 다른 본문을 사용하면 `UPDATE_CONFLICT`가 반환된다. 구버전의 `roomId`, `message` 요청도 사용할 수 있으며, 전송 ID를 보내는 앱부터 재전송 중복 방지가 적용된다.

전송 오류를 받으면 응답의 `roomId`와 `clientMessageId`로 해당 대기 메시지를 찾아 실패로 표시한다. 요청에 `clientMessageId`가 없으면 오류 응답에서도 생략한다. `roomId`도 요청에 값이 있을 때 반환한다.

| 이벤트 `type` | 필드와 앱 처리 |
|---|---|
| `MESSAGE` | `roomId`, `messageId`, `senderId`, `senderName`, `senderProfileImageUrl`, `message`, `createdAt`, `isRead`. 대화와 방 목록의 마지막 메시지를 반영한다. 자신의 메시지 반향은 `senderId`로 식별하고, 인앱 배너는 상대 메시지에만 표시한다. |
| `READ` | `roomId`, `readerId`, `lastReadMessageId`. 읽음 위치를 갱신한다. |
| `NOTIFICATION` | `roomId`, `messageId`, `unreadCount`, `totalUnreadCount`. 방·탭 미읽음 숫자를 서버 값으로 갱신한다. |
| `SEND_ACK` | `roomId`, `clientMessageId`, `messageId`. 메시지가 서버에 저장됐다는 확인이며, 그 전송을 요청한 연결만 받는다. |

서버는 `MESSAGE`를 미읽음 집계보다 먼저 발행한다. 앱은 도착 순서와 관계없이 `type`별로 처리하고, `SEND_ACK`와 `MESSAGE`가 모두 오면 서버 `messageId`로 합친다.

### 읽음 처리

| 상황 | 앱 동작 |
|---|---|
| 방 최초 진입·복귀·재연결 | `GET /api/chat/rooms/{roomId}/messages`로 열린 방의 최신 메시지와 1:1 읽음 상태를 맞춘다. 조회 중 받은 이벤트도 반영하고 `messageId`로 중복을 제거한다. |
| 화면에서 새 메시지까지 확인 | `PATCH /api/chat/rooms/{roomId}/read`에 `{"lastReadMessageId":150}`처럼 본 마지막 메시지 ID를 보낸다. 다른 방이나 목록에서 메시지를 수신하는 것만으로는 그 방의 읽음 위치가 바뀌지 않는다. |
| 상대의 `READ` 수신 | 1:1 방에서 내가 보낸 메시지 중 해당 ID까지 읽음으로 표시한다. 방과 `readerId`별로 가장 큰 읽음 위치를 유지한다. 모집방의 메시지 `isRead`는 `null`이다. |
| 본인의 읽음 PATCH 성공 또는 다른 기기의 본인 `READ` 수신 | 방별·전체 미읽음을 서버 값으로 다시 맞춘다. PATCH 응답과 `READ`에는 개수가 들어 있지 않다. |

푸시 탭, 일반 앱 복귀, STOMP 재연결 시 `GET /api/chat/rooms`와 `GET /api/chat/unread-count`로 목록과 방별·전체 미읽음 개수를 다시 가져온다. 다른 기기에서 이미 읽었을 수 있으므로 푸시 수신 횟수로 미읽음 수를 계산하지 않는다. [채팅 API](../src/main/java/com/irummate/domain/chat/controller/ChatController.java)

### 채팅방 만료와 차단 안내

- 방 진입·복귀 시 `GET /api/chat/rooms`의 `status`가 `CLOSED`면 입력창을 비활성화한다. 열어둔 방에서 `CHAT_ROOM_CLOSED`가 오면 목록을 새로고침한다.
- 1:1 전송에 `USER_BLOCKED`가 오면 “해당 사용자와의 상호작용이 제한되어 있습니다.”를 표시한다.
- 모집방 진입·복귀 및 차단·해제 직후에는 채팅방 목록에서 `recruitment.hasBlockedParticipant`를 갱신한다. `true`면 방 상단에 “차단한 사용자가 이 방에 있습니다. 모집방에서는 모든 참여자의 메시지가 계속 표시됩니다.”라고 안내한다. 모집방의 차단 안내는 [채팅 차단 정책](chat-recruitment-design.md#44-사용자-차단)을 따른다.

## 앱 상태별 알림 표시

같은 새 메시지의 WebSocket 이벤트와 FCM 푸시가 포그라운드에 있는 앱에 모두 도착할 수 있다. 앱이 앞에 있을 때는 WebSocket으로 화면을 갱신하고, `type=CHAT_MESSAGE`인 FCM의 시스템 배너는 표시하지 않는다.

| 앱 상태 | 표시 규칙 |
|---|---|
| 해당 채팅방을 보는 중 | 새 메시지를 화면에 추가하고 실제로 확인한 위치까지 읽음 처리한다. 같은 방의 새 메시지 배너는 표시하지 않는다. |
| 앱에서 다른 화면을 보는 중 | 상대의 `MESSAGE`를 받으면 목록을 갱신하고 필요한 경우 `messageId`당 인앱 배너를 한 번 표시한다. `NOTIFICATION`은 미읽음 숫자를 갱신한다. |
| 앱이 백그라운드에 있거나 닫힘 | 수신 설정과 기기 권한이 허용되면 FCM 시스템 알림을 표시한다. 탭해서 들어오면 서버 값으로 채팅 목록과 미읽음 개수를 맞춘다. |

수신자가 메시지를 바로 읽어도, 이미 등록된 푸시 작업은 발송될 수 있다. 현재 서버는 발송 직전에 기기·세션·푸시 설정과 방 멤버십을 확인한다. 읽은 메시지를 발송 전에 제외하는 정책은 별도다. [발송 대상 재확인](../src/main/java/com/irummate/domain/notification/repository/PushJobRepository.java)

### 푸시를 탭했을 때

시스템 알림에는 “새 메시지가 도착했어요.”를 표시한다. 앱은 FCM 데이터의 `type=CHAT_MESSAGE`, `targetType=CHAT_ROOM`을 확인하고 `targetId`를 숫자 채팅방 ID의 문자열로 읽는다. 로그인 후 기존 채팅 API로 방을 열고, 접근 권한이 사라진 방이면 목록으로 돌아간다. [푸시 데이터](../src/main/java/com/irummate/domain/notification/service/NotificationEvent.java) · [채팅방 메시지 API](../src/main/java/com/irummate/domain/chat/controller/ChatController.java)

## 실기기 확인 항목

| 조건 | 기대 동작 |
|---|---|
| 수신자 앱을 닫은 뒤 1:1·모집방에서 새 메시지 전송 | 알림을 허용한 수신 기기에 푸시가 표시되고, 탭하면 해당 방이 열린다. 발신자에게는 이 메시지의 푸시가 표시되지 않는다. |
| 수신자가 해당 채팅방을 보는 중 새 메시지 전송 | 메시지와 미읽음 표시가 갱신되고 인앱·시스템 배너가 표시되지 않는다. |
| 수신자가 앱에서 다른 화면을 보는 중 새 메시지 전송 | 목록과 미읽음 표시가 갱신된다. 배너를 사용하는 화면에서는 인앱 배너만 한 번 표시된다. |
| 푸시 탭, 일반 앱 복귀, STOMP 재연결 | 각 경로에서 채팅 목록과 방별·전체 미읽음 표시가 서버 값과 일치한다. 다른 기기에서 먼저 읽은 경우도 포함한다. |
| 1:1 채팅방에서 수신자가 새 메시지를 읽음 | 수신 앱의 읽음 PATCH가 성공하고, 발신 앱은 `READ`를 받아 해당 메시지까지 읽음으로 표시한다. 같은 수신 계정의 다른 기기에서도 미읽음 표시가 갱신된다. |
| 수신자가 채팅 푸시를 끈 상태에서 새 메시지 전송 | 시스템 푸시가 표시되지 않고, 앱이 STOMP에 연결되어 있으면 새 메시지와 미읽음 갱신은 계속된다. |
| 멤버 탈퇴·강퇴가 반영된 뒤 모집방에서 새 메시지 전송 | 해당 사용자에게 새 푸시가 오지 않고, 이전 알림으로 진입을 시도해도 방의 메시지를 조회할 수 없다. |
