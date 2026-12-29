package com.irummate.global.moderation;

import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

@Service
public class ContentModerationService {
    private static final Pattern COMMON_SEPARATORS =
            Pattern.compile("[\\s._\\-*!@#$%^&()+=~`'\"/\\\\|,:;?]");
    private static final Pattern TRADE_SEPARATORS = Pattern.compile("[\\p{Z}\\p{P}\\p{S}\\p{Cf}\\s]+");

    private final List<String> bannedWords = load("banned-words.txt", ContentModerationService::normalize);
    private final List<String> bannedTradeWords = load("banned-trade-words.txt", ContentModerationService::normalizeTrade);

    private static List<String> load(String file, UnaryOperator<String> normalize) {
        try {
            return new ClassPathResource("moderation/" + file).getContentAsString(StandardCharsets.UTF_8)
                    .lines().map(String::strip)
                    .filter(line -> !line.isBlank() && !line.startsWith("#"))
                    .map(normalize)
                    .filter(word -> !word.isEmpty())
                    .distinct().toList();
        } catch (IOException e) {
            throw new IllegalStateException("금칙어 목록을 읽을 수 없습니다. " + file, e);
        }
    }

    private static String normalize(String text) {
        return COMMON_SEPARATORS.matcher(text.toLowerCase(Locale.ROOT)).replaceAll("");
    }

    // 공동구매에서만 전각 문자, 장식 기호, 보이지 않는 구분자까지 정리한다.
    private static String normalizeTrade(String text) {
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return TRADE_SEPARATORS.matcher(normalized).replaceAll("");
    }

    public void validateClean(String text) {
        if (text != null && !text.isBlank()) rejectMatches(normalize(text), bannedWords);
    }

    public void validateTrade(String text) {
        if (text != null && !text.isBlank()) rejectMatches(normalizeTrade(text), bannedTradeWords);
    }

    private static void rejectMatches(String text, List<String> words) {
        if (words.stream().anyMatch(text::contains)) {
            throw new BusinessException(ErrorCode.INAPPROPRIATE_CONTENT);
        }
    }
}
