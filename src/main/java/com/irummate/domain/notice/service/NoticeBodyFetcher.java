package com.irummate.domain.notice.service;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.regex.Pattern;

@Component
public class NoticeBodyFetcher {
    private static final String DETAIL_URL = "https://dormitory.uos.ac.kr/dormitory/web/bbs/dormitory_notice/";
    private static final Pattern NOTICE_ID = Pattern.compile("[1-9][0-9]{0,99}");
    private static final int MAX_HTML_BYTES = 2 * 1024 * 1024;
    private static final int MAX_TEXT_LENGTH = 50_000;
    private static final int REQUEST_TIMEOUT_MS = 10_000;

    public String fetch(String externalId) {
        if (externalId == null || !NOTICE_ID.matcher(externalId).matches()) {
            throw new IllegalArgumentException("Invalid dormitory notice ID");
        }

        try {
            var response = Jsoup.connect(DETAIL_URL + externalId)
                    .userAgent("IrummateNoticeCollector/1.0")
                    .followRedirects(false)
                    .timeout(REQUEST_TIMEOUT_MS)
                    .maxBodySize(MAX_HTML_BYTES + 1)
                    .execute();
            if (response.statusCode() != 200 || response.bodyAsBytes().length > MAX_HTML_BYTES) {
                throw new IllegalStateException("Invalid dormitory notice response");
            }
            return extractBody(response.parse());
        } catch (IOException e) {
            throw new UncheckedIOException("Dormitory notice detail request failed", e);
        }
    }

    static String extractBody(Document page) {
        var content = page.selectFirst(".viewBox .viewCont");
        String body = content == null ? "" : content.text().strip();
        if (body.isBlank() || body.length() > MAX_TEXT_LENGTH) {
            throw new IllegalStateException("Invalid dormitory notice body");
        }
        return body;
    }
}
