package com.irummate.domain.notice.service;

import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NoticeBodyFetcherTest {
    @Test
    void readsOnlyNoticeContentAndKeepsDatesSplitAcrossInlineTags() {
        var page = Jsoup.parse("""
                <nav>생활관 메뉴</nav>
                <div class="viewBox">
                  <div class="viewTit">납부 안내</div>
                  <dl class="viewfile"><dt>첨부 파일</dt></dl>
                  <div class="viewCont">
                    <p>납부기한: <span>2026.11.24.(</span><span>화</span><span>) 10:00</span>&nbsp;~&nbsp;11.26.(목) <u>22:00</u></p>
                    <p>기한 내 등록해주세요.</p>
                  </div>
                </div>
                """);

        assertThat(NoticeBodyFetcher.extractBody(page))
                .isEqualTo("납부기한: 2026.11.24.(화) 10:00 ~ 11.26.(목) 22:00 기한 내 등록해주세요.");
    }

    @Test
    void rejectsPagesWithNoNoticeContent() {
        assertThatThrownBy(() -> NoticeBodyFetcher.extractBody(Jsoup.parse("<main>서비스 오류</main>")))
                .isInstanceOf(IllegalStateException.class);
    }
}
