access_log /var/log/irummate/access/access.jsonl safe_access buffer=4k flush=1s if=$record_access;
# 기본 오류 로그는 쿼리와 요청 헤더를 포함할 수 있다. 거절/장애는 위 상태 코드로 확인한다.
error_log /dev/null;
add_header X-Request-ID $request_id always;
proxy_hide_header X-Request-ID;
