# 관리자 사용자 모니터링 조회 성능

`GET /api/admin/monitoring/users`의 서비스 처리 시간을 2026-11-30에 측정했다. 사용자 500명에서 SQL 실행 횟수는 3,001회에서 3회로 줄었고, p95는 2,079.884ms에서 22.719ms로 줄었다. 두 구현의 응답 순서와 사용자별 통계값은 일치했다.

## 조회 방식 변경

기존 구현은 사용자 목록을 한 번 가져온 뒤 각 사용자의 매칭 통계를 네 번, 채팅방 통계를 두 번 조회했다. 사용자가 N명이면 SQL을 `1 + 6N`회 실행했다. 변경 후에는 목록에서 확보한 사용자 ID를 기준으로 매칭 통계와 채팅방 통계를 각각 한 번씩 집계한다. 사용자가 있는 경우 SQL은 총 3회 실행된다. 목록의 정렬과 기존 집계 기준을 유지한다. [서비스](../src/main/java/com/irummate/domain/admin/service/AdminMonitoringService.java) · [집계 쿼리](../src/main/java/com/irummate/domain/admin/repository/AdminMonitoringRepository.java)

## 측정 조건

- 기준 코드는 `test` 커밋 `5110735ac2c1385f4131c95bc6a54fa4b0886e02`의 `AdminMonitoringService`다. 이 서비스의 조회 로직과 변경된 서비스의 조회 로직을 같은 JVM과 같은 로컬 DB에서 비교했다.
- Windows, Java 21.0.11, Docker Desktop Linux 엔진 29.4.3, Testcontainers의 `pgvector/pgvector:pg17` 이미지(PostgreSQL 17.10)를 사용했다.
- 활성 사용자 100명과 500명의 합성 데이터를 사용했다. 사용자마다 최대 다섯 명의 다음 사용자와 매칭을 만들고, 상태가 `HEART` 또는 `FINAL_CONFIRMED`인 일부 매칭에 열린 방과 닫힌 방을 만들었다.
- 각 데이터 규모에서 전후 응답의 일치를 먼저 확인했다. 버전별로 5회 워밍업 후 30회씩 실행했고, 매 반복마다 어느 버전을 먼저 실행할지 번갈아 바꿨다. SQL 횟수는 시간 측정과 별도로 Hibernate의 준비된 문장 수를 집계했다.
- 측정 구간은 서비스 호출 시작부터 응답 DTO를 만드는 시점까지다. HTTP 인증, JSON 직렬화, 클라이언트 네트워크는 측정 범위 밖이다.

## 측정 결과

| 활성 사용자 | 매칭 건수 | 채팅방 수 | SQL 횟수 전 → 후 | p50 전 → 후 (ms) | p95 전 → 후 (ms) |
|---:|---:|---:|---:|---:|---:|
| 100 | 485 | 197 | 601 → 3 | 350.609 → 9.671 | 667.266 → 30.400 |
| 500 | 2,485 | 997 | 3,001 → 3 | 1,751.993 → 16.771 | 2,079.884 → 22.719 |

SQL 횟수는 데이터 규모가 커져도 3회로 유지됐다. 응답 시간은 로컬 합성 데이터에서 각 조건을 한 번 실행해 얻은 값이다. 운영 HTTP 지연과 규모별 응답 시간 추세는 별도 측정이 필요하다. [SQL 횟수·집계 회귀 테스트](../src/test/java/com/irummate/IrummateApplicationTests.java)
