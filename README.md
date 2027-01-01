# irummate (이룸매이트)

> 설문 기반 라이프스타일 유사도 매칭으로 기숙사 룸메이트를 찾아주는 서비스

irummate는 학생들이 생활 습관 설문에 응답하면, 응답을 벡터로 변환해 가장 잘 맞는 룸메이트 후보를 추천하는 서비스입니다. 기숙사 인증을 통과한 재학생만 참여할 수 있어 신뢰할 수 있는 매칭 환경을 제공합니다.

본 저장소는 **백엔드 서버**입니다.

---

## 목차

- [주요 기능](#주요-기능)
- [기술 스택](#기술-스택)
- [시스템 아키텍처](#시스템-아키텍처)
- [매칭 알고리즘](#매칭-알고리즘)
- [인증 및 인가 구조](#인증-및-인가-구조)
- [프로젝트 구조](#프로젝트-구조)
- [시작하기](#시작하기)
- [API 개요](#api-개요)
- [배포](#배포)

---

## 주요 기능

| 기능 | 설명 |
| --- | --- |
| 소셜 인증과 회원가입 | 카카오·Apple 인증 후 기존 회원은 로그인하고 신규 사용자는 필수 동의를 거쳐 가입 |
| 기숙사 인증 | S3 presigned URL로 인증 사진을 업로드하고 관리자가 승인·반려 |
| 생활 습관 설문 | 9개 문항 응답을 정규화된 9차원 라이프스타일 벡터로 변환 |
| 룸메이트 매칭 | pgvector 기반 유사도 검색으로 후보 3명 추천, 하루 1회 제한 |
| 상호 수락 및 채팅 | 양측이 수락하면 채팅방이 개설되고 WebSocket으로 실시간 대화 |
| 관리자 기능 | 인증 심사, 회원 조회 및 정지, 매칭 기간 설정 |

---

## 기술 스택

**언어 및 프레임워크**

- Java 21
- Spring Boot 4.1.2
- Spring Security, Spring Data JPA, Spring WebSocket(STOMP)
- Spring AOP, Bean Validation

**데이터베이스**

- PostgreSQL + [pgvector](https://github.com/pgvector/pgvector) (벡터 유사도 검색)
- Hibernate Vector

**인증 및 보안**

- 카카오 OAuth 2.0
- JWT (jjwt)
- Hashids (외부 노출용 ID 난독화)

**인프라**

- AWS EC2, RDS(PostgreSQL), S3
- Docker, Docker Compose, Nginx
- GitHub Actions + GHCR + AWS SSM

**문서화**

- SpringDoc OpenAPI (Swagger UI)

---

## 시스템 아키텍처

```
                  ┌──────────────┐     ┌──────────────────┐     ┌──────────┐
                  │ GitHub main  │ ──▶ │  GitHub Actions  │ ──▶ │   GHCR   │
                  └──────────────┘     └──────────────────┘     └────┬─────┘
                                                                     │
                                                    SSM 배포 · 이미지 pull
                                                                     │
   ┌──────────┐    ╔═══════════════ AWS Cloud (ap-northeast-2) ══════╪═════════╗
   │          │    ║  ┌────────────── VPC ─────────────────────────┐ │         ║
   │  사용자   │ ──▶║  │  ┌─── EC2 (t3.medium) ───────┐            │ ▼         ║
   │  앱 · 웹  │    ║  │  │  ┌─────────────────────┐  │   ┌──────────────────┐ ║
   │          │    ║  │  │  │ Nginx (프록시·TLS)   │  │   │  RDS PostgreSQL  │ ║
   └──────────┘    ║  │  │  └──────────┬──────────┘  │   │ pgvector·t4g.small│ ║
                   ║  │  │  ┌──────────▼──────────┐  │   └──────────────────┘ ║
                   ║  │  │  │ Spring Boot (Docker)│──┼──▶          ▲          ║
                   ║  │  │  └──────────┬──────────┘  │             │          ║
                   ║  │  └─────────────┼─────────────┘             │          ║
                   ║  └────────────────┼───────────────────────────┼──────────┘
                   ║      ┌────────────▼────────────┐                          ║
                   ║      │  S3 (기숙사 인증 사진)    │                          ║
                   ║      └─────────────────────────┘                          ║
                   ╚═══════════════════════════════════════════════════════════╝
```

- EC2 단일 인스턴스에서 Nginx와 Spring Boot 컨테이너가 Docker Compose로 실행됩니다.
- 애플리케이션 포트(8080)는 `127.0.0.1`에만 바인딩되어 외부에서 직접 접근할 수 없습니다.
- 배포는 SSH가 아닌 **AWS SSM Run Command**로 이루어져 22번 포트를 열지 않습니다.
- S3는 VPC 밖의 리전 단위 서비스로, presigned URL을 통해 클라이언트가 직접 업로드합니다.

---

## 매칭 알고리즘

### 1. 설문 응답을 벡터로 변환

사용자가 9개 문항(취침 시간, 코골이, 잠꼬대, 정리 습관, 실내 취식, 온도 선호, 샤워 빈도, 스피커 사용, 통화 습관)에 응답하면, 각 값을 `[0, 1]` 구간으로 정규화하여 9차원 벡터로 저장합니다. 변환은 엔티티 저장 시점에 자동으로 수행됩니다.

```
answers (jsonb) ──▶ normalize ──▶ lifestyle_vector (vector(9))
```

### 2. 후보 검색

매칭 요청이 들어오면 다음 순서로 후보를 확보합니다.

1. **기존 추천 재활용** — 이미 발급했지만 아직 응답하지 않은 후보를 우선 조회
2. **신규 추천** — 부족한 인원만큼 pgvector 유사도 검색으로 보충

신규 추천 쿼리는 동일 성별, 설문 완료, 미매칭 상태의 사용자 중 이미 매칭 이력이 있는 상대를 제외한 뒤, L2 거리(`<->`) 기준으로 가장 가까운 3명을 선택합니다. 흡연 여부가 일치하는 후보를 우선 검색하고, 인원이 부족하면 흡연 조건을 완화해 재검색합니다.

### 3. 매칭 요청 생성 및 확정

선택된 후보에 대해 `match_requests` 레코드를 생성하며, 이때 계산된 **매칭률을 컬럼에 스냅샷으로 저장**합니다. 양측이 모두 수락하면 채팅방이 개설되고 연락처가 공개됩니다.

> **참고:** 설문 수정은 매칭 시작일 이전까지만 허용됩니다. 매칭 시작 이후에는 이미 발급된 매칭률과 실제 벡터가 어긋나지 않도록 수정이 제한됩니다.

### 4. 리롤 제한

`rerolled_at` 컬럼을 통해 하루 1회만 새로운 추천을 받을 수 있도록 제한합니다.

---

## 인증 및 인가 구조

요청은 두 단계로 검증됩니다.

**1단계 — Spring Security 필터 체인**

`JwtAuthenticationFilter`가 `UsernamePasswordAuthenticationFilter` 앞에서 동작하며, Bearer 토큰을 검증하고 `userId`를 SecurityContext에 저장합니다. 세션을 사용하지 않는 stateless 구성입니다.

**2단계 — AOP 기반 메서드 단위 가드**

`ValidationAspect`가 아래 어노테이션을 감지해 비즈니스 조건을 사전 검증합니다.

| 어노테이션 | 검증 내용 |
| --- | --- |
| `@RequiresAuth(roles = ...)` | 계정 상태 및 권한(GUEST / USER / ADMIN) 확인 |
| `@RequiresCertification` | 기숙사 인증 완료(ACTIVE) 여부 확인 |
| `@RequiresSurvey` | 설문 작성 완료 여부 확인 |
| `@RequiresMatchDate` | 현재 날짜가 매칭 기간 내인지 확인 |

이 구조 덕분에 컨트롤러 메서드에 어노테이션을 선언하는 것만으로 접근 조건을 조합할 수 있습니다.

---

## 프로젝트 구조

도메인 중심(Domain-Driven) 패키지 구조를 따릅니다.

```
src/main/java/com/irummate/
├── domain/
│   ├── auth/            # 카카오·Apple 인증, 회원가입, 토큰 발급 및 재발급
│   ├── user/            # 회원 프로필, 상세 정보, 탈퇴
│   ├── certification/   # 기숙사 인증 제출 및 조회
│   ├── survey/          # 설문 등록·조회·수정, 벡터 변환
│   ├── matching/        # 매칭 알고리즘, 매칭 요청, 매칭 기간 설정
│   ├── chat/            # 채팅방, 메시지, WebSocket
│   └── admin/           # 인증 심사, 회원 관리
│       └── (각 도메인) controller / service / repository / entity / dto / util
└── global/
    ├── aop/             # 권한·상태 검증 어노테이션 및 Aspect
    ├── jwt/             # 토큰 생성·검증 필터
    ├── s3/              # presigned URL 발급, 객체 삭제
    ├── config/          # Security, WebSocket, Swagger 설정
    ├── exception/       # 공통 예외 및 전역 핸들러
    ├── response/        # 표준 응답 포맷
    └── util/            # Hashids 등 공통 유틸
```

---

## 시작하기

### 사전 요구사항

- JDK 21
- Docker / Docker Compose
- PostgreSQL 16+ (pgvector 확장 필요)

### 1. 저장소 클론

```bash
git clone https://github.com/ALOC-dev/6th-project-irummate-server-2026.git
cd 6th-project-irummate-server-2026
```

### 2. 환경 변수 설정

환경별 예시 파일을 서버 프로젝트 루트에 복사하고 빈 필수값을 채웁니다. 실제 설정 파일과 Firebase 인증 파일은 Git에 올리지 않습니다.

| 환경 | 예시 파일 | 실제 파일 | PostgreSQL | Firebase 인증 파일 |
| --- | --- | --- | --- | --- |
| 로컬 | `.env.example` | `.env` | 호스트의 `127.0.0.1:5432` | `./secrets/firebase.json` |
| 테스트 EC2 | `.env.test.example` | `.env.test` | Compose 내부 `postgres:5432` | `./secrets/firebase.json` |
| 운영 EC2 | `.env.prod.example` | `.env.prod` | 외부 DB의 JDBC URL | `./secrets-prod/firebase.json` |

- 서버용 Compose는 DB 계정, S3 버킷, 카카오 설정, JWT 키, HashIds 솔트, OpenAI 키가 비면 실행 전에 중단합니다. 운영에서는 `DB_URL`도 필수입니다. 테스트 DB 주소는 Compose가 지정합니다.
- 환경별로 S3 버킷, 인증 키, Firebase 프로젝트를 구분합니다. AWS 자격 증명은 EC2 인스턴스 프로파일 또는 로컬 AWS CLI 설정을 사용합니다.
- `APP_ALLOWED_ORIGINS`는 HTTP API, 채팅 WebSocket, 토큰 갱신·로그아웃에 공통으로 적용하는 Origin 목록입니다. 쉼표로 구분합니다. 운영 Compose의 기본 목록은 운영 웹과 Capacitor Origin을 허용하고, 테스트 Compose의 기본 목록은 테스트 웹, 로컬 개발 웹, Capacitor Origin을 허용합니다. 다른 Origin이 필요한 경우 해당 서버의 환경 파일에서 목록 전체를 지정합니다.
- `NOTICE_INGEST_KEY`가 비어 있으면 외부 공지 수집이 비활성화됩니다. 푸시는 기본적으로 꺼져 있으며 활성화할 때만 해당 환경의 인증 파일이 필요합니다.
- 모델과 달력 추출 옵션은 생략하면 `application.properties`의 기본값을 사용합니다. 액세스 토큰의 기본 만료 시간은 15분이며 기존 환경 파일에 명시한 값이 우선합니다.

### 3. 데이터베이스 준비

로컬과 테스트의 PostgreSQL은 빈 볼륨으로 처음 시작할 때 `init.sql`을 실행합니다. 기존 볼륨 또는 외부 PostgreSQL에서는 대상 DB에 `vector` 확장이 활성화되어 있는지 확인합니다.

```sql
CREATE EXTENSION IF NOT EXISTS vector;
```

현재 Hibernate 설정은 `ddl-auto=update`입니다. 운영 DB의 스키마와 제약 조건은 배포 전에 별도로 확인합니다.

채팅 재전송과 FAQ 하루 한도 기능을 배포하기 전에 기존 DB에 `migration-launch-faq-chat.sql`을 적용합니다.

설문·매칭 기간 API(`GET /api/matching/config`, `PATCH /api/admin/match/config`)는 기존 필드(`surveyStartDate`, `matchStartDate`, `matchEndDate`)에 한국 시간 기준 `YYYY-MM-DDTHH:mm` 값을 사용합니다. 시작 시각은 포함하며 종료 시각은 제외합니다. 기존 DATE 스키마가 있는 DB에서는 새 버전을 시작하기 전에 `migration-matching-config-datetime.sql`을 적용하여 이전 종료일을 다음 날 자정으로 보존합니다. 신규 DB에서는 실행할 필요가 없습니다. 변경 전 이미지로 롤백할 경우 분 단위 기간을 그대로 처리할 수 없으므로 DB와 API 호환성을 별도로 확인합니다.

### 4. 실행

로컬에서는 DB만 Docker로 실행합니다. DB 이름은 `DB_USERNAME`과 같아야 합니다.

```bash
docker compose --env-file .env -f docker-compose.yml up -d
./gradlew bootRun
```

서버용 Compose 두 파일은 같은 디렉터리의 `docker-compose.common.yml`을 참조합니다. 각 EC2에는 해당 환경의 설정과 도메인 인증서를 준비합니다. `config --quiet`으로 설정값을 출력하지 않고 구성을 검사할 수 있습니다.

```bash
# 테스트 EC2
docker compose --env-file .env.test -f docker-compose.test.yml config --quiet
docker compose --env-file .env.test -f docker-compose.test.yml pull app
docker compose --env-file .env.test -f docker-compose.test.yml up -d

# 운영 EC2
docker compose --env-file .env.prod -f docker-compose.prod.yml config --quiet
docker compose --env-file .env.prod -f docker-compose.prod.yml pull app
docker compose --env-file .env.prod -f docker-compose.prod.yml up -d
```

위 pull 명령은 최초 수동 준비용입니다. 배포 후에는 아래 자동 배포 절차를 사용합니다. 운영 배포 스크립트는 `--env-file .env.prod`를 사용합니다. 서버는 GHCR 이미지를 가져옵니다. 로컬에서 이미지만 빌드하려면 BuildKit으로 `docker build -t irummate:local .`을 실행합니다.

### 5. 서버 상태와 장애 확인

EC2의 SSM 터미널에서 환경에 맞는 앱 컨테이너 이름을 지정합니다. 점검 요청은 EC2의 루프백으로만 보냅니다. 두 서버의 Nginx는 외부 `/actuator` 요청에 404를 반환합니다.

```bash
app=irummate-test-app  # 운영 EC2에서는 app=irummate-app

# 현재 상태, 재시작 횟수, 직전 종료 코드와 메모리 부족에 의한 강제 종료 여부
docker inspect --format 'status={{.State.Status}} health={{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}} restarts={{.RestartCount}} exit={{.State.ExitCode}} oom={{.State.OOMKilled}}' "$app"

# 앱 생존 상태와 DB를 포함한 요청 준비 상태를 각각 확인
curl -sS --max-time 8 -w '\nHTTP %{http_code}\n' http://127.0.0.1:8080/actuator/health/liveness
curl -sS --max-time 8 -w '\nHTTP %{http_code}\n' http://127.0.0.1:8080/actuator/health/readiness

# 최근 Docker 검사 결과와 앱 로그를 시간순으로 대조
docker inspect --format '{{if .State.Health}}{{range .State.Health.Log}}{{println .End .ExitCode .Output}}{{end}}{{end}}' "$app"
docker logs --timestamps --since 15m --tail 200 "$app" 2>&1
docker stats --no-stream "$app"
```

| 결과 | 확인할 사항 |
| --- | --- |
| 두 요청 모두 200, `UP` | 앱이 요청을 받을 준비가 됐고 DB 연결 검사도 통과했습니다. 외부 도메인과 Firebase, OpenAI, S3는 별도로 확인합니다. |
| 생존 200, 준비 503 | 초기화 중이거나 DB 연결에 문제가 있을 수 있습니다. 앱 시작 로그, DB 연결 오류, 커넥션 풀 대기 시간을 확인합니다. |
| 두 요청 모두 연결 실패 또는 시간 초과 | 컨테이너 실행 상태, 시작 중 예외, 메모리 사용량과 포트 바인딩을 확인합니다. |
| 내부 요청에서 401, 403, 404 | 배포한 이미지 버전, 보안 설정과 Actuator 경로를 확인합니다. |
| 반복 재시작 또는 `oom=true` | 종료 코드와 앱·호스트 로그를 함께 확인합니다. 137만으로 메모리 부족을 단정할 수 없습니다. |

Docker 이미지는 준비 상태를 15초 간격으로 검사하는 자체 헬스체크를 포함합니다. 시작 유예 시간은 90초이며 이때도 검사에 성공하면 바로 정상 상태가 됩니다. 유예 이후 3회 연속 실패하면 `unhealthy`로 표시합니다. Docker의 상태 이력에는 최근 검사만 남고, 앱 로그는 파일당 10MB씩 최대 3개로 순환합니다. 컨테이너를 교체하기 전에 필요한 기록을 확인합니다.

`unhealthy` 표시만으로 컨테이너를 재시작하거나 이전 이미지로 되돌리지는 않습니다. JVM 힙이 고갈되면 프로세스를 종료하며, 컨테이너 종료 시에는 기존 `unless-stopped` 정책을 따릅니다. 앱 메모리 상한은 `APP_MEMORY_LIMIT`으로 조절합니다. 테스트 기본값은 1GiB(최대 힙 50%), 운영은 1536MiB(최대 힙 65%)입니다. 호스트와 다른 컨테이너에 필요한 메모리를 남기고 실제 부하에 맞춰 조절합니다.

### 6. API 문서 확인

애플리케이션 실행 후 Swagger UI에서 전체 API를 확인할 수 있습니다.

```
http://localhost:8080/swagger-ui/index.html
```

### 테스트

Docker 엔진을 실행한 상태에서 전체 테스트를 실행합니다.

```bash
./gradlew test
```

통합 테스트는 Testcontainers로 `pgvector/pgvector:pg17`을 시작하고 pgvector 확장을 설치합니다.
테스트 전용 DB에 스키마를 생성하며, 로컬 `.env`와 외부 S3는 사용하지 않습니다.
최초 실행 시 컨테이너 이미지 다운로드가 필요합니다. Docker를 사용할 수 없으면 통합 테스트가 실패합니다.
JSONB·9차원 벡터 저장/조회, 추천 정렬과 필터, Jackson 3 응답, 기존 JWT·Hashids 동작을 검증합니다.

---

## API 개요

모든 응답은 `GlobalApiResponse` 포맷으로 통일되어 있으며, 예외는 `GlobalExceptionController`에서 일괄 처리됩니다.

### 인증 `/api/auth`

| 메서드 | 경로 | 설명 |
| --- | --- | --- |
| GET | `/kakao/callback` | 카카오 인가 코드로 로그인하거나 임시 가입 토큰 발급 |
| GET | `/apple/nonce` | Apple 인증용 일회용 nonce 발급 |
| POST | `/apple/login` | Apple 인증 후 로그인하거나 임시 가입 토큰 발급 |
| POST | `/signup` | 가입 토큰·연령 확인·필수 동의를 검증하고 가입 및 로그인 |
| POST | `/signup/cancel` | 가입 취소 및 임시 토큰 무효화 |
| POST | `/refresh` | 액세스 토큰 재발급 |
| POST | `/logout` | 로그아웃 |
| GET | `/status` | 로그인 상태 조회 |

#### 소셜 인증 및 가입 순서

기존 동의 v2.0 스키마가 적용된 DB에 [migration-pending-signups.sql](migration-pending-signups.sql)을 먼저 실행합니다.
앱은 카카오 콜백에 `code`, Apple 로그인에 `identityToken`, `authorizationCode`, `nonce`를 전달하고 응답의 `data.status`로 분기합니다.

- `LOGIN_SUCCESS`이면 기존 로그인 응답의 액세스 토큰과 HttpOnly 갱신 쿠키를 사용합니다. `GET /api/auth/status`의 `data.user.onboardingStage`가 `AGE_CONFIRMATION`인 기존 회원만 `PUT /api/users/me/age-confirmation`에 `{"ageConfirmed":true,"ageDocumentVersion":"1.0"}`을 제출합니다. 204 응답 후 같은 액세스 토큰으로 상태를 다시 조회합니다.
- `SIGNUP_REQUIRED`이면 서버는 사용자나 로그인 세션을 만들지 않습니다. 응답의 `signupToken`은 600초 동안 유효합니다. 앱은 메모리에만 보관하고 가입·취소 요청 본문에만 사용합니다. 같은 계정으로 다시 인증하면 가장 최근 토큰만 유효합니다.

신규 사용자가 연령을 확인하고 필수 항목에 동의하면 `POST /api/auth/signup`에 다음 본문을 전송합니다.

```json
{
  "signupToken": "<소셜 인증 응답의 signupToken>",
  "ageConfirmed": true,
  "ageDocumentVersion": "1.0",
  "termsOfService": { "agreed": true, "documentVersion": "2.0" },
  "profileCollection": { "agreed": true, "documentVersion": "2.0" }
}
```

성공 시 `LOGIN_SUCCESS`와 `isNewUser=true`를 반환합니다. 기본정보 입력부터 이어가며 필수 동의를 다시 제출하지 않습니다.
만료·취소·재사용한 토큰은 400 `INVALID_SIGNUP_TOKEN`으로 거절하므로 소셜 인증부터 다시 시작합니다.
403 `AGE_CONFIRMATION_REQUIRED`, `TERMS_CONSENT_REQUIRED`, `PROFILE_CONSENT_REQUIRED`는 해당 확인이 필요한 경우입니다. 409 `CONSENT_VERSION_CONFLICT`이면 최신 문서를 다시 보여 줍니다.

가입을 취소할 때는 `POST /api/auth/signup/cancel`에 `{"signupToken":"<가입 토큰>"}`을 보내면 204를 반환합니다.
취소한 토큰은 즉시 무효화됩니다. 매분 만료된 임시 가입을 정리하고 Apple 연결 해제가 실패하면 이메일과 가입 토큰 해시를 지운 뒤 5분 후 재시도합니다.
가입이 끝난 뒤 기본정보 입력을 마치지 않은 계정에는 기존 7일 정리 정책을 적용합니다.

### 회원 `/api/users`

| 메서드 | 경로 | 설명 |
| --- | --- | --- |
| GET | `/me` | 내 프로필 조회 |
| PATCH | `/me` | 프로필 수정 |
| PUT | `/me/age-confirmation` | 기존 회원의 만 14세 이상 확인. 같은 버전으로 재요청해도 확인 시각 유지 |
| POST | `/details` | 상세 정보 등록 |
| PATCH | `/details` | 상세 정보 수정 |
| DELETE | `/me` | 회원 탈퇴 |

회원이 탈퇴하면 작성한 채팅 메시지 본문을 `탈퇴한 사용자의 메시지입니다.`로 바꿉니다. 채팅방 이력과 다른 회원의 메시지는 유지합니다.

### 기숙사 인증 `/api/certifications`

| 메서드 | 경로 | 설명 |
| --- | --- | --- |
| GET | `/me` | 최근 인증 상태 조회 |
| POST | `/presigned-url` | 업로드용 presigned URL 발급 |
| POST | `/` | 인증 제출 |

### 설문 `/api/surveys`

| 메서드 | 경로 | 설명 |
| --- | --- | --- |
| POST | `/` | 설문 제출 |
| GET | `/me` | 내 설문 조회 |
| PATCH | `/me` | 설문 수정 (매칭 시작 전까지) |

### 매칭 `/api/matching`

| 메서드 | 경로 | 설명 |
| --- | --- | --- |
| GET | `/status` | 매칭 현황 조회 |
| POST | `/match` | 매칭 후보 추천 (하루 1회) |
| PATCH | `/requests` | 하트 전송 또는 거절 |
| PATCH | `/requests/confirm` | 매칭 확정 |
| GET | `/requests/{receiverId}/contact` | 매칭 기간 중 상호 확정된 정상 계정 간 연락처 조회 |

최종 확정 후 상대방이 탈퇴해도 확정 이력은 유지됩니다. 매칭 현황은 `withdrawn: true`, `name: "탈퇴한 사용자"`, `matchStatus: "FINAL_CONFIRMED"`를 반환하며, 개인정보 필드는 `null`, `preferredAnswers`는 빈 배열입니다. 연락처 조회는 매칭 기간 종료, 어느 한쪽의 차단, 제재 또는 탈퇴 시 제한됩니다.

### 채팅 `/api/chat`

| 메서드 | 경로 | 설명 |
| --- | --- | --- |
| GET | `/rooms` | 채팅방 목록 |
| GET | `/rooms/{roomId}/messages` | 메시지 목록 |
| PATCH | `/rooms/{roomId}/read` | `{"lastReadMessageId": 150}`으로 화면에서 확인한 마지막 메시지까지 읽음 처리 |
| GET | `/unread-count` | 안 읽은 메시지 수 |

실시간 메시지 전송은 WebSocket(STOMP)의 `/app/chat/send` 목적지를 사용합니다.

읽음 요청에는 같은 방에 속한 양수 메시지 ID가 필요합니다. 읽음 위치가 실제로 전진하면 `READ` 이벤트를 발행합니다. 클라이언트는 한 사용자에 대해 받은 `lastReadMessageId` 중 가장 큰 값을 적용합니다. 방 목록의 `type`은 `MATCH` 또는 `RECRUITMENT`입니다. `MATCH`는 기존 상대방 필드를 제공하고, `RECRUITMENT`는 `recruitment` 객체에 게시글 정보와 참가자 수를 제공합니다. 메시지의 `isRead`는 1:1 방에서 수신자의 읽음 위치로 계산되며 모집방에서는 `null`입니다.

| 구독 주소 | 수신 내용 |
| --- | --- |
| `/user/queue/chat-events` | `MATCH`·`RECRUITMENT` 방의 `MESSAGE`·`READ`·`NOTIFICATION` 이벤트와 발신 연결의 `SEND_ACK` |
| `/user/queue/chat-errors` | 전송을 요청한 연결에만 전달되는 오류. `errorCode`, `message`, 요청의 `roomId`와 `clientMessageId`를 반환하며, 요청에 없는 식별자는 생략합니다. |

각 개인 채널은 연결마다 한 번씩 구독합니다. `roomId`로 방을 구분하고 `type`에 따라 `MESSAGE`는 대화와 인앱 배너, `READ`는 읽음 표시, `NOTIFICATION`은 방별·전체 미읽음 수에 반영합니다. 모집글이 생성될 때 방과 작성자 멤버가 함께 생성되고, 참여·탈퇴·강퇴도 채팅 멤버 상태에 반영됩니다. 강퇴된 사용자의 해당 방 이벤트는 열린 연결에서도 차단됩니다. [채팅 앱 연동](docs/chat-app-integration.md)

### FAQ 챗봇 `/api/chatbot`

[FAQ 챗봇 프론트 연동 안내](docs/faq-chatbot-app-integration.md)

기본 FAQ는 서버가 시작할 때 적재하지 않습니다. 빈 FAQ 테이블을 초기화하려면 서버 기동 후 관리자 인증으로 `POST /api/admin/chatbot/faqs/seed`를 한 번 실행합니다. 이미 행이 있으면 `added: 0`을 반환하며 데이터를 보존합니다. 적재에는 OpenAI 임베딩 44건이 필요합니다. 실패 시 전체 행 저장을 건너뛰며, 요청 시간이 만료되면 관리자 FAQ 목록을 확인한 뒤 다시 실행합니다.

FAQ 질문의 기본 한도는 사용자당 하루 10건, 서비스 전체 하루 500건, 사용자당 분당 5건, 서버당 동시 4건, 요청 시간 15초입니다. 배포 예산과 환경에 맞춰 `FAQ_ASK_USER_DAILY_LIMIT`, `FAQ_ASK_SERVICE_DAILY_LIMIT`, `FAQ_ASK_USER_MINUTE_LIMIT`, `FAQ_ASK_MAX_CONCURRENT`, `FAQ_ASK_TIMEOUT`으로 조정합니다. 하루 사용량은 서울 시각 기준으로 PostgreSQL에 기록하며, 외부 호출을 위해 예약한 질문은 실패해도 집계합니다.

### 개인정보 동의 v2.0

기존 DB에는 서버 배포 전에 `migration-consent-v2.sql`을 적용합니다. 초기 설치에서 동의 테이블이 없으면 먼저 `migration-privacy-consents.sql`을 적용합니다. 동의 유형 CHECK는 과거 이력까지 포함해 12종을 허용합니다. 신규 동의는 `AI_CERT_TRAINING`, `USAGE_ANALYTICS`, `APPLE_LOGIN_TRANSFER`, `PUSH_TRANSFER`에 대해 거부합니다.

- 신규 사용자는 `POST /api/auth/signup`에서 연령 확인 및 필수 동의를 제출합니다. 소셜 인증 요청에서는 연령을 확인하지 않습니다.
- 기존 회원의 최초 동의 기록이 없는 경우에만 `POST /api/privacy/consents/onboarding`에 `termsOfService`, `profileCollection`을 각각 2.0으로 제출합니다. 기존 기록의 재동의는 `PUT /api/privacy/consents/{type}`을 사용합니다.
- `GET /api/privacy/consents/me`의 `consents`에서 항목별 `active`, `requirement`, `scopeRef`, `decisionId`를 확인합니다. 학기별 동의 변경은 `PUT /api/privacy/consents/{type}`에 `scopeRef`와 `expectedDecisionId`를 전달합니다. 최초 결정은 null, 이후 변경은 마지막 결정 ID를 사용합니다. 일반 동의는 `AGREE`, `WITHDRAW`, 최초 `DECLINE`을 구분합니다.
- `GET /api/privacy/consents/me?include=contact`의 `contactContexts`에서 본인 정보와 확정 상대 닉네임을 확인합니다. `PUT /api/privacy/consents/CONTACT_PROVISION`에 `pairRef`, `revision`, `expectedDecisionId`와 행위·버전을 보냅니다. 양측 동의와 인증이 유효할 때만 기존 연락처 조회가 가능합니다.
- `DELETE /api/surveys/me?target=ALL`은 설문 전체, `target=INTRODUCTION`은 자기소개만 삭제합니다. 동의 자체를 철회하려면 해당 유형에 `WITHDRAW`를 제출합니다.

### 관리자 `/api/admin`

| 메서드 | 경로 | 설명 |
| --- | --- | --- |
| GET | `/certifications` | 인증 목록 조회 (페이지당 15건) |
| GET | `/certifications/{id}` | 인증 상세 조회 (이미지 URL 포함) |
| PATCH | `/certifications/{id}/approve` | 인증 승인 |
| PATCH | `/certifications/{id}/reject` | 인증 반려 |
| GET | `/users` | 회원 목록 조회 |
| GET | `/users/{userId}` | 회원 상세 조회 |
| PATCH | `/users/{userId}/ban` | 관리자가 해제할 때까지 회원 정지. `reason`은 필수이며 `expiresAt`은 생략하거나 `null`이어야 함 |
| PATCH | `/users/{userId}/unban` | 정지 해제 |
| PATCH | `/recruitments/{recruitmentId}/hide` | 관리자 개별 모집글 숨김. 본문 없이 모집글 공개 UUID를 전달하며 성공 시 204 |
| GET | `/match/config` | 매칭 기간 조회 |
| PATCH | `/match/config` | 매칭 기간 설정 |

### 공동구매 필터와 관리자 숨김

- 모집글 작성·수정 시 제목과 장소에 기존 공통 금칙어를 적용하고, `GROUP_BUY`에만 [거래 금칙어](src/main/resources/moderation/banned-trade-words.txt)를 추가로 검사합니다. 수정 시 저장된 카테고리를 사용합니다. 금칙어에 해당하면 `400 INAPPROPRIATE_CONTENT`로 거절합니다.
- 거래 금칙어는 한 줄에 한 표현을 적습니다. 공백·기호 및 대소문자 차이를 무시하고 부분 일치로 검사하므로 단어를 추가할 때 정상적인 물품명도 확인합니다. 목록은 서버 시작 시 읽습니다.
- `PATCH /api/admin/recruitments/{recruitmentId}/hide`는 모든 모집 카테고리에 적용됩니다. 비로그인은 401, 일반 회원은 403, 존재하지 않는 글은 404입니다. 이미 숨겨진 글은 기존 사유를 유지하고 204를 반환합니다.
- 숨김 시 공개 상태를 `HIDDEN`, 사유를 `ADMIN_ACTION`으로 기록합니다. 공개 목록과 북마크에서 제외하고 기존 정책에 따라 작성자만 원문을 조회할 수 있습니다. 참여 이력과 대화 기록은 유지하고 연결된 채팅방의 새 전송을 막습니다. 다른 참여자의 이력, 채팅방 목록 및 저장된 알림·푸시에서 해당 글의 제목을 가립니다.
- 글을 숨겨도 활동 상태, 작성자의 다른 글, 계정 상태, 신고 처리 상태는 바뀌지 않습니다.

---

## 배포

`test` 브랜치 병합은 테스트 서버, `main` 브랜치 병합은 운영 서버에 자동 배포합니다. 각 환경에 대한 수동 실행도 해당 브랜치에서만 허용합니다.

| 환경 | 이미지 태그 (GHCR) | EC2의 정상 이미지 | EC2의 이전 정상 이미지 |
| --- | --- | --- | --- |
| test | `test-<commit SHA>` | `test-current` | `test-backup` |
| main | `prod-<commit SHA>` | `prod-current` | `prod-backup` |

`test`와 `latest`는 기존 이미지 조회용 태그로 유지합니다. 자동 배포는 커밋 SHA가 붙은 태그만 가져옵니다. 실패한 배포를 되돌리면 EC2의 로컬 태그도 이전 이미지로 복구됩니다. GHCR의 가변 태그는 최신 빌드를 가리키므로 수동 복구 시 사용하지 않습니다.

### 배포 순서

1. 배포 스크립트 테스트 후 Docker 이미지를 빌드하여 GHCR에 업로드합니다.
2. OIDC로 AWS 배포 역할을 얻고 SSM으로 대상 EC2에 배포 명령을 전달합니다.
3. 서버에서 해당 브랜치의 커밋이 워크플로의 SHA와 일치하는지 확인합니다. 환경별 배포 잠금을 유지한 채 Compose 설정과 이미지를 검사합니다.
4. 기존 정상 이미지 ID를 보관한 뒤 앱 컨테이너를 교체합니다. 테스트 DB 볼륨은 유지합니다.
5. 최대 180초 동안 실행 이미지 일치 여부와 Docker 헬스체크, 내부 Readiness를 확인합니다. 이후 Nginx 설정을 확인하고 reload하여 HTTPS 공지 조회도 검사합니다.
6. 정상이라면 새 이미지를 current, 직전 정상 이미지를 backup으로 보관합니다. 환경이 일치하는 오래된 이미지 태그와 사용하지 않는 이미지 중 환경 라벨이 일치하는 dangling 이미지만 정리합니다. 다른 환경의 이미지와 볼륨은 삭제하지 않습니다.

### 실패와 복구

앱 교체 이후 실패하면 마지막 정상 이미지를 `current`로 다시 실행하고 내부 준비 상태 및 HTTPS 연결을 재확인합니다. 이전 이미지에 Actuator가 없다면 기존 공지 API로 복구 여부를 확인합니다. 새 이미지에는 이 예외를 적용하지 않습니다.

| Actions 로그 | 의미 |
| --- | --- |
| `DEPLOY SUCCESS` | 새 이미지 및 HTTPS 확인 성공 |
| `DEPLOY FAILED` / `ROLLBACK SUCCESS` | 새 배포 실패, 이전 정상 버전 복구 |
| `ROLLBACK FAILED` | 복구도 실패, EC2 점검 필요 |
| `ROLLBACK UNAVAILABLE` | 첫 배포 등 이전 정상 이미지 없음 |

롤백에 성공해도 새 버전의 배포 결과는 실패로 기록합니다. 실패한 이미지와 로그는 확인을 위해 남기며, 이후 정상 배포 시 오래된 이미지가 정리됩니다. 컨테이너 교체 전에 실패한 앱의 최근 로그 200줄을 EC2의 `~/.local/state/irummate/test/` 또는 `~/.local/state/irummate/prod/`에 저장합니다(환경별 최근 5개, 접근 권한 제한). GitHub Actions에는 컨테이너 상태와 로그 경로를 출력합니다.

롤백 범위는 앱 이미지입니다. DB 스키마와 데이터, 환경 파일, Nginx 및 Compose 설정은 이전 버전으로 되돌리지 않습니다. 운영 배포 전 DB 변경의 이전 이미지 호환성을 확인해야 합니다. 테스트 DB 수동 마이그레이션은 자동 배포와 동일한 EC2 잠금을 사용합니다. 테스트 DB 수동 마이그레이션은 배포와 동일한 EC2 잠금을 사용합니다. 운영 서버 첫 배포 전에는 TLS 인증서, DB 및 pgvector 초기화, GHCR 접근 권한을 준비합니다.

### 필요한 GitHub Actions Variables

| 이름 | 설명 |
| --- | --- |
| `AWS_TEST_DEPLOY_ROLE_ARN` | test 브랜치 OIDC 배포 역할 |
| `TEST_EC2_INSTANCE_ID` | 테스트 EC2 |
| `AWS_PROD_DEPLOY_ROLE_ARN` | main 브랜치 OIDC 배포 역할 |
| `PROD_EC2_INSTANCE_ID` | 운영 EC2 |

리전은 `ap-northeast-2`입니다. 각 배포 역할은 해당 브랜치와 EC2에 필요한 SSM 권한으로 제한합니다. 각 EC2에 Python 3, Docker 및 Compose, curl, Git, SSM Agent가 설치되어 있어야 하며, `/home/ubuntu/irummate-server`에 저장소와 환경 파일을 준비합니다. SSH 접속 없이 SSM으로 배포합니다.

로컬에서 배포 로직의 모의 테스트를 실행할 수 있습니다.

```bash
python3 -B -m unittest discover -s .github/scripts/tests -v
```

---

## 라이선스

<!-- 라이선스 정책을 결정한 뒤 작성해 주세요. -->

## 팀

<!-- 팀원 및 역할을 작성해 주세요. -->
