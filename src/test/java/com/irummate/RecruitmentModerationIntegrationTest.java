package com.irummate;

import com.irummate.domain.recruitment.entity.Recruitments;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RecruitmentModerationIntegrationTest extends SecurityIntegrationSupport {
    private static final String POSTS = "/api/recruitments";
    private String host;
    private String member;
    private String admin;

    @BeforeEach
    void prepareMembers() {
        completeOnboarding(ALICE);
        completeOnboarding(BOB);
        jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?", OUTSIDER);
        host = access(ALICE, aliceSession);
        member = access(BOB, bobSession);
        admin = access(OUTSIDER, outsiderSession);
    }

    private String post(String category, String title, String place) {
        String price = category.equals("GROUP_BUY") ? ",\"priceType\":\"FIXED\",\"amount\":2000" : "";
        return """
                {"category":"%s","title":"%s","place":"%s","activityAt":"%s","maxParticipants":3%s}
                """.formatted(category, title, place,
                LocalDateTime.now(ZoneId.of("Asia/Seoul")).plusDays(1).withNano(0), price);
    }

    private String create(String category, String title) throws Exception {
        var response = jsonRequest("POST", POSTS, host, post(category, title, "정문"));
        assertEquals(201, response.statusCode(), response.body());
        return json.readTree(response.body()).path("data").path("recruitmentId").asString();
    }

    @Test
    void rejectsTradeTermsOnCreateAndPartialUpdatesWithoutSavingChanges() throws Exception {
        assertCode(400, "INAPPROPRIATE_CONTENT",
                jsonRequest("POST", POSTS, host, post("GROUP_BUY", "전.자 담-배", "정문")));
        assertCode(400, "INAPPROPRIATE_CONTENT",
                jsonRequest("POST", POSTS, host, post("GROUP_BUY", "물품", "학생증 대여")));
        assertCode(400, "INAPPROPRIATE_CONTENT",
                jsonRequest("POST", POSTS, host, post("GROUP_BUY", "시발", "정문")));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM recruitments", Integer.class));

        String path = POSTS + "/" + create("GROUP_BUY", "생수");
        assertCode(400, "INAPPROPRIATE_CONTENT",
                jsonRequest("PATCH", path, host, "{\"title\":\"맥주\",\"amount\":3000}"));
        assertCode(400, "INAPPROPRIATE_CONTENT",
                jsonRequest("PATCH", path, host, "{\"place\":\"계좌 대여\"}"));
        var detail = json.readTree(request("GET", path, member, null).body()).path("data");
        assertEquals("생수", detail.path("title").asString());
        assertEquals("정문", detail.path("place").asString());
        assertEquals(2000, detail.path("amount").asInt());
        assertEquals(200, jsonRequest("PATCH", path, host, "{\"amount\":3000}").statusCode());
    }

    @Test
    void otherCategoriesKeepTheCommonFilterOnly() throws Exception {
        String path = POSTS + "/" + create("HOBBY", "담배 없는 등산 모임");
        assertEquals(200, jsonRequest("PATCH", path, host, "{\"title\":\"담배 안 피우는 분\"}").statusCode());
        assertCode(400, "INAPPROPRIATE_CONTENT", jsonRequest("PATCH", path, host, "{\"place\":\"시발\"}"));
    }

    @Test
    void onlyAdminCanHideOnePostAndItsRoomWithoutBanningTheAuthor() throws Exception {
        String id = create("GROUP_BUY", "생수공구");
        String other = create("MEAL", "점심모임");
        String path = POSTS + "/" + id;
        String hide = "/api/admin/recruitments/" + id + "/hide";
        assertCode(401, "UNAUTHORIZED", request("PATCH", hide, null, null));
        assertCode(403, "FORBIDDEN", request("PATCH", hide, host, null));
        assertCode(404, "RECRUITMENT_NOT_FOUND", request("PATCH",
                "/api/admin/recruitments/" + UUID.randomUUID() + "/hide", admin, null));
        assertEquals(200, request("PUT", path + "/bookmark", member, null).statusCode());
        assertEquals(200, request("POST", path + "/participants", member, null).statusCode());
        long room = chatService.getChatRooms(BOB).getRooms().stream()
                .filter(r -> r.getRecruitment() != null && r.getRecruitment().recruitmentId().toString().equals(id))
                .findFirst().orElseThrow().getRoomId();
        chatService.sendMessage(room, BOB, "기존 대화");
        assertEquals(204, request("PATCH", hide, admin, null).statusCode());
        assertEquals(204, request("PATCH", hide, admin, null).statusCode());

        var ownerView = json.readTree(request("GET", path, host, null).body()).path("data");
        assertEquals("HIDDEN", ownerView.path("visibility").asString());
        assertEquals("ADMIN_ACTION", ownerView.path("hiddenReason").asString());
        assertEquals("OPEN", ownerView.path("status").asString());
        assertCode(409, "RECRUITMENT_HIDDEN", jsonRequest("PATCH", path, host, "{\"title\":\"재등록\"}"));
        assertCode(404, "RECRUITMENT_NOT_FOUND", request("GET", path, member, null));
        assertCode(404, "RECRUITMENT_NOT_FOUND", request("POST", path + "/participants", member, null));
        assertThat(request("GET", POSTS, member, null).body()).contains(other).doesNotContain(id);
        assertThat(request("GET", POSTS + "/bookmarks/me", member, null).body()).doesNotContain(id);
        assertThat(request("GET", POSTS + "/participations/me", member, null).body())
                .contains(id, Recruitments.HIDDEN_TITLE).doesNotContain("생수공구");
        assertThat(request("GET", "/api/chat/rooms", member, null).body())
                .contains(Recruitments.HIDDEN_TITLE).doesNotContain("생수공구");
        assertThat(request("GET", "/api/chat/rooms/" + room + "/messages", member, null).body()).contains("기존 대화");
        assertEquals(ErrorCode.CHAT_ROOM_CLOSED,
                assertThrows(BusinessException.class, () -> chatService.sendMessage(room, BOB, "새 대화")).getErrorCode());
        assertThat(jdbc.queryForList("SELECT body FROM notifications WHERE target_id=?", String.class, id))
                .containsOnly(Recruitments.HIDDEN_TITLE);
        assertEquals(200, request("GET", POSTS + "/" + other, member, null).statusCode());
    }

    @Test
    void hidePreservesAnExistingBanReason() throws Exception {
        String id = create("MEAL", "저녁모임");
        jdbc.update("UPDATE recruitments SET visibility='HIDDEN', hidden_reason='AUTHOR_BANNED' WHERE public_id=?",
                UUID.fromString(id));
        assertEquals(204, request("PATCH", "/api/admin/recruitments/" + id + "/hide", admin, null).statusCode());
        assertEquals("AUTHOR_BANNED", jdbc.queryForObject(
                "SELECT hidden_reason FROM recruitments WHERE public_id=?", String.class, UUID.fromString(id)));
    }
}
