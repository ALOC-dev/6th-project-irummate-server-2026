# 닉네임 중복 방지

- 앞뒤 일반 공백을 제거해 저장하고 PostgreSQL `lower(btrim(nickname))` 기준으로 비교한다.
- ACTIVE와 BANNED 계정은 닉네임을 점유한다. WITHDRAWN 계정은 제외한다.
- PATCH /api/users/me: 본인의 닉네임은 유지 가능하며 다른 계정과 중복이면 HTTP 409 / NICKNAME_ALREADY_EXISTS를 반환한다.
- 소셜 가입: 기존 닉네임이 있으면 UUID 접미사를 붙인다. 동시 가입으로 DB 충돌이 발생하면 같은 409를 반환하며 로그인 재시도로 새 닉네임을 할당받을 수 있다.
- 닉네임 미지정 프로필 수정은 닉네임을 변경하지 않는다.

## 배포 순서

1. DB 백업 후 기존 중복 목록을 확인한다.
2. 점검 시간에 migration-nickname-unique.sql을 실행한다. 이 파일은 쓰기를 잠그고 공백을 정리한다. 중복 그룹에서 ID가 가장 작은 계정의 이름을 유지하며 나머지는 UUID 접미사로 변경한다. 탈퇴 계정은 변경하지 않는다.
3. 애플리케이션을 배포한다. Hibernate ddl-auto는 부분 표현식 인덱스를 만들지 않으므로 SQL을 반드시 별도로 실행해야 한다.

```sql
SELECT lower(btrim(nickname)) AS nickname_key, array_agg(id ORDER BY id) AS user_ids
FROM users WHERE status <> 'WITHDRAWN'
GROUP BY lower(btrim(nickname)) HAVING count(*) > 1;
```

DB 마이그레이션은 저장소 수정만으로 자동 실행되지 않는다. 실제 PostgreSQL 동시성 검증은 별도 DB에서 수행해야 한다.
