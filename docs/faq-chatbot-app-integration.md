# FAQ 챗봇 프론트 연동

사용자가 첫 질문의 **보내기**를 누르면 FAQ 질문을 OpenAI에 전송하는 데 동의했는지 확인합니다. 이 동의는 FAQ에서만 사용합니다.

1. `GET /api/privacy/consents/me` 응답의 `data.consents`에서 `type`이 `FAQ_OPENAI_TRANSFER`인 항목을 찾습니다. 동의 여부와 함께 이 항목의 `decisionId`를 보관합니다. `status`가 `AGREED`이고 `documentVersion`이 `currentDocumentVersion`과 같으면 곧바로 `POST /api/chatbot/ask`를 호출합니다.
2. 동의가 필요하면 입력한 질문을 앱에 보관하고 다음 안내를 표시합니다.

   > 관련 FAQ를 찾고 답변을 만들기 위해 입력한 질문을 OpenAI로 보냅니다. 이름, 학번, 전화번호 등 개인정보는 입력하지 마세요. 질문을 전송할까요?

3. **동의하고 보내기**를 선택하면 `PUT /api/privacy/consents/FAQ_OPENAI_TRANSFER`에 아래 형식으로 요청합니다. `204 No Content`를 받은 뒤 보관한 질문을 `POST /api/chatbot/ask`로 전송합니다.

   - 최초 동의는 `{"action":"AGREE","documentVersion":"1.0","expectedDecisionId":null}`을 보냅니다.
   - 철회 후 재동의나 안내문 개정 후 재동의는 `{"action":"AGREE","documentVersion":"1.0","expectedDecisionId":123}`처럼 보냅니다. `123`은 안내 직전에 조회한 FAQ 항목의 최신 `decisionId`로, `1.0`은 사용자가 실제로 확인한 안내문의 버전으로 바꿉니다.

4. **취소**를 선택하면 동의 저장과 질문 전송을 모두 건너뜁니다.

동의 저장 실패 시 질문을 전송하지 않습니다. `409 CONSENT_STATE_CHANGED`는 동의 이력이 바뀐 경우이므로 최신 상태와 `decisionId`를 다시 조회합니다. `409 CONSENT_VERSION_CONFLICT`는 안내문 버전이 다른 경우이므로 최신 안내문을 확인합니다. 재동의가 필요하면 사용자에게 다시 안내하고 선택을 기다립니다.

질문 API가 `403 FAQ_OPENAI_TRANSFER_CONSENT_REQUIRED`를 반환하면 동의 상태와 `decisionId`를 다시 조회하고 안내를 표시합니다. 서버는 질문 접수 시와 각 OpenAI 호출 직전에 동의를 확인합니다.

- `429 FAQ_RATE_LIMIT_EXCEEDED`는 분당 한도입니다. `FAQ_USER_DAILY_LIMIT_EXCEEDED`와 `FAQ_DAILY_LIMIT_EXCEEDED`는 각각 사용자와 서비스 전체의 하루 한도입니다. 응답의 `Retry-After`(초)를 사용해 재시도 가능 시점을 표시합니다. 하루 한도는 서울 시각 자정에 새 날짜로 넘어갑니다.
- `503 FAQ_BUSY`는 동시 처리 상한으로 잠시 기다린 뒤 다시 요청할 수 있다는 응답입니다. `503 FAQ_UNAVAILABLE`은 FAQ 준비 전이거나 외부 답변 과정에 문제가 생긴 경우입니다. 정상적으로 검색 결과를 찾지 못한 경우에는 기존 안내 문구를 반환합니다.

사용자가 나중에 동의를 철회하면 같은 PUT 경로에 `{"action":"WITHDRAW"}`를 보냅니다. 철회 성공 시 채팅 화면의 FAQ 동의 캐시도 무효화합니다. 다음 질문에는 철회로 새로 생성된 `decisionId`를 조회한 뒤 재동의를 받습니다.
