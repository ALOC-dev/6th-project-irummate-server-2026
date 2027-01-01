package com.irummate.global.exception;

import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
@AllArgsConstructor
public enum ErrorCode {

    // ── 400 ──
    BAD_REQUEST(HttpStatus.BAD_REQUEST, "잘못된 요청입니다."),
    INVALID_INPUT(HttpStatus.BAD_REQUEST, "입력값이 유효하지 않습니다."),
    INVALID_SIGNUP_TOKEN(HttpStatus.BAD_REQUEST, "가입 요청이 만료되었거나 유효하지 않습니다. 소셜 인증을 다시 진행해 주세요."),
    INAPPROPRIATE_CONTENT(HttpStatus.BAD_REQUEST, "부적절한 표현이 포함되어 있습니다."),
    INVALID_CONSENT_TYPE(HttpStatus.BAD_REQUEST, "지원하지 않는 동의 항목입니다."),
    INVALID_DOCUMENT_VERSION(HttpStatus.BAD_REQUEST, "동의서 버전 형식이 올바르지 않습니다."),
    SELF_BLOCK_NOT_ALLOWED(HttpStatus.BAD_REQUEST, "자기 자신을 차단할 수 없습니다."),
    SELF_REPORT_NOT_ALLOWED(HttpStatus.BAD_REQUEST, "자기 자신을 신고할 수 없습니다."),
    BIO_TOO_LONG(HttpStatus.BAD_REQUEST, "자기소개는 100자를 초과할 수 없습니다."),
    INVALID_IMAGE_FORMAT(HttpStatus.BAD_REQUEST, "JPG/PNG 형식의 이미지만 업로드 가능합니다."),
    IMAGE_SIZE_EXCEEDED(HttpStatus.BAD_REQUEST, "이미지는 5MB를 초과할 수 없습니다."),
    PAST_DATE_NOT_ALLOWED(HttpStatus.BAD_REQUEST, "과거 날짜는 설정할 수 없습니다."),
    EMPTY_CHAT_MESSAGE(HttpStatus.BAD_REQUEST, "채팅 메시지가 내용이 비어있습니다."),
    CHAT_MESSAGE_TOO_LONG(HttpStatus.BAD_REQUEST, "채팅 메시지는 500자를 초과할 수 없습니다"),
    INVALID_WEBSOCKET_DESTINATION(HttpStatus.BAD_REQUEST, "유효하지 않은 웹소켓 구독 주소입니다."),
    INVALID_RECRUITMENT_PERIOD(HttpStatus.BAD_REQUEST, "활동 일시는 현재 시각으로부터 최소 1시간 이후여야 합니다."),

    // ── 401 ──
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "인증이 필요합니다."),
    TOKEN_EXPIRED(HttpStatus.UNAUTHORIZED, "토큰이 만료되었습니다."),
    INVALID_TOKEN(HttpStatus.UNAUTHORIZED, "유효하지 않은 토큰입니다."),
    INVALID_REFRESH_TOKEN(HttpStatus.UNAUTHORIZED, "유효하지 않은 Refresh Token입니다."),
    WEBSOCKET_UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "웹소켓 연결 인증에 실패했습니다."),

    // ── 403 ──
    FORBIDDEN(HttpStatus.FORBIDDEN, "접근 권한이 없습니다."),
    NICKNAME_REQUIRED(HttpStatus.FORBIDDEN, "닉네임을 설정한 후 이용할 수 있습니다."),
    AGE_CONFIRMATION_REQUIRED(HttpStatus.FORBIDDEN, "만 14세 이상 확인이 필요합니다."),
    CONSENT_REQUIRED(HttpStatus.FORBIDDEN, "이 기능의 개인정보 동의가 필요합니다."),
    CONTACT_UNAVAILABLE(HttpStatus.FORBIDDEN, "현재 연락처를 교환할 수 없습니다."),
    CONSENT_STATE_CHANGED(HttpStatus.CONFLICT, "동의 상태가 변경됐습니다. 다시 확인해 주세요."),
    TERMS_CONSENT_REQUIRED(HttpStatus.FORBIDDEN, "서비스 이용약관 동의가 필요합니다."),
    CONSENT_REQUIRES_SUPPORT(HttpStatus.FORBIDDEN, "철회 처리된 필수 동의는 운영팀에 문의해 주세요."),
    GENDER_CHANGE_NOT_ALLOWED(HttpStatus.CONFLICT, "인증 대기 또는 승인 상태에서는 성별을 변경할 수 없습니다."),
    AGE_REQUIREMENT_NOT_MET(HttpStatus.BAD_REQUEST, "만 14세 이상만 가입할 수 있습니다."),
    PHONE_VERIFICATION_REQUIRED(HttpStatus.FORBIDDEN, "저장할 휴대폰 번호를 먼저 인증해 주세요."),
    PHONE_VERIFICATION_RATE_LIMIT(HttpStatus.TOO_MANY_REQUESTS, "잠시 후 휴대폰 번호 인증을 다시 시도해 주세요."),
    PHONE_VERIFICATION_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "현재 휴대폰 번호 인증을 이용할 수 없습니다."),
    PROFILE_CONSENT_REQUIRED(HttpStatus.FORBIDDEN, "회원 상세정보 수집·이용 동의가 필요합니다."),
    FAQ_OPENAI_TRANSFER_CONSENT_REQUIRED(HttpStatus.FORBIDDEN, "FAQ 질문을 OpenAI에 전송하려면 동의가 필요합니다."),
    FAQ_RATE_LIMIT_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "FAQ 요청이 너무 많습니다. 잠시 후 다시 시도해주세요."),
    REVIEW_LOGIN_BUSY(HttpStatus.TOO_MANY_REQUESTS, "잠시 후 다시 로그인해 주세요."),
    FAQ_USER_DAILY_LIMIT_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "오늘 사용할 수 있는 FAQ 질문 횟수를 모두 사용했습니다."),
    FAQ_DAILY_LIMIT_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "오늘의 FAQ 서비스 사용 한도에 도달했습니다."),
    FAQ_BUSY(HttpStatus.SERVICE_UNAVAILABLE, "FAQ 요청이 몰리고 있습니다. 잠시 후 다시 시도해주세요."),
    FAQ_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "현재 FAQ 답변을 제공할 수 없습니다. 잠시 후 다시 시도해주세요."),
    CONSENT_NOT_WITHDRAWABLE(HttpStatus.FORBIDDEN, "필수 동의 철회는 앱 설정의 운영팀 문의로 요청해 주세요."),
    USER_BLOCKED(HttpStatus.FORBIDDEN, "해당 사용자와의 상호작용이 제한되어 있습니다."),
    ADMIN_ONLY(HttpStatus.FORBIDDEN, "관리자 권한이 필요합니다."),
    CANNOT_REPORT_ADMIN(HttpStatus.FORBIDDEN, "관리자 계정은 신고할 수 없습니다."),
    ACCOUNT_BANNED(HttpStatus.FORBIDDEN, "정지된 계정입니다."),
    ACCOUNT_WITHDRAWN(HttpStatus.FORBIDDEN, "탈퇴한 계정입니다."),
    CERTIFICATION_REQUIRED(HttpStatus.FORBIDDEN, "기숙사 인증이 필요합니다."),
    SURVEY_REQUIRED(HttpStatus.FORBIDDEN, "설문 작성이 필요합니다."),
    NOT_CHAT_PARTICIPANT(HttpStatus.FORBIDDEN, "해당 채팅방의 참여자가 아닙니다."),
    NOT_MATCH_PARTICIPANT(HttpStatus.FORBIDDEN, "해당 매칭의 당사자가 아닙니다."),
    CHAT_ROOM_CLOSED(HttpStatus.FORBIDDEN, "종료된 채팅방에는 메시지를 보낼 수 없습니다."),
    MATCH_NOT_OPEN(HttpStatus.FORBIDDEN, "오늘은 매칭 가능 날짜가 아닙니다."),
    SURVEY_NOT_OPEN(HttpStatus.FORBIDDEN, "오늘은 설문 가능 날짜가 아닙니다."),
    ADMIN_CERTIFICATION_NOT_ALLOWED(HttpStatus.FORBIDDEN, "관리자 계정은 인증 요청을 생성할 수 없습니다."),
    USER_DETAILS_REQUIRED(HttpStatus.FORBIDDEN, "필수 정보 입력 후 인증 요청을 할 수 있습니다."),
    NOT_RECRUITMENT_AUTHOR(HttpStatus.FORBIDDEN, "해당 모집글의 작성자만 수행할 수 있습니다."),
    CANNOT_JOIN_OWN_RECRUITMENT(HttpStatus.FORBIDDEN, "자신이 작성한 모집글에는 참여할 수 없습니다."),

    // ── 404 ──
    USER_NOT_FOUND(HttpStatus.NOT_FOUND, "유저를 찾을 수 없습니다."),
    NOTIFICATION_NOT_FOUND(HttpStatus.NOT_FOUND, "알림을 찾을 수 없습니다."),
    CALENDAR_EVENT_NOT_FOUND(HttpStatus.NOT_FOUND, "달력 일정을 찾을 수 없습니다."),
    NOT_FOUND_FAQ(HttpStatus.NOT_FOUND, "FAQ를 찾을 수 없습니다."),
    CALENDAR_EXTRACTION_NOT_FOUND(HttpStatus.NOT_FOUND, "일정 검토 건을 찾을 수 없습니다."),
    REPORT_NOT_FOUND(HttpStatus.NOT_FOUND, "신고 내역을 찾을 수 없습니다."),
    CERTIFICATION_NOT_FOUND(HttpStatus.NOT_FOUND, "인증 요청을 찾을 수 없습니다."),
    SURVEY_NOT_FOUND(HttpStatus.NOT_FOUND, "설문 내역을 찾을 수 없습니다."),
    MATCH_REQUEST_NOT_FOUND(HttpStatus.NOT_FOUND, "매칭 요청을 찾을 수 없습니다."),
    CHAT_ROOM_NOT_FOUND(HttpStatus.NOT_FOUND, "채팅방을 찾을 수 없습니다."),
    MATCH_CANDIDATE_NOT_FOUND(HttpStatus.NOT_FOUND, "추천 가능한 매칭 상대가 없습니다."),
    MATCH_DATE_NOT_FOUND(HttpStatus.NOT_FOUND, "매칭 날짜가 설정되어 있지 않습니다."),
    RECRUITMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "모집글을 찾을 수 없습니다."),
    RECRUITMENT_PARTICIPANT_NOT_FOUND(HttpStatus.NOT_FOUND, "해당 모집글의 참여자를 찾을 수 없습니다."),

    // ── 409 ──
    NICKNAME_ALREADY_SET(HttpStatus.CONFLICT, "Nickname can only be set once."),
    DUPLICATE_NICKNAME(HttpStatus.CONFLICT, "이미 사용 중인 닉네임입니다."),
    UPDATE_CONFLICT(HttpStatus.CONFLICT, "요청한 데이터가 변경되었습니다. 다시 조회 후 시도해주세요."),
    CONSENT_VERSION_CONFLICT(HttpStatus.CONFLICT, "현재 동의서를 다시 확인해 주세요."),
    ONBOARDING_CONSENT_ALREADY_SUBMITTED(HttpStatus.CONFLICT, "가입 동의 제출이 이미 완료됐습니다."),
    LOCK_CONFLICT(HttpStatus.CONFLICT, "다른 요청을 처리 중입니다. 잠시 후 다시 시도해 주세요."),
    DUPLICATE_REPORT(HttpStatus.CONFLICT, "동일한 사용자는 10분 이내에 다시 신고할 수 없습니다."),
    DETAILS_ALREADY_EXISTS(HttpStatus.CONFLICT, "이미 필수 정보가 등록된 상태입니다."),
    PHONE_NUMBER_ALREADY_IN_USE(HttpStatus.CONFLICT, "이미 가입에 사용된 전화번호입니다."),
    CERTIFICATION_ALREADY_EXISTS(HttpStatus.CONFLICT, "이미 인증 요청이 존재합니다."),
    CERTIFICATION_ALREADY_PROCESSED(HttpStatus.CONFLICT, "이미 처리된 인증 건입니다."),
    CERTIFICATION_SEMESTER_MISMATCH(HttpStatus.CONFLICT, "현재 학기의 인증 요청만 승인할 수 있습니다."),
    SURVEY_ALREADY_SUBMITTED(HttpStatus.CONFLICT, "이미 설문을 제출한 상태입니다."),
    HEART_ALREADY_SENT(HttpStatus.CONFLICT, "이미 해당 유저에게 하트를 보냈습니다."),
    ALREADY_CONFIRMED(HttpStatus.CONFLICT, "이미 확정한 상태입니다."),
    MATCH_ALREADY_REROLLED_TODAY(HttpStatus.CONFLICT, "오늘은 이미 매칭 추천을 완료했습니다."),
    NOT_REJECTABLE_STATUS(HttpStatus.CONFLICT, "거절할 수 없는 상태입니다."),
    NOT_HEARTABLE_STATUS(HttpStatus.CONFLICT, "하트를 전달할 수 없는 상태입니다."),
    NOT_CONFIRMABLE_STATUS(HttpStatus.CONFLICT, "매칭을 확정할 수 없는 상태입니다."),
    MATCH_IN_PROGRESS(HttpStatus.CONFLICT, "매칭 추천을 처리 중입니다."),
    RECRUITMENT_ALREADY_PARTICIPATED(HttpStatus.CONFLICT, "이미 참여했거나 참여 이력이 있는 모집글입니다."),
    RECRUITMENT_NOT_OPEN(HttpStatus.CONFLICT, "현재 모집 중인 게시글이 아닙니다."),
    RECRUITMENT_FULL(HttpStatus.CONFLICT, "모집 정원이 가득 찼습니다."),
    RECRUITMENT_DEADLINE_PASSED(HttpStatus.CONFLICT, "모집 마감 시간이 지났습니다."),
    RECRUITMENT_PARTICIPANT_NOT_ACTIVE(HttpStatus.CONFLICT, "현재 참여 중인 상태가 아닙니다."),
    RECRUITMENT_HOST_CANNOT_LEAVE(HttpStatus.CONFLICT, "모집자는 참여 취소 대신 모집글을 취소해야 합니다."),
    RECRUITMENT_HOST_CANNOT_BE_REMOVED(HttpStatus.CONFLICT, "모집자는 참여자에서 제외할 수 없습니다."),
    INVALID_RECRUITMENT_STATUS_TRANSITION(HttpStatus.CONFLICT, "요청한 모집글 상태로 변경할 수 없습니다."),
    RECRUITMENT_HIDDEN(HttpStatus.CONFLICT, "숨김 처리된 모집글은 변경할 수 없습니다."),

    // ── 422 ──
    NOT_ACCEPTED_STATUS(HttpStatus.UNPROCESSABLE_ENTITY, "ACCEPTED 상태에서만 확정할 수 있습니다."),

    // ── 429 ──
    CERTIFICATION_UPLOAD_LIMIT_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "인증 이미지 업로드 URL은 최근 5분 동안 최대 5회 요청할 수 있습니다."),
    REPORT_LIMIT_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "신고는 1시간 동안 최대 10회까지 가능합니다."),

    // ── 500 ──
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "서버 내부 오류가 발생했습니다."),
    KAKAO_API_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "카카오 API 연동 중 오류가 발생했습니다."),

    // ── 503 ──
    DATABASE_BUSY(HttpStatus.SERVICE_UNAVAILABLE, "요청이 몰리고 있습니다. 잠시 후 다시 시도해주세요.");

    private final HttpStatus httpStatus;
    private final String message;
}
