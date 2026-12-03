# 이룸메이트 매칭·모집 채팅 설계

매칭 1:1 방과 모집 단체방이 공유하는 멤버십, 읽음 커서, 접근 권한, 이벤트 전달 규칙을 정리한다.

[앱 연동과 실기기 확인](chat-push-app-integration.md) · [채팅과 FCM 성능 측정](chat-performance.md)

2026-11-19에 확인한 `test` 커밋 `610e76c7db31081dfa4a7e6e676511190e28d34f`의 구현 전 상태는 §1.2에 기록했다. ✅는 확정 정책, 🛠️는 권장 구현, ⚠️는 확인·협의 항목이다.

---

## 0. 설계 요약

- **방과 멤버십.** `ChatRoom.type`으로 `MATCH`와 `RECRUITMENT`를 구분한다. 모집글과 모집 채팅방은 1:1로 연결하고, 참가·탈퇴·강퇴와 채팅 멤버십을 같은 트랜잭션에서 갱신한다. [도메인 구조](#2-도메인-구조-및-db-설계)
- **방 종료.** 매칭 최종 확정은 다른 MATCH 방에만 영향을 준다. 모집 마감 중에는 모집방을 유지하고, 게시글이 취소되거나 활동 시작 후 72시간이 지나면 채팅 전송을 종료한다. [생명주기](#3-모집-게시판과-채팅방-생명주기)
- **접근과 읽음.** `ChatRoomMember`가 접근 권한과 사용자별 읽음 위치의 기준이다. 탈퇴·강퇴된 사용자는 해당 방에 접근할 수 없으며, 신규 참가자의 미읽음은 가입 이후 메시지부터 계산한다. [접근 권한](#4-채팅-접근-및-권한-모델) · [읽음 커서](#5-사용자별-읽음-커서와-unread)
- **이벤트 전달.** 커밋 후 현재 멤버의 유효 연결에 개인 채널로 이벤트를 보낸다. 기존 연결도 강퇴 후 해당 방 이벤트가 차단돼야 한다. [WebSocket 전달](#73-두-방-유형의-개인-채널-전달)

---

## 1. 배경과 범위

### 1.1 목적

- 매칭 성립 시 두 사용자가 대화하는 **MATCH 1:1 채팅**은 그대로 유지한다.
- 밥 친구, 러닝 친구, 공동구매 등 **모집 게시글 기반 RECRUITMENT 단체채팅**을 추가한다.
- 한 벌의 메시지/멤버/읽음/권한 로직으로 두 유형을 처리한다.
- 조회 성능과 읽음 이벤트의 기존 동작을 가능한 한 유지한다.

### 1.2 통합 전 코드 스냅샷

| 영역 | 통합 전 동작 | 통합 시 고려 사항 |
|---|---|---|
| `ChatRoom` | `matchRequest`가 `@OneToOne` + `nullable=false` + `unique=true` | RECRUITMENT 방 생성 불가. nullable 및 새 연결 필요 |
| `ChatRoomRepository` | `MatchRequests.userLow/userHigh`로 참여자/상대방을 조회 | 모든 참여자 판단을 멤버 기반으로 바꿀 것 |
| `ChatMessage` | `isRead` Boolean | 사용자별 읽음 표현 불가 |
| `ChatMessageRepository` | `isRead=false` 카운트 및 일괄 UPDATE | 읽음 커서 기반으로 교체 |
| `ChatService` | 목록·메시지·읽음·전송·방 생성/종료를 한 서비스에서 처리 | 복잡해짐. 역할 분리 권장 |
| `ChatWebSocketController` | `/app/chat/send`, `/topic/room/{roomId}` 전송, `/queue/user/{hashedUserId}` 상대 1명 알림 | 단체방 복수 수신자 지원 필요 |
| `ChatController` | `PATCH /api/chat/rooms/{roomId}/read` → READ 이벤트를 Topic으로 발행 | REST 저장 + WebSocket 통지 방식 자체는 유지 가능 |
| `WebSocketConfig` | CONNECT/SUBSCRIBE/SEND 인증·SUBSCRIBE 시 매칭 당사자 확인 | 멤버 기준 권한 + 구독 후 강퇴 처리 필요 |
| `RecruitmentService` | 글 생성과 HOST의 `RecruitmentParticipants` 기록 | 채팅방/HOST 채팅멤버 생성 연동 |
| `RecruitmentParticipationService` | JOINED/LEFT/REMOVED 및 재참여 불가 | 같은 트랜잭션에서 채팅멤버와 동기화 |
| `RecruitmentLifecycleService` | 모집 마감/활동 시작 시 종료를 배치 SQL 처리 | 채팅 종료 정책은 별도 시간축으로 처리 |
| `AdminMonitoringService` | 매칭 기반 채팅 통계 쿼리 | MATCH 전용 지표인지 전체 채팅 지표인지 명시 |
| 빌드/DB | 코드 확인 당시 Spring Boot `4.1.2`, `ddl-auto=update`, Flyway 주석 처리 | 신규 PostgreSQL DB에서 스키마 생성과 제약 검증 |

참조 파일:
- [`ChatRoom.java`](https://github.com/ALOC-dev/6th-project-irummate-server-2026/blob/test/src/main/java/com/irummate/domain/chat/entity/ChatRoom.java)
- [`ChatService.java`](https://github.com/ALOC-dev/6th-project-irummate-server-2026/blob/test/src/main/java/com/irummate/domain/chat/service/ChatService.java)
- [`ChatMessageRepository.java`](https://github.com/ALOC-dev/6th-project-irummate-server-2026/blob/test/src/main/java/com/irummate/domain/chat/repository/ChatMessageRepository.java)
- [`WebSocketConfig.java`](https://github.com/ALOC-dev/6th-project-irummate-server-2026/blob/test/src/main/java/com/irummate/global/config/WebSocketConfig.java)
- [`RecruitmentService.java`](https://github.com/ALOC-dev/6th-project-irummate-server-2026/blob/test/src/main/java/com/irummate/domain/recruitment/service/RecruitmentService.java)
- [`RecruitmentParticipationService.java`](https://github.com/ALOC-dev/6th-project-irummate-server-2026/blob/test/src/main/java/com/irummate/domain/recruitment/service/RecruitmentParticipationService.java)

### 1.3 범위에 포함되지 않는 것

- 새로운 인증 시스템, 대규모 채팅 아키텍처(Redis/Kafka 등), 파일·사진 채팅, 메시지 삭제/수정, 재참여 허용, 별도의 채팅방 관리자 역할, 개인별 읽음 내역 전체 공개, 신고·차단 정책의 전면 재설계는 이번 목표가 아니다.
- MatchRequests 자체를 없애지 않는다. **방 생성 근거와 최종 확정 상태 관리**에 계속 사용한다.
- 모집 게시판의 기존 마감/참여/재참여 제한 비즈니스 규칙을 의도치 않게 변경하지 않는다.

---

## 2. 도메인 구조 및 DB 설계

### 2.1 관계

```mermaid
flowchart TD
    MATCH[MatchRequests] -->|0..1 MATCH 방| ROOM[ChatRoom]
    RECRUIT[Recruitments] -->|0..1 RECRUITMENT 방| ROOM
    ROOM -->|1:N| MEMBER[ChatRoomMember]
    ROOM -->|1:N| MSG[ChatMessage]
    USER[Users] -->|1:N| MEMBER
    USER -->|송신자| MSG
    RECRUIT --> RP[RecruitmentParticipants]
    USER --> RP
```

`RecruitmentParticipants`는 모집 참가 비즈니스 상태(`HOST/MEMBER`, `JOINED/LEFT/REMOVED`)를 관리하고, `ChatRoomMember`는 현재 채팅 접근과 사용자별 읽음 상태를 관리한다. **상태 복제가 필요한 부분(`JOINED ↔ leftAt NULL`)은 동일 트랜잭션에서 일관성 있게 유지**한다.

### 2.2 `ChatRoom`

```text
id                  BIGINT PK
 type                ENUM(string): MATCH | RECRUITMENT, NOT NULL
match_request_id     BIGINT NULL, UNIQUE FK -> match_requests
recruitment_id       BIGINT NULL, UNIQUE FK -> recruitments
status              ENUM(string): OPEN | CLOSED, NOT NULL
close_at             TIMESTAMP NULL
created_at           TIMESTAMP NOT NULL
```

- ✅ `type = MATCH`: `matchRequest != null`, `recruitment == null`, `closeAt == null`(매칭 종료는 별도 매칭 비즈니스 이벤트로 관리).
- ✅ `type = RECRUITMENT`: `matchRequest == null`, `recruitment != null`, `closeAt = recruitment.activityAt + 3일`.
- 🛠️ DB CHECK로 타입과 FK의 배타성을 강제한다. 정확한 테이블/컬럼명은 **실제 DB 스키마 확인 후** 작성한다.
- 🛠️ 매칭 요청에 방이 하나, 모집글에 방이 하나만 생성되도록 각각 유니크 제약을 둔다.
- ✅ `status=CLOSED`이면 멤버에게 메시지 **조회는 허용**, 전송은 금지한다.
- ⚠️ 추후 `ROOM_MODE`가 필요한 요구가 생기기 전까지 `DIRECT/GROUP` 필드를 추가하지 않는다.

`closeAt`은 **목록 상태와 메시지 전송이 공유하는 마감 시각**이다. `now >= closeAt`이면 목록 응답은 `CLOSED`이고 `sendMessage`는 거절된다.

### 2.3 `ChatRoomMember`

```text
id                      BIGINT PK
room_id                 BIGINT NOT NULL FK -> chat_rooms
user_id                 BIGINT NOT NULL FK -> users
joined_at               TIMESTAMP NOT NULL
left_at                 TIMESTAMP NULL
last_read_message_id    BIGINT NULL
UNIQUE(room_id, user_id)
```

- ✅ `leftAt == null`: 현재 유효 채팅 멤버. `leftAt != null`: 탈퇴/강퇴되어 접근 불가.
- ✅ `role`/`JOINED/LEFT/REMOVED`를 중복 저장하지 않는다. 해당 의미는 `RecruitmentParticipants`에 존재한다.
- 🛠️ `lastReadMessageId`는 별도 FK 없이 Long 커서로 보관 가능하되, **갱신하려는 메시지가 해당 방에 속하는지** 서버가 검증해야 한다. FK로 묶더라도 방 일치성은 단일 FK로 보장되지 않는다.
- ✅ 기존 모집 정책상 한번 참여하면 재참여가 불가능하다. 따라서 `(room,user)` 단일 행 + `leftAt`으로 충분하다.
- ⚠️ 향후 재참여 허용 시에는 멤버 재활성화/재참여 세대(join epoch)/읽음 초기화/과거 메시지 권한 정책을 별도로 설계한다. 이번에는 구현하지 않는다.

**권장 인덱스**: `UNIQUE(room_id,user_id)`; 멤버 조회를 위한 `(user_id,left_at,room_id)`; 룸별 사용자 조회를 위한 `(room_id,left_at,user_id)`(실제 실행계획 검토 후 중복 인덱스 최소화).

### 2.4 `ChatMessage`

기존 필드 `id`, `room`, `sender`, `message`, `createdAt`은 유지한다. 메시지 ID는 현재 BIGINT 단조 증가 커서에 사용된다.

- ✅ 새 unread 계산에서 `isRead`는 사용하지 않는다.
- 🛠️ 기존 `isRead` 경로는 멤버 읽음 커서와 프론트 호환 동작을 검증한 뒤 정리한다.
- 메시지 응답의 `isRead` 계약은 §6.3을 참고한다.
- 🛠️ 권장 인덱스: `chat_messages(room_id,id)` (과거 메시지 조회·최종 메시지·unread 커서 필터에 공통 사용). 기존 PK/인덱스와 중복 여부 확인.

---

## 3. 모집 게시판과 채팅방 생명주기

### 3.1 게시글 상태와 채팅 정책

| Recruitment.status | 의미(현재 코드) | 신규 참여 | 기존 멤버 채팅 전송 | 채팅방 처리 |
|---|---|---|---|---|
| `OPEN` | 모집 중 | 기존 게시판 규칙에 따라 가능 | 허용 | `ChatRoom.OPEN` |
| `CLOSED` | 정원 충족·수동 마감·마감 시각 경과 | 불가 | **허용** | 닫지 않음 |
| `CANCELLED` | 작성자가 취소 | 불가 | **즉시 금지** | `ChatRoom.CLOSED` |
| `ENDED` | **활동 시작 시각 경과로 게시글 종료** | 불가 | `closeAt` 전까지 허용 | `activityAt + 72시간`부터 목록에 `CLOSED` 표시 |

**중요**: 게시판 `CLOSED`와 채팅방 `CLOSED`는 같은 의미가 아니다. 게시글 `ENDED`는 실제 활동의 종료 완료를 뜻하지 않는다. 현재 요구사항은 **활동 시작 시각 기준 +72시간**으로 확정한다.

### 3.2 `closeAt` 계산 및 변경

- ✅ 모집글 생성과 함께 방을 생성하면서 `closeAt = activityAt.plusDays(3)`으로 설정한다. 현재 코드의 `LocalDateTime`과 `Asia/Seoul` 기준을 일관되게 따른다. 이 문서에서 '3일'은 **72시간 경과**를 의미한다.
- ✅ 활동 일시(`activityAt`)가 수정될 경우 같은 트랜잭션에서 `closeAt`도 갱신한다.
- ✅ 게시글이 취소되면 `closeAt`을 기다리지 않고 즉시 `ChatRoom.CLOSED` 처리한다. 닫힌 방을 재개방하지 않는다.
- ✅ 게시글이 정원 충족/모집 마감 등으로 `CLOSED`가 되거나 이후 모집 재개되더라도 기존 채팅방은 그대로 유지한다.
- 채팅방 만료 전용 스케줄러는 매분 15초에 만료된 `OPEN` 모집 채팅방을 최대 50개씩 `CLOSED`로 갱신한다. `closeAt`, 방 ID 순으로 처리하며 잠긴 방은 다음 실행에서 다시 확인한다. 모집글 마감·종료 작업과는 별도 트랜잭션이다.
- 목록 조회와 메시지 전송은 같은 종료 판정을 사용한다. 서버 현재 시각이 `closeAt`에 도달하면 목록에서 `CLOSED`를 반환하고 새 메시지 전송을 거절한다. 기존 메시지는 계속 조회할 수 있다.
- 로컬 PostgreSQL에서 합성 모집방 1만 개로 확인한 배치 실행 시간은 만료 0건에서 0.165ms, 만료 대기 500건 중 50건을 갱신할 때 1.416ms였다. 두 실행 모두 `idx_chat_rooms_expiry`로 대상을 찾았다. 운영 동시 부하와 인덱스 생성 시간은 이 측정 범위에 포함하지 않았다.
- ⚠️ 예시: 활동 시작 2026-11-20 18:00(한국시간) → 종료 마감 2026-11-23 18:00(한국시간). 활동 지속 시간이나 실제 종료 시간은 이번 정책에 반영하지 않는다.

### 3.3 작성·참여·탈퇴·강퇴 흐름

**글 생성** — `RecruitmentService.createRecruitment()` 트랜잭션 안에서:

1. 기존 유효성·권한·활동 일시 검증.
2. `Recruitments` 생성 및 저장.
3. 기존 `RecruitmentParticipants.createHost()` 저장(`HOST/JOINED`).
4. `RECRUITMENT` 채팅방 생성(`recruitment_id` 유니크, `closeAt=activityAt+3일`).
5. 작성자 `ChatRoomMember` 추가(`leftAt=null`, 초기 커서 설정).
6. **한 단계라도 실패하면 전체 롤백**. 게시글만 생기고 방이 없거나 HOST 멤버가 없는 상태를 허용하지 않는다.

**일반 참여** — `RecruitmentParticipationService.joinRecruitment()` 트랜잭션 안에서:

1. 현재 코드의 게시글 `PESSIMISTIC_WRITE` 잠금, 숨김/재참여/정원/일시/상태 검증 유지.
2. `RecruitmentParticipants(MEMBER, JOINED)` 저장, 모집 인원 증가.
3. 해당 게시글의 방을 찾고 `ChatRoomMember` 생성. `lastReadMessageId`를 **현재 해당 방의 마지막 메시지 ID**로 초기화. 메시지가 없다면 `null` 또는 `0`으로 일관성 있게 표현.
4. 참여 기록·인원·채팅 멤버를 **하나의 DB 트랜잭션**에서 커밋. 잠금 순서도 고정해 동시 참여/수정 경쟁 상황을 처리.
5. 새 멤버는 과거 메시지를 열람할 수 있지만, 과거 메시지는 unread가 아니다.

**자진 탈퇴** — `leaveRecruitment()`:

1. 기존 HOST 탈퇴 금지, JOINED 여부, 활동 시작 전 정책 유지.
2. 게시판 참가 기록을 `LEFT`, 참가자 수 감소.
3. 채팅 멤버의 `leftAt=now` 설정. 해당 방의 **읽기·쓰기·SUBSCRIBE·개인 이벤트 수신 대상에서 제외**.
4. 양쪽 변경을 한 트랜잭션에서 커밋.

**강퇴** — `removeParticipant()`:

1. 기존 HOST 권한, 대상 JOINED 여부, 활동 시작 전 정책 등 유지.
2. `RecruitmentParticipants.REMOVED` + 사유 저장, 참가자 수 감소.
3. 대상 `ChatRoomMember.leftAt=now` 설정.
4. 커밋 이후 기존 WebSocket 연결/구독을 통한 메시지 수신이 **실질적으로 차단**되도록 구현(§7). 프론트가 스스로 구독 해제한다는 가정만으로 보안을 해결하지 않는다.

**매칭 채팅방** — `ChatService.createChatRoomIfNotExists(matchRequestId)`:

1. 기존 상호 HEART 성립 및 `(match_request_id)` 중복 방지 유지.
2. `type=MATCH` 방 생성 시 매칭 당사자 두 명을 `ChatRoomMember`에 등록한다.
3. 동일 MATCH 방 생성 요청이 중복되더라도 **방 1개 + 멤버 2명**만 존재하도록 멱등 처리한다.
4. 최종 확정/거절/매칭 종료 시 닫을 방은 오직 `type=MATCH`인 방으로 제한한다.

### 3.4 유의사항: 최종 매칭 처리와 무관한 모집방 보존

현재 `MatchingService.confirm()`과 `closeAllMatchRequestsByUserId()`는 `ChatService.closeChatRoomsByUserIdExceptMatchRequestId()` 또는 `closeChatRoomsByUserId()`를 호출하고, 그 내부는 매칭 연관 경로로 방들을 가져온다. 멤버 기반 조회로 단순 교체하면 **해당 사용자의 RECRUITMENT 방까지 닫히는 회귀 버그**가 생긴다.

- ✅ `closeOtherMatchRoomsByUserId` 등 명시적인 **MATCH 전용 종료** 쿼리/서비스 메서드로 변경한다.
- ✅ 최종 확정된 현재 MATCH 방을 유지할지 닫을지는 **기존 코드의 비즈니스 동작을 그대로** 따른다.
- 🛠️ 테스트: 사용자 U가 MATCH 2개와 RECRUITMENT 1개에 소속 → MATCH 확정 시 비선택 MATCH만 CLOSED, RECRUITMENT는 OPEN 유지.

---

## 4. 채팅 접근 및 권한 모델

### 4.1 공통 조건

```
사용자 상태 == ACTIVE
AND 사용자 역할 == USER
AND room_member(roomId, userId).exists
AND room_member.leftAt IS NULL
```

- **메시지 조회 / 방 목록 / unread / 방 상세**: 위 조건을 만족하며, CLOSED인 방도 과거 메시지 조회 가능.
- **메시지 전송**: 위 조건에 추가로 `room.status=OPEN`, `now < closeAt`(RECRUITMENT의 경우)이 필요.
- **개인 알림 수신**: 이벤트 발행 시 실제 현재 멤버만 대상. `leftAt != null`이면 대상에서 제외.
- **WebSocket**: CONNECT, SUBSCRIBE, SEND 각각에서 적절한 사용자/세션 검증. 현재 코드의 `validateSession`은 ACTIVE를 검사하지만 USER 역할을 반드시 검사하는 구조인지 추가 검토 필요.
- **ADMIN**: 기존 관리자 모니터링 통계 API는 유지할 수 있지만 **일반 사용자 방 메시지/구독/송신 권한은 불허**.
- **검증 제외**: 기숙사 재학/합격 인증, 설문 완료, 필수정보 입력, 매칭 가능 기간 여부를 채팅 접근 조건으로 추가하지 않는다.

### 4.2 멤버 권한 예외

| 사례 | 메시지 조회 | 메시지 송신 | 실시간 수신 | unread 합산 |
|---|---:|---:|---:|---:|
| ACTIVE USER, 현재 멤버, OPEN | O | O | O | O |
| ACTIVE USER, 현재 멤버, CLOSED | O | X | 과거 대화 갱신 외 새 MESSAGE 없음 | O(정책상 포함 가능) |
| ACTIVE USER, 탈퇴/강퇴된 전 멤버 | X | X | X | X |
| ACTIVE USER, 미가입자 | X | X | X | X |
| ADMIN | X | X | X | X |
| BANNED/WITHDRAWN | X | X | X | X |

⚠️ CLOSED 방의 unread를 **목록과 전체 합계에 언제까지 포함할지**는 UI 요구사항에 따라 조정할 수 있다. 본 설계의 기본값은 **현재 멤버인 한 포함**하고, 방을 숨기거나 메시지를 삭제하지 않는다.

### 4.3 서비스 경계

🛠️ 중복 검증을 피하려면 `ChatRoomAccessService` 또는 `ChatMemberService`에서 `assertReadable`, `assertWritable`, `getActiveMemberIds` 등 공통 메서드를 제공한다. **REST와 STOMP가 동일한 정책**을 호출하도록 한다. 그러나 AOP에만 의존하지 말고 실제 메시지 서비스에서도 검증한다.

---

### 4.4 사용자 차단

- **1:1 매칭방**은 한쪽이 상대를 차단하면 양쪽의 새 메시지 전송을 거절한다. 발신 세션에 `USER_BLOCKED` 오류를 보내고, 메시지 저장과 실시간 전달, FCM 적재는 발생하지 않는다. 기존 대화는 조회할 수 있다. 양쪽의 차단 관계가 모두 해제되면 전송을 재개할 수 있다.
- **모집방**은 함께 참여 중인 사람에게 메시지를 그대로 전달한다. 대화 내역, 마지막 메시지, 미읽음 개수, 실시간 이벤트와 FCM도 기존 규칙을 따른다. 일정 변경 등 방 전체에 필요한 메시지를 모든 참가자가 확인할 수 있다.
- 방 목록의 `recruitment.hasBlockedParticipant`는 로그인 사용자가 직접 차단한 현재 채팅 멤버가 있는 경우에만 `true`다. 앱은 그 사용자에게만 방 상단 안내를 표시한다. 상대방이 나가거나 내가 차단을 해제하면 다음 조회에 반영된다. 개인 차단은 모집방 참여, 방장 권한, 강퇴에 영향을 주지 않는다.

## 5. 사용자별 읽음 커서와 unread

### 5.1 설계 이유

기존 `ChatMessage.isRead` 하나로는 3명 방에서 B만 읽고 C는 안 읽은 상황을 표현할 수 없다. **읽음 상태는 메시지 속성이 아니라 (방, 사용자)별 상태**이다.

예시:

```text
채팅방 마지막 메시지 ID: 150
B.lastReadMessageId = 150 → 150까지 읽음
C.lastReadMessageId = 140 → 141~150 중 C가 아닌 사람이 보낸 메시지만 미읽음
```

### 5.2 unread 계산

```sql
-- 개념 SQL. 실제 테이블/컬럼명, 현재 참여 조건, 타입은 검증 후 적용
SELECT COUNT(*)
FROM chat_messages m
JOIN chat_room_members member ON member.room_id = m.room_id
WHERE member.room_id = :roomId
  AND member.user_id = :userId
  AND member.left_at IS NULL
  AND m.id > COALESCE(member.last_read_message_id, 0)
  AND m.sender_id <> :userId;
```

- ✅ **방별 unreadCount**: 해당 방에서 본인 커서 이후의 **다른 사람이 보낸 메시지 수**.
- ✅ **totalUnreadCount**: 본인이 `leftAt IS NULL` 상태로 참여 중인 모든 방의 unread 합. MATCH와 RECRUITMENT 모두 포함.
- 🛠️ 채팅방 목록은 방 ID 일괄 조회 및 unread 일괄 GROUP BY로 N+1을 피한다. 메시지를 방마다 전체 로드해 Java에서 세지 않는다.
- 🛠️ unread를 DB 컬럼으로 별도 저장하거나 `unreadCount -= N`처럼 직접 감소시키지 않는다. 처음에는 읽음 커서를 기준으로 계산한다. 큰 규모의 성능 문제가 확인되면 별도 캐시 전략을 검토한다.
- ⚠️ `ChatMessage.id`는 전역 증가 ID여도 상관없다. **반드시 `room_id`를 같이 조건으로 넣고** 실제 존재하는 그 방의 메시지 ID만 커서로 허용한다.

### 5.3 읽음 API의 저장 기준

1. 서버는 요청 사용자의 방 접근 권한과 `lastReadMessageId`가 해당 방의 양수 메시지 ID인지 확인한다.
2. 읽음 커서를 조건부 UPDATE로 **원자적·단조 증가**시킨다. 현재 위치가 150이라면 140이나 150을 다시 보내도 성공으로 응답하고 위치를 유지한다.
3. 커서가 전진한 경우 커밋 후 `READ` 이벤트를 발행한다.

같은 방의 메시지 저장은 채팅방 행 잠금으로 직렬화한다. 참가 시에도 같은 잠금을 잡은 뒤 마지막 메시지 ID를 읽어 가입 시점의 읽음 경계를 확보한다. [읽음 요청과 화면 반영](chat-push-app-integration.md#읽음-처리)

**조건부 업데이트 예시**(메시지 방 소속 검증은 먼저 수행):

```sql
UPDATE chat_room_members
SET last_read_message_id = :messageId
WHERE room_id = :roomId
  AND user_id = :userId
  AND left_at IS NULL
  AND (last_read_message_id IS NULL OR last_read_message_id < :messageId);
```

### 5.4 가입 직후 읽음 위치

- ✅ 신규 RECRUITMENT 참가자는 가입 트랜잭션에서 **현재 마지막 메시지 ID**를 초기 커서로 저장. `joinedAt` 이전 대화는 열람할 수 있지만 unread에 포함하지 않는다.
- ✅ 새 MATCH 방은 방과 멤버 2명을 함께 등록하며, 메시지가 없는 상태에서 읽음 커서를 `null`로 시작한다.

### 5.5 읽음 이벤트/표시

`READ`는 `roomId`, `readerId`, `lastReadMessageId`를 현재 방 멤버의 유효 세션에 전달한다. 다른 참가자와 읽은 사용자의 다른 기기가 같은 읽음 위치를 적용할 수 있다. 단체방 전체의 읽음 여부나 인원 수를 표시하려면 별도의 응답 계약이 필요하다. [앱의 읽음 이벤트 처리](chat-push-app-integration.md#읽음-처리)

---

## 6. REST API/DTO 계약

### 6.1 API 목록

REST 및 STOMP 경로는 [README 채팅 API](../README.md#채팅-apichat)에서 확인한다. 앱에서 조회·읽음 요청을 보내는 시점은 [앱 연동 문서](chat-push-app-integration.md)에 정리한다.

### 6.2 채팅방 목록 응답

채팅방 목록은 최신 메시지순으로 정렬한다. 앱은 `type`으로 방을 구분한다. [채팅방 목록 DTO](../src/main/java/com/irummate/domain/chat/dto/ChatRoomResponseDto.java)

| 구분 | 필드 |
|---|---|
| 공통 | `roomId`, `type`, `status`, `lastMessage`, `lastMessageTime`, `unreadCount` |
| `MATCH` | 상대방 공개 ID·이름·프로필 이미지와 `matchStatus`, `confirmedByMe`, `canConfirm` |
| `RECRUITMENT` | `recruitment` 객체의 `recruitmentId`, `title`, `category`, `participantCount`, `hasBlockedParticipant` |

방 상세 API나 모집글 상세의 `chatRoomId` 연결이 추가로 필요해지면, 기존 공개 ID 계약을 기준으로 범위를 결정한다.

### 6.3 메시지 응답의 `isRead`

1:1 방의 메시지 조회에서 `isRead`는 그 메시지를 받은 사용자의 커서와 메시지 ID를 비교해 계산한다. 내가 보낸 메시지에는 상대 커서, 내가 받은 메시지에는 내 커서를 사용한다. 모집방에서는 `isRead`가 `null`이다. [메시지 조회 코드](../src/main/java/com/irummate/domain/chat/service/ChatService.java)

---

## 7. WebSocket 이벤트·구독·보안

### 7.1 유지할 것

- STOMP 연결 엔드포인트 `/ws/chat` 및 클라이언트 SEND `/app/chat/send` 기본 흐름.
- `MESSAGE`, `READ` 이벤트 **의미**와 기존 주요 필드(`roomId`, 메시지 ID/송신자/본문/시각, 읽은 사용자 ID/커서 등).
- 상대 사용자 1명만 찾는 `getPartnerId()` 전제는 제거.
- `ChatRoomMember` 현재 멤버를 이용해 개인 unread/알림 전송 대상을 구한다.

### 7.2 방 Topic의 강퇴 처리 한계

통합 전에 사용하던 방 Topic은 SUBSCRIBE 이후 멤버가 `LEFT/REMOVED`로 바뀌어도 자동으로 구독이 취소되지 않았다.

```
A가 방 구독 → A 강퇴 → 기존 topic 구독 유지
→ 서버가 /topic/room/{roomId}로 메시지 브로드캐스트
→ A가 새 메시지를 받을 위험
```

개인 채널 방식에서는 브로커에 발행하기 전에 서버가 현재 수신자를 다시 확인한다.

### 7.3 두 방 유형의 개인 채널 전달

매칭방과 모집방은 동일한 개인 채널을 사용한다. 구독 주소와 화면별 동작은 [앱 연동 문서](chat-push-app-integration.md#stomp-구독과-읽음-동기화)에서 확인한다.

1. 메시지 저장 또는 읽음 갱신이 커밋되면 현재 멤버와 유효한 수신 세션을 일괄 조회한다.
2. 각 세션의 개인 채널로 이벤트를 보낸다. 발신자의 다른 기기에도 메시지를 전달하고, 개인 알림에서는 발신자를 제외한다.
3. 단일 WebSocket 서버에서 강퇴·탈퇴로 권한이 취소된 연결은 소켓으로 내보내기 전 대기 중인 이벤트도 거른다.

#### FCM 추가 후 두 구독을 유지한 이유

**기존 두 구독을 기본으로 유지한다.** `chat-events`로 `MESSAGE`를 먼저 보내면 미읽음 집계가 지연돼도 앱이 메시지를 바로 반영할 수 있다. 집계 결과는 `chat-notifications`로 전달하므로 기존 앱 계약도 이어갈 수 있다.

실험한 단일 구독안은 메시지와 미읽음 개수를 한 프레임에 담는다. 프레임 수는 줄지만 메시지 발행 전에 미읽음 집계를 완료해야 하고, 앱도 새 이벤트 형태를 읽도록 전환해야 한다. 테스트에서 지연 개선은 조건마다 달랐다. 실험 설정 `chat.delivery.single-subscription`의 기본값은 `false`다. [성능 측정](chat-performance.md#메시지와-미읽음-수신-결과)

FCM을 켜면 메시지 저장 트랜잭션에서 푸시 작업을 등록하고, 실제 발송은 커밋 후 별도 발송기가 처리한다. 푸시 수신 설정을 끈 사용자도 연결 중에는 WebSocket으로 메시지와 미읽음 갱신을 받을 수 있다. [앱 상태별 알림 표시](chat-push-app-integration.md#앱-상태별-알림-표시)

### 7.4 WebSocket 권한

- CONNECT: 유효 JWT·활성 로그인 세션·사용자 ACTIVE + USER 검사.
- SUBSCRIBE: 인증된 연결의 메시지·읽음, 개인 알림, `/user/queue/chat-errors` 세 목적지만 허용한다.
- SEND: 클라이언트가 `/app/chat/send` **이외의 broker 목적지로 직접 발행 불가**라는 기존 보안 정책 유지. 송신 메시지의 방 멤버 검증은 실제 서비스에서도 수행.
- 클라이언트가 구독 중인 상태에서 상태 변경/강퇴/사용자 정지/로그아웃에 대한 보안 기준을 테스트.
- ⚠️ 기존 `validateSession`은 CONNECT·SUBSCRIBE·SEND 시 검증되므로 아무것도 보내지 않는 열린 소켓에 대한 **즉시 세션 폐기** 문제는 별개로 남을 수 있다. 이번 프로젝트의 핵심은 **방 권한 박탈 후 향후 MESSAGE 노출 방지**. 인증 세션 정책과 함께 통합 검토.

### 7.5 개인 알림·unread 이벤트

- 발신자 이외 수신자는 각자 다른 `lastReadMessageId`를 가지므로, 개인 `unreadCount`, `totalUnreadCount`는 **각 수신자 기준으로** 계산한다.
- 여러 수신자의 카운트를 이벤트당 한 번에 집계한다.

### 7.6 Capacitor origin 별도 점검

코드 확인 당시 `SecurityConfig`의 REST CORS에는 `capacitor://localhost`와 `https://localhost`가 있었지만, **`WebSocketConfig.registerStompEndpoints()`의 허용 origin에는 없었다.**

- ⚠️ Codex 시작 시 최신 `test` 확인. 모바일 클라이언트가 실제로 사용하는 WebSocket/SockJS origin 및 브라우저/Capacitor 환경을 확인하고 필요한 origin만 추가.
- ⚠️ REST CORS와 WebSocket origin 설정은 별개다. 무분별한 `*` 허용은 지양.

---

## 8. 신규 DB 및 배포 검증

출시 전 작업이므로 신규 PostgreSQL DB에서 시작한다. 기존 테스트 모집글과 채팅방·메시지·읽음 기록은 이관 범위에서 제외한다.

1. 신규 DB에 `chat_rooms`와 `chat_room_members`의 컬럼, 제약, 인덱스가 생성되는지 확인한다.
2. 새 MATCH 방에 멤버가 정확히 2명 생성되고 유형별 FK와 유니크 제약이 적용되는지 확인한다.
3. 권한·읽음 기준을 전환하는 단계에서 READ 요청, `isRead`, 방 목록 `type`, 실시간 구독 경로를 프론트와 함께 검증한다.

---

## 9. 초기 구현 순서

통합 작업은 기준선과 스키마 확인, 방·멤버 모델, 공통 권한과 MATCH 회귀 보호, 읽음 커서와 조회, 개인 채널 전달, 모집 생명주기 연동 순서로 계획했다. 각 단계에서 기존 MATCH 동작을 검증하는 것이 목적이었다.

구체적인 검증 조건은 [§10 테스트 시나리오](#10-테스트-시나리오와-완료-조건)에 모아둔다. 배포 시에는 API 명세·WebSocket 계약·DB 스키마의 변경 사항과 실행한 테스트 결과를 함께 확인한다.

---

## 10. 테스트 시나리오와 완료 조건

### 10.1 엔티티·DB

- [ ] MATCH 방에 matchRequest만 있고 recruitment는 없음. RECRUITMENT는 반대. 잘못된 조합은 저장 불가.
- [ ] MATCH 동일 요청 중복 생성 시 방 하나, 멤버 두 명만 생성.
- [ ] RECRUITMENT 동일 게시글에 방 두 개 생성 불가.
- [ ] `ChatRoomMember(room,user)` 중복 불가.

### 10.2 기능·비즈니스

- [ ] 상호 HEART 시 MATCH 대화 생성, 두 명에게만 접근 허용.
- [ ] 사용자가 MATCH 최종 확정해도 같은 사용자의 RECRUITMENT 방은 종료되지 않음.
- [ ] 게시글 생성 → 채팅방 1개, HOST 멤버 1명, 지정한 `closeAt`.
- [ ] 참여 성공 → 참가 기록/인원/멤버 수 동기화. 참여 실패 → 셋 모두 롤백.
- [ ] 새 참여자의 unread=0, 가입 전 메시지 조회는 가능.
- [ ] 탈퇴/강퇴 → 채팅 READ/SEND/새 이벤트 수신 모두 거부. 재참여는 기존 게시판 정책대로 거부.
- [ ] 모집 CLOSED/정원 초과/재개는 채팅방 자동 CLOSE를 유발하지 않음.
- [ ] 취소는 채팅 즉시 `CLOSED`. 활동 시작 +72시간이 되면 목록은 `CLOSED`를 반환하고 전송을 거절한다. 이후 만료 배치가 DB 상태를 `CLOSED`로 갱신한다.
- [ ] 1:1 방의 차단 관계는 양쪽 전송을 막는다. 모집방은 전송을 유지하고 차단한 사용자에게만 안내 여부를 반환한다.
- [ ] CLOSED 방은 메시지 조회 가능, 전송 불가.

### 10.3 읽음과 카운트

- [ ] A/B/C 단체방: A 송신, B만 읽음 → B unread=0, C unread=1.
- [ ] 자신이 보낸 메시지는 자신의 unread에 포함되지 않음.
- [ ] 동일 READ 두 번 호출 → unread 음수/중복 차감 없음.
- [ ] READ 150 이후 READ 140 도착 → 커서는 150 유지.
- [ ] 다른 방의 messageId로 READ 요청 → 거부.
- [ ] 메시지를 실제로 읽지 않았는데 서버의 최신 메시지만 기준으로 무조건 읽음 처리되는 일이 없음.
- [ ] totalUnreadCount == 현재 멤버인 모든 방별 unreadCount의 합.
- [ ] 기존 MATCH의 read/READ 이벤트/목록 정렬/메시지 페이징 회귀 없음.

### 10.4 WebSocket 권한·레이스

- [ ] ACTIVE USER 유효 멤버가 정상 SEND/수신 가능.
- [ ] 미참여자·탈퇴자·강퇴자의 해당 방 송신 거부. ADMIN·BANNED·만료 또는 폐기 세션의 구독과 송신 거부.
- [ ] 다른 사람의 개인 목적지 SUBSCRIBE 불가.
- [ ] 클라이언트가 `/topic/...`, `/queue/...` 등에 직접 SEND 발행 불가(기존 보호 유지).
- [x] **구독한 채로 강퇴 후** 이미 열려 있던 두 연결에서 해당 방의 MESSAGE·READ·개인 알림을 받지 못함. [강퇴 WebSocket 통합 테스트](../src/test/java/com/irummate/StompSecurityIntegrationTest.java)
- [ ] 메시지 DB 트랜잭션 롤백 시 MESSAGE 이벤트를 먼저 전송하지 않음.
- [ ] 동시 강퇴/메시지 송신 시 보안 정책을 일관되게 만족하고 중복 발행·DB 불일치 없음.
- [ ] 보낸 사용자 본인의 두 번째 기기에서도 MESSAGE 동기화됨(개인 unread는 증가하지 않음).

### 10.5 성능·운영

- [ ] 다수 방 목록 조회에서 방마다 무제한 COUNT/마지막 메시지 조회를 반복하지 않음.
- [ ] 다중 참여자 알림의 DB 쿼리 수를 측정하고 소규모 모집 방에서 허용 가능한지 평가.
- [ ] 모집 상태 배치가 지연돼도 목록과 전송이 같은 마감 시각을 적용한다.
- [ ] 관리자 모니터링의 채팅 통계가 MATCH 전용인지 전체 채팅인지 지표 범위와 쿼리를 확인함.
- [ ] `./gradlew clean test` 등 프로젝트 테스트 명령 실행·결과 보고.

---

## 11. 주요 위험과 방지책

| 위험 | 방지책 |
|---|---|
| 멤버 기반 조회로 변경하자 모든 모집방도 매칭 확정 때 종료됨 | MATCH 전용 종료 서비스/쿼리 및 회귀 테스트 |
| 강퇴 후 기존 Topic 구독 수신 지속 | 송신 시 현재 수신자만 대상으로 하는 개인 라우팅 **또는** 서버 강제 구독 무효화 검증 |
| 목록은 열려 있지만 전송 시 마감으로 거절됨 | 목록 응답과 전송에서 같은 `closeAt` 판정 사용 |
| 게시판만 생성되고 채팅방 생성 실패 | 모집글·참가자·채팅방·멤버 같은 DB 트랜잭션 |
| READ 요청 순서 역전/중복으로 unread 꼬임 | 단조 증가 조건부 UPDATE, unread 직접 차감 금지 |
| 매칭 프론트가 `isRead`, `partnerId`, Topic 주소를 가정 | DTO/WS 계약 사전 확인, 필요 시 호환 배포 계획 |
| 멤버/메시지 조회 N+1 | 인덱스 + 배치 GROUP BY 조회 + 쿼리수 테스트 |
| USER 역할 검증 없이 관리자 접속 | REST/CONNECT/SUBSCRIBE/SEND 모두 ACTIVE+USER 검증 |

---

## 12. 연동과 운영에서 확인할 사항

- 앱이 `lastReadMessageId`를 보내고, 방 유형별 목록 필드와 `isRead`를 계약에 맞게 사용하도록 확인한다. [앱 연동과 실기기 확인](chat-push-app-integration.md)
- 종료된 방은 현재 멤버의 목록과 전체 미읽음에 포함하는 것이 기본 정책이다. 앱에서 의도한 노출 방식과 일치하는지 확인한다.
