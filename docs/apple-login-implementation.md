# Apple 로그인 구현 정리

작성일: 2026-12-01. 현재 로컬 코드 기준. 실제 Apple 계정·운영 인프라 연동 완료를 의미하지 않는다.

## 1. 운영 전제와 계정 정책

- 서버는 한 대, 애플리케이션 프로세스 하나로 운영한다.
- 회원 한 명의 서비스 계정에는 로그인 제공자 하나만 연결한다: `KAKAO` 또는 `APPLE`.
- 같은 사람이 카카오 계정과 Apple 계정을 각각 만드는 것은 허용한다. 이메일·학번·전화번호 기반 중복 계정 제한이나 계정 통합은 구현하지 않는다.
- 서비스 회원의 기존 내부 ID를 사용하며 `(provider, oauth_id)`를 소셜 계정 식별 기준으로 사용한다.
- 기존 회원의 제공자는 `KAKAO`로 마이그레이션한다. 이메일 단독 고유 제약은 제거하는 방향이다.

## 2. 전체 로그인 흐름

1. 앱이 `GET /api/auth/apple/nonce`를 호출한다.
2. 서버가 발급한 nonce를 Apple 인증 요청에 설정한다.
3. 앱이 Apple 인증으로 받은 ID 토큰과 인가 코드, 동일한 nonce를 서버에 보낸다.
4. 서버가 ID 토큰의 서명·발급자·대상 앱·시간 관련 클레임을 검증하고 nonce가 일치하는지 확인한다.
5. 서버는 발급한 nonce를 일회용으로 소비한다.
6. Apple `/auth/token`에 인가 코드를 보내 ID 토큰과 refresh token을 받는다.
7. 교환 결과의 ID 토큰도 검증하고 최초 토큰과 `sub`가 같은지 확인한다.
8. `(APPLE, sub)`로 회원을 조회하고 없으면 생성한다.
9. 계정 상태가 로그인 가능한지 확인하고 Apple refresh token을 암호화 저장한다.
10. 기존 공통 로직으로 서비스 access token과 로그인 세션을 발급한다.

이메일은 검증한 ID 토큰의 클레임에서만 가져온다. 요청 본문의 이메일을 신뢰하는 기능은 제거했다. 제공자별 외부 인증을 마친 뒤 서비스 JWT·세션을 발급하는 흐름은 공통으로 사용한다.

## 3. API와 앱 연동

### nonce 발급

`GET /api/auth/apple/nonce` — 비로그인 호출 가능.

기존 `GlobalApiResponse` 형식으로 반환하며 `data`가 nonce 문자열이다. 응답에는 `Cache-Control: no-store`를 설정한다.

```json
{
  "status": 200,
  "code": "OK",
  "message": "Apple nonce 발급 성공",
  "data": "서버가-발급한-랜덤값"
}
```

### Apple 로그인

`POST /api/auth/apple/login` — 비로그인 호출 가능.

```json
{
  "identityToken": "Apple에서 받은 ID 토큰",
  "authorizationCode": "Apple에서 받은 인가 코드",
  "nonce": "서버에서 발급받은 동일한 nonce",
  "nickname": "선택 입력 닉네임"
}
```

| 필드 | 필수 | 용도 |
|---|---|---|
| `identityToken` | 필수 | 서명된 Apple 사용자 정보 검증 |
| `authorizationCode` | 필수 | Apple 서버와 토큰 교환 |
| `nonce` | 필수 | 서버 발급값·인증 요청 일치 및 재사용 차단 |
| `nickname` | 선택 | 신규 회원의 서비스 닉네임 |

현재 서버는 ID 토큰의 `nonce` 클레임과 요청의 `nonce`가 문자열로 정확히 같은지 비교한다. 앱 SDK가 nonce를 별도로 해시하는 경우 이 계약과 맞춰야 한다. 임의로 원문과 해시값을 섞어 보내면 거절된다.

로그인 성공 응답은 기존 `LoginResponseDto`이며 서비스 access token, 신규 가입 여부, 회원 정보 등을 반환한다. **서비스 refresh token은 JSON 본문이 아니라 `Set-Cookie`로 전달**한다. 쿠키 속성은 `HttpOnly`, `Secure`, `SameSite=Lax`, `Path=/`이다. 앱 HTTP 클라이언트는 쿠키 보존·전송을 지원해야 하며, 이후 `/api/auth/refresh`·`/api/auth/logout`도 같은 쿠키 흐름을 사용한다. 네이티브 보안 저장소에 토큰을 직접 보관하는 별도 API는 구현하지 않았다.

로그인 도중 실패하면 이미 nonce가 소비됐거나 인가 코드가 사용됐을 수 있다. 동일한 인증 결과를 무한 재전송하지 말고 nonce 발급부터 인증을 다시 시작한다.

## 4. nonce 저장 방식

`AppleNonceService`는 Caffeine 메모리 캐시를 사용한다.

- `SecureRandom`으로 32바이트 생성 후 Base64 URL 문자열로 변환한다.
- 유효기간은 발급 후 5분, 캐시 최대 항목 수는 100,000개다.
- 검증한 값은 원자적으로 제거하므로 다시 사용할 수 없다.
- 서버가 재시작되면 발급했던 nonce가 사라져 진행 중인 로그인은 재시도해야 한다.
- 한 대·한 프로세스 운영 전제에서는 사용할 수 있다. 여러 프로세스 또는 서버로 확장할 때 공유 저장소가 필요하다.

## 5. ID 토큰 및 인가 코드 검증

`AppleTokenVerifier`는 Spring Security의 `NimbusJwtDecoder`를 사용한다.

- Apple 공개 키 URL: `https://appleid.apple.com/auth/keys`
- 발급자: `https://appleid.apple.com`
- `aud`에 설정한 `APPLE_CLIENT_ID`가 포함돼야 한다.
- 기본 JWT 시간 검증과 비어 있지 않은 `sub`, nonce 일치를 확인한다.
- 최초 전달 토큰과 인가 코드 교환 결과 토큰의 `sub`를 비교한다.

`AppleOAuthClient`는 `POST https://appleid.apple.com/auth/token`에 다음 form 값을 보낸다.

- `client_id`
- `client_secret`: Apple 개인 키로 생성한 ES256 JWT
- `code`
- `grant_type=authorization_code`

client secret은 Key ID, Team ID, Client ID를 사용하고 만료를 생성 시각부터 5분으로 설정한다. HTTP 연결 제한은 5초, 읽기 제한은 10초다. 현재 인가 코드 교환은 `redirect_uri`를 보내지 않는 네이티브 앱 흐름을 전제로 한다. 웹 로그인까지 확장하면 초기 인증 요청과 맞춰 별도 검토해야 한다.

## 6. 회원 생성과 동시 요청

- 기존 카카오 로그인도 제공자와 OAuth ID를 함께 조회하도록 변경했다.
- Apple 신규 회원 이메일은 검증한 클레임 값을 저장하며 없으면 null을 허용한다.
- 닉네임은 요청값을 trim해 사용하고, 없으면 `이룸이`와 Apple `sub` 앞 최대 6글자를 조합한다.
- Apple 프로필 이미지는 null로 시작한다.
- 정지·탈퇴 계정에는 기존 계정 상태 검증을 적용한다.
- 동일 Apple 식별자의 동시 가입은 PostgreSQL 트랜잭션 advisory lock으로 직렬화한다.
- 회원 행 잠금으로 로그인과 탈퇴의 상태 변경 충돌을 줄인다.

## 7. Apple 토큰 저장과 암호화

서비스 로그인 세션과 Apple 연동 토큰은 용도가 다르다.

| 구분 | 저장 위치·방법 | 목적 |
|---|---|---|
| 서비스 refresh token | 기존 `login_sessions`, 해시 저장 | 이룸매이트 access token 갱신 |
| Apple refresh token | `apple_credentials`, 복호화 가능한 암호화 저장 | Apple 연동 철회 |

`apple_credentials` 구조:

| 컬럼 | 내용 |
|---|---|
| `user_id` | 회원 ID, PK·FK |
| `client_id` | 토큰을 발급받은 대상 앱 식별자 |
| `encrypted_refresh_token` | AES-GCM 암호문 |
| `revocation_pending` | 탈퇴 후 철회 대기 여부 |
| `updated_at` | 저장·변경 시각 |
| `version` | JPA 동시 갱신 관리용 버전 |

암호화는 AES-256-GCM, 매번 무작위 12바이트 IV, 128비트 인증 태그를 사용한다. IV와 암호문을 합쳐 Base64로 저장한다. 로그인 시 기존 연동 행이 있으면 토큰을 갱신한다. 철회 대기 중인 행은 정상 로그인 저장으로 덮어쓰지 않는다.

Apple ID 토큰·인가 코드·access token은 별도 장기 저장하지 않는다. Apple refresh token은 철회 성공 후 삭제하며, 실패 시 재처리를 위해 암호화 상태로 남는다. 키를 잃거나 임의로 교체하면 기존 암호문을 복호화할 수 없으므로 키 보관·교체 절차가 필요하다.

## 8. 회원 탈퇴와 Apple 철회

기존 탈퇴 API `DELETE /api/users/me`를 사용한다.

1. 서비스 회원을 탈퇴 상태로 변경하고 서비스 세션을 폐기한다.
2. 기존 상세정보·설문·인증 데이터 정리 흐름을 수행한다.
3. Apple 회원이면 같은 DB 트랜잭션에서 `revocation_pending=true`로 기록한다.
4. 탈퇴 커밋 후 Apple 철회는 스케줄러가 별도로 처리한다. Apple 회원에 카카오 연결 해제를 호출하지 않는다.
5. `AppleRevocationScheduler`는 시작 후 1분부터, 직전 실행 종료 후 1분 간격으로 대기 회원을 최대 50명씩 처리한다.
6. 저장된 토큰을 복호화하고 `POST https://appleid.apple.com/auth/revoke`에 `client_id`, `client_secret`, `token`, `token_type_hint=refresh_token`을 전송한다.
7. 성공하면 연동 토큰 행을 삭제한다. 실패하면 행을 유지하고 다음 실행에 재시도한다.

따라서 탈퇴 응답 시 Apple 철회까지 완료됐다고 보장하지 않는다. 실패 로그는 토큰·Apple 응답 본문을 출력하지 않고 회원 ID만 남긴다. Apple 토큰 행이 없는 기존 계정은 현재 코드에서 철회 대기 작업이 생성되지 않는다.

## 9. 환경 변수와 배포

| 변수 | 용도 |
|---|---|
| `APPLE_CLIENT_ID` | 네이티브 앱 인증 대상 Client ID |
| `APPLE_TEAM_ID` | Apple Developer Team ID |
| `APPLE_KEY_ID` | Sign in with Apple 키 ID |
| `APPLE_PRIVATE_KEY` | ES256 client secret 서명용 PKCS#8 EC 개인 키 |
| `APPLE_TOKEN_ENCRYPTION_KEY` | 32바이트 키를 Base64로 인코딩한 서버 토큰 암호화 키 |

실제 키·토큰은 Git·문서·로그에 넣지 않는다. Apple 개인 키와 토큰 암호화 키는 서로 다른 키다. 현재 설정 기본값은 빈 문자열이므로 환경 변수가 없으면 실제 로그인·암호화 시 실패한다. 컨테이너로 운영할 경우 이 값들이 실제 애플리케이션 프로세스에 주입되는지도 확인한다.

배포 순서:

1. 실제 DB의 기존 고유 제약 이름과 백업 상태를 확인한다.
2. `migration-apple-login.sql`을 수동 적용한다. 자동 마이그레이션 실행 기능은 추가하지 않았다.
3. 환경 변수와 Apple Developer 앱·키 설정을 맞춘다.
4. 앱의 nonce·ID 토큰·인가 코드 전달과 서비스 쿠키 유지를 연결한다.
5. 신규 가입·재로그인·토큰 갱신·탈퇴·철회 실패 재시도를 실제 환경에서 검증한다.

SQL은 provider 컬럼, 복합 고유 제약, Apple 토큰 테이블을 추가한다. 기존 OAuth ID·이메일 단독 제약은 명시된 이름으로 제거한다. 운영 DB에 다른 이름으로 생성된 제약이 있다면 추가 확인이 필요하다.

## 10. 검증 결과와 남은 확인

컴파일 및 테스트 소스 컴파일 성공. `AppleCredentialTest` 단위 테스트 4개 통과:

- 암호화·복호화, 매번 다른 암호문, 변조 탐지
- 발급하지 않은 nonce 및 nonce 재사용 거절
- 철회 실패 시 보존, 재시도 성공 시 삭제
- 재로그인 시 기존 토큰 갱신

실제 Apple 서버와 DB를 연결한 통합 검증은 아직 수행하지 않았다. 단위 테스트 통과만으로 Apple 로그인 전체가 운영 검증된 것은 아니다.

출시 전 확인할 부분:

- 실제 iOS SDK의 nonce 전달 형식과 토큰 교환 성공
- 만료·위조·다른 audience 토큰, 인가 코드 재사용 등 종단 검증
- 앱의 서비스 refresh cookie 보존·전송
- Apple 키·암호화 키 운영 설정 및 마이그레이션
- 철회 실패가 장기간 지속되는 경우의 알림·수동 처리·최종 보관 기준
- 대기 작업 상위 50건이 계속 실패하면 후속 작업이 지연될 수 있으므로 재시도 간격·공정성 보완
- Apple 설정에서 사용자가 직접 연결을 해제했을 때의 알림·세션 반영은 후속 범위

## 11. 관련 코드

`src/main/java/com/irummate/` 기준:

| 파일 | 역할 |
|---|---|
| `domain/auth/controller/AuthController.java` | nonce 발급·Apple 로그인 API |
| `domain/auth/dto/AppleLoginRequestDto.java` | 로그인 요청 DTO |
| `domain/auth/service/AuthService.java` | 검증·회원 조회/생성·서비스 토큰 발급 연결 |
| `domain/auth/service/AppleTokenVerifier.java` | Apple ID 토큰 검증 |
| `domain/auth/service/AppleNonceService.java` | 메모리 nonce 발급·소비 |
| `domain/auth/service/AppleOAuthClient.java` | 코드 교환·client secret 생성·철회 HTTP 호출 |
| `domain/auth/service/AppleTokenCipher.java` | Apple refresh token 암호화·복호화 |
| `domain/auth/service/AppleCredentialService.java` | 연동 토큰 저장·철회 처리 |
| `domain/auth/service/AppleRevocationScheduler.java` | 철회 대기 작업 재시도 |
| `domain/auth/entity/AppleCredential.java` | 연동 토큰 엔티티 |
| `domain/auth/repository/AppleCredentialRepository.java` | 조회·잠금·대기 대상 조회 |
| `domain/user/entity/AuthProvider.java` | KAKAO·APPLE 제공자 구분 |
| `domain/user/entity/Users.java` | provider·OAuth ID 고유성 |
| `domain/user/repository/UsersRepository.java` | 제공자별 회원 조회 |
| `domain/user/service/UserDetailsService.java` | 탈퇴 시 Apple 철회 예약·제공자별 정리 |
| `global/config/AppleProperties.java` | Apple 설정 바인딩 |
| `global/config/SecurityConfig.java` | Apple 인증 경로 비로그인 허용 |

기타: `src/main/resources/application.properties`, 루트 `migration-apple-login.sql`, `src/test/java/com/irummate/domain/auth/service/AppleCredentialTest.java`.
