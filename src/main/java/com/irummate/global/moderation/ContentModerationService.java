package com.irummate.global.moderation;
import com.irummate.global.exception.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import java.io.*; import java.nio.charset.StandardCharsets; import java.util.*;
@Service public class ContentModerationService {
 private final List<String> bannedWords;
 @Autowired public ContentModerationService() { this(load()); }
 ContentModerationService(List<String> words) { bannedWords=words.stream().filter(Objects::nonNull).map(String::strip).map(s->s.toLowerCase(Locale.ROOT)).filter(s->!s.isBlank()).toList(); }
 private static List<String> load() { try { return new ClassPathResource("moderation/banned-words.txt").getContentAsString(StandardCharsets.UTF_8).lines().map(String::strip).filter(s->!s.isBlank()&&!s.startsWith("#")).toList(); } catch(IOException e) { throw new IllegalStateException(e); } }
 public void validateClean(String text) { if(text==null||text.isBlank()) return; String normalized=text.toLowerCase(Locale.ROOT).replaceAll("[\\s._\\-*!@#$%^&()+=~`'\"/\\\\|,:;?]", ""); for(String word:bannedWords) if(normalized.contains(word.replaceAll("[\\s._\\-*!@#$%^&()+=~`'\"/\\\\|,:;?]", ""))) throw new BusinessException(ErrorCode.INAPPROPRIATE_CONTENT); }
}
