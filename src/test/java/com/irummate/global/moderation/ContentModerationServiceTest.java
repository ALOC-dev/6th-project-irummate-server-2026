package com.irummate.global.moderation;

import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;

class ContentModerationServiceTest {
    private final ContentModerationService service = new ContentModerationService();

    @Test void normalKoreanAndEnglishPass() {
        assertThatCode(() -> service.validateClean("안녕하세요, nice day")).doesNotThrowAnyException();
    }
    @Test void bannedWordsAndObfuscationAreRejected() {
        for (String text : new String[]{"시발", "FUCK", "시.발", "f u c k"}) {
            assertThatThrownBy(() -> service.validateClean(text)).isInstanceOfSatisfying(BusinessException.class,
                    e -> org.assertj.core.api.Assertions.assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INAPPROPRIATE_CONTENT));
        }
    }
    @Test void nullAndBlankPass() {
        assertThatCode(() -> service.validateClean(null)).doesNotThrowAnyException();
        assertThatCode(() -> service.validateClean("   ")).doesNotThrowAnyException();
    }

    @Test
    void tradeRulesStaySeparateAndIgnoreSeparatorsAndCase() {
        for (String text : new String[]{"계좌 대여", "담\u200B배", "마·약", "ＶaＰｅ", "소🍀주"}) {
            assertThatCode(() -> service.validateClean(text)).doesNotThrowAnyException();
            assertThatThrownBy(() -> service.validateTrade(text))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> org.assertj.core.api.Assertions.assertThat(e.getErrorCode())
                                    .isEqualTo(ErrorCode.INAPPROPRIATE_CONTENT));
        }
        for (String text : new String[]{null, "", "생수 공동구매", "미술 용품", "기숙사 정문"}) {
            assertThatCode(() -> service.validateTrade(text)).doesNotThrowAnyException();
        }
    }
}
