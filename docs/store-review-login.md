# App Store 심사 로그인

## 앱 연동

`POST /api/auth/review/login`에 JSON으로 `email`과 `password`를 보냅니다. 계정은 `irummate.review.a@irummate.com`, `irummate.review.b@irummate.com`, `irummate.review.c@irummate.com`이며 서버는 도메인 없는 아이디도 받습니다.

응답은 기존 로그인과 같은 `data.status: LOGIN_SUCCESS`, 액세스 토큰 및 HttpOnly `refreshToken` 쿠키입니다. 앱에서 기존 로그인 완료 처리를 호출하고 채팅 목록을 열면 계정 전용 샘플 방이 있습니다. 별칭으로 메일이나 문자를 발송할 필요가 없습니다.

## 운영 준비

1. 세 계정에 서로 다른 무작위 비밀번호를 만들어 팀 비밀번호 관리자에 저장합니다. 서버에는 BCrypt 비용 12의 해시만 설정합니다. 예를 들어 Ubuntu의 `htpasswd -nBC 12 irummate.review.a`에서 비밀번호를 프롬프트로 입력하고, 출력의 콜론 뒤 해시를 사용합니다. B와 C도 각각 반복합니다.
2. 배포에 사용하는 `.env.prod`에 `REVIEW_LOGIN_A_HASH`, `REVIEW_LOGIN_B_HASH`, `REVIEW_LOGIN_C_HASH`를 설정합니다. Docker Compose가 해시의 달러 기호를 그대로 읽도록 `REVIEW_LOGIN_A_HASH='<BCrypt 해시>'`처럼 작은따옴표로 감쌉니다. 비워 둔 계정은 로그인할 수 없습니다.
3. 백엔드를 배포한 뒤 테이블 소유자 또는 해당 DDL 및 DML 권한이 있는 연결로 `psql -f scripts/seed-store-review.sql`을 실행합니다. 계정별 연령 확인과 필수·기능 동의, 기본정보, 현 학기 기숙사 인증 승인, 완료된 설문, 가상 상대와의 확정 매칭 및 샘플 채팅방을 한 트랜잭션으로 준비합니다. 인증 이미지와 실제 학생 정보는 사용하지 않습니다. 기존 샘플 행과 채팅 내역은 재실행해도 보존됩니다. 탈퇴한 계정의 별칭은 재실행 시 새 계정으로 만들어질 수 있으므로 탈퇴 테스트 이후에는 의도적으로 다시 준비할 때만 실행합니다.
4. C로 제출용 TestFlight 빌드에서 로그인, 매칭 결과, 샘플 방 메시지 읽기·전송을 확인합니다. A는 App Store Connect 심사에 제출하고 B는 예비로 남겨 둡니다. 학기가 바뀌면 심사 계정의 현재 학기 승인과 설문 상태를 다시 확인합니다.

로그인 설정은 새 세션 발급에 적용됩니다. 이미 발급된 세션을 종료할 때는 기존 로그아웃 및 세션 무효화 정책을 사용합니다.

## Google Play 심사 계정

Android 빌드도 같은 `POST /api/auth/review/login`을 사용합니다.
`irummate.review.google.a@irummate.com`은 제출용, `irummate.review.google.b@irummate.com`은 채팅 상대, `irummate.review.google.c@irummate.com`은 팀 검증용입니다.

각 계정의 별도 비밀번호를 BCrypt 비용 12로 해시하고, 기존 설정에 `REVIEW_LOGIN_GOOGLE_A_HASH`, `REVIEW_LOGIN_GOOGLE_B_HASH`, `REVIEW_LOGIN_GOOGLE_C_HASH`를 각각 추가합니다. 작은따옴표로 해시를 감싼 다음 백엔드를 배포합니다.

`scripts/seed-google-play-review.sql`을 운영 DB의 psql에서 실행하면 각 계정에 매칭 카드 3개와 기존 채팅 체험용 방을 준비합니다. 공개 모집글 예시 3개를 추가하고 구글 A와 B를 `[구글 심사 예시] 주말 보드게임 모임` 단체 채팅방에 참여시킵니다. 애플 심사 계정의 매칭, 채팅, 모집 참여 데이터는 공유하지 않습니다. 두 심사 그룹의 공개 모집글은 같은 피드에서 조회됩니다.

Play Console에 Google A와 B의 로그인 정보 및 공용 채팅방 경로를 적기 전에 실제 제출 Android 빌드에서 C 로그인과 A·B 양방향 메시지를 확인합니다.
