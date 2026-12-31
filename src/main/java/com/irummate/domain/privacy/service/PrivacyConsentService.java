package com.irummate.domain.privacy.service;

import com.irummate.domain.privacy.dto.ConsentRequests.ChangeRequest;
import com.irummate.domain.privacy.dto.ConsentsResponse.ConsentView;
import com.irummate.domain.privacy.dto.ConsentsResponse;
import com.irummate.domain.privacy.entity.ConsentChoice;
import com.irummate.domain.privacy.entity.ConsentHistory;
import com.irummate.domain.privacy.entity.ConsentType;
import com.irummate.domain.privacy.entity.PrivacyConsents;
import com.irummate.domain.privacy.repository.ConsentHistoryRepository;
import com.irummate.domain.privacy.repository.PrivacyConsentsRepository;
import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.util.SemesterUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import static com.irummate.domain.privacy.entity.ConsentChoice.Action.*;
import static com.irummate.domain.privacy.entity.ConsentChoice.Status.AGREED;
import static com.irummate.domain.privacy.entity.ConsentType.*;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PrivacyConsentService {
    @org.springframework.beans.factory.annotation.Autowired
    private ContactConsentService contacts;

    @org.springframework.beans.factory.annotation.Autowired
    private ConsentEffects effects;

    private final UsersRepository users;
    private final PrivacyConsentsRepository consents;
    private final ConsentHistoryRepository history;
    private final Clock clock;

    public ConsentsResponse findMine(Long userId, boolean includeContact) {
        return new ConsentsResponse(findMyConsents(userId), includeContact ? contacts.contexts(userId) : List.of());
    }

    public List<ConsentView> findMyConsents(Long userId) {
        var current = consents.findById(userId).orElseGet(() -> new PrivacyConsents(userId));
        var latest = history.latest(List.of(userId), List.of("GLOBAL", semester())).stream()
                .filter(h -> scope(h.getConsentType()).equals(h.getScopeKey()))
                .collect(Collectors.toMap(ConsentHistory::getConsentType, h -> h));
        return Arrays.stream(ConsentType.values()).filter(type -> type != CONTACT_PROVISION).map(type -> {
            var entry = latest.get(type);
            var choice = isHistoryBacked(type) ? entry == null ? ConsentChoice.UNDECIDED : entry.choice()
                    : current.choice(type);
            boolean required = type == TERMS_OF_SERVICE || type == PROFILE_COLLECTION;
            String requirement = required ? "SIGNUP" : type.inactive() ? "INACTIVE"
                    : type == FAQ_OPENAI_TRANSFER || type == SURVEY_INTRO_COLLECTION ? "OPTIONAL" : "FEATURE";
            return new ConsentView(type, required, choice.status().name(), choice.documentVersion(),
                    type.currentVersion(), choice.updatedAt(), requirement, scope(type),
                    entry == null ? null : entry.getId(), !type.inactive());
        }).toList();
    }

    private String semester() {
        return SemesterUtils.currentSemester(clock);
    }

    private String scope(ConsentType type) {
        return type.semesterScoped() ? semester() : "GLOBAL";
    }

    public void require(Long userId, ConsentType... types) {
        var entries = history.latest(List.of(userId), List.of(semester()));
        for (var type : types) {
            if (entries.stream().noneMatch(h -> h.getConsentType() == type && current(h))) {
                throw new BusinessException(ErrorCode.CONSENT_REQUIRED, type.name());
            }
        }
    }

    private boolean current(ConsentHistory entry) {
        var choice = entry.choice();
        return entry.getConsentType().isCurrentAgreement(choice.status(), choice.documentVersion());
    }

    public record Eligibility(Map<ConsentType, Long> decisions) {
        public boolean allows(ConsentType type) {
            return decisions.containsKey(type);
        }

        public boolean canRecommend() {
            return decisions.keySet().containsAll(List.of(CERTIFICATION_COLLECTION, SURVEY_COLLECTION, MATCH_PROFILE_PROVISION));
        }
    }

    public Map<Long, Eligibility> eligibility(List<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        return history.latest(ids, List.of(semester())).stream().filter(this::current)
                .collect(Collectors.groupingBy(ConsentHistory::getUserId,
                        Collectors.collectingAndThen(
                                Collectors.toMap(ConsentHistory::getConsentType, ConsentHistory::getId), Eligibility::new)));
    }

    @Transactional
    public void change(Long userId, ConsentType type, ChangeRequest request) {
        switch (type) {
            case CONTACT_PROVISION -> contacts.change(userId, request);
            case TERMS_OF_SERVICE, PROFILE_COLLECTION ->
                    agreeRequiredConsent(userId, type, request.action(), request.documentVersion());
            case AI_CERT_TRAINING -> changeAiConsent(userId, request.action(), request.documentVersion());
            default -> {
                if (type.semesterScoped() && !scope(type).equals(request.scopeRef()))
                    throw new BusinessException(ErrorCode.CONSENT_STATE_CHANGED);
                changeHistoryConsent(userId, type, request.action(), request.documentVersion(),
                        request.expectedDecisionId(), true);
            }
        }
    }

    private ConsentChoice faqTransferChoice(Long userId) {
        return historyChoice(userId, FAQ_OPENAI_TRANSFER);
    }
    private ConsentChoice historyChoice(Long userId, ConsentType type) {
        return history.findFirstByUserIdAndConsentTypeOrderByIdDesc(userId, type)
                .map(ConsentHistory::choice).orElse(ConsentChoice.UNDECIDED);
    }

    public void requireFaqTransferConsent(Long userId) {
        var choice = faqTransferChoice(userId);
        if (!FAQ_OPENAI_TRANSFER.isCurrentAgreement(choice.status(), choice.documentVersion())) {
            throw new BusinessException(ErrorCode.FAQ_OPENAI_TRANSFER_CONSENT_REQUIRED);
        }
    }

    @Transactional
    public void changeFaqTransferConsent(Long userId, ConsentChoice.Action action, String version) {
        changeHistoryConsent(userId, FAQ_OPENAI_TRANSFER, action, version);
    }
    @Transactional
    public void changeHistoryConsent(Long userId, ConsentType type, ConsentChoice.Action action, String version) {
        changeHistoryConsent(userId, type, action, version, null, false);
    }

    private void changeHistoryConsent(Long userId, ConsentType type, ConsentChoice.Action action, String version,
                                      Long expectedId, boolean checkId) {
        if (!isHistoryBacked(type) || type.inactive() && action != WITHDRAW)
            throw new BusinessException(ErrorCode.INVALID_CONSENT_TYPE);
        lockMember(userId);
        var latest = type.semesterScoped()
                ? history.findFirstByUserIdAndConsentTypeAndScopeKeyOrderByIdDesc(userId, type, scope(type))
                : history.findFirstByUserIdAndConsentTypeOrderByIdDesc(userId, type);
        var previous = latest.map(ConsentHistory::choice).orElse(ConsentChoice.UNDECIDED);
        boolean checkRevision = checkId && (type.semesterScoped() || expectedId != null || action == AGREE);
        if (checkRevision && !Objects.equals(expectedId, latest.map(ConsentHistory::getId).orElse(null))) {
            if (action == WITHDRAW && previous.status() != AGREED) return;
            if (action == AGREE && previous.status() == AGREED && Objects.equals(version, previous.documentVersion())) return;
            throw new BusinessException(ErrorCode.CONSENT_STATE_CHANGED);
        }
        if (action == WITHDRAW) {
            if (previous.status() != AGREED) return;
            version = previous.documentVersion();
        } else if (action == AGREE) {
            validateVersion(type, version);
            if (previous.status() == AGREED && version.equals(previous.documentVersion())) return;
        } else if (action == DECLINE && previous.status() == ConsentChoice.Status.NOT_DECIDED && !type.inactive()) {
            validateVersion(type, version);
        } else {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        history.save(new ConsentHistory(userId, type, action, version, clock.instant(), scope(type)));
        if (action == WITHDRAW && type.semesterScoped()) effects.withdraw(userId, type);
    }

    @Transactional
    public void submitOnboarding(Long userId, boolean termsAgreed, String termsVersion,
                                 boolean profileAgreed, String profileVersion,
                                 Boolean aiAgreed, String aiVersion) {
        if (!profileAgreed) {
            throw new BusinessException(ErrorCode.PROFILE_CONSENT_REQUIRED);
        }
        if (!termsAgreed) throw new BusinessException(ErrorCode.TERMS_CONSENT_REQUIRED);
        if (!lockMember(userId).hasAgeConfirmation()) throw new BusinessException(ErrorCode.AGE_CONFIRMATION_REQUIRED);
        validateVersion(TERMS_OF_SERVICE, termsVersion);
        validateVersion(PROFILE_COLLECTION, profileVersion);
        var existing = consents.findById(userId);
        if (existing.isPresent()) {
            if (matchesFirstChoice(userId, TERMS_OF_SERVICE, AGREE, termsVersion)
                    && matchesFirstChoice(userId, PROFILE_COLLECTION, AGREE, profileVersion)) {
                return;
            }
            throw new BusinessException(ErrorCode.ONBOARDING_CONSENT_ALREADY_SUBMITTED);
        }

        var current = new PrivacyConsents(userId);
        Instant now = clock.instant();
        record(current, userId, TERMS_OF_SERVICE, AGREE, termsVersion, now);
        record(current, userId, PROFILE_COLLECTION, AGREE, profileVersion, now);
        consents.save(current);
    }

    @Transactional
    public void changeAiConsent(Long userId, ConsentChoice.Action action, String version) {
        if (action != WITHDRAW) throw new BusinessException(ErrorCode.INVALID_CONSENT_TYPE);
        lockMember(userId);
        consents.findById(userId).ifPresent(current -> withdraw(current, userId, AI_CERT_TRAINING));
    }

    // Internal operation for staff after processing a verified withdrawal request.
    @Transactional
    public void recordProfileWithdrawal(Long userId) {
        lockMember(userId);
        consents.findById(userId).ifPresent(current -> withdraw(current, userId, PROFILE_COLLECTION));
    }

    public void requireProfileConsent(Long userId) {
        boolean agreed = consents.findById(userId)
                .map(current -> current.choice(PROFILE_COLLECTION))
                .filter(choice -> PROFILE_COLLECTION.isCurrentAgreement(choice.status(), choice.documentVersion()))
                .isPresent();
        if (!agreed) {
            throw new BusinessException(ErrorCode.PROFILE_CONSENT_REQUIRED);
        }
    }

    @Transactional
    public void agreeRequiredConsent(Long userId, ConsentType type, ConsentChoice.Action action, String version) {
        if (type != TERMS_OF_SERVICE && type != PROFILE_COLLECTION) throw new BusinessException(ErrorCode.INVALID_CONSENT_TYPE);
        if (action == WITHDRAW) throw new BusinessException(ErrorCode.CONSENT_NOT_WITHDRAWABLE);
        if (action != AGREE) throw new BusinessException(ErrorCode.INVALID_INPUT);
        lockMember(userId);
        validateVersion(type, version);
        var current = consents.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PROFILE_CONSENT_REQUIRED));
        var previous = current.choice(type);
        if (previous.status() == ConsentChoice.Status.WITHDRAWN)
            throw new BusinessException(ErrorCode.CONSENT_REQUIRES_SUPPORT);
        if (previous.status() != AGREED || !version.equals(previous.documentVersion()))
            record(current, userId, type, AGREE, version, clock.instant());
    }

    public void requireRequiredConsents(Long userId) {
        var current = consents.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PROFILE_CONSENT_REQUIRED));
        var profile = current.choice(PROFILE_COLLECTION);
        if (!PROFILE_COLLECTION.isCurrentAgreement(profile.status(), profile.documentVersion()))
            throw new BusinessException(ErrorCode.PROFILE_CONSENT_REQUIRED);
        var terms = current.choice(TERMS_OF_SERVICE);
        boolean agreed = TERMS_OF_SERVICE.isCurrentAgreement(terms.status(), terms.documentVersion());
        if (!agreed) throw new BusinessException(ErrorCode.TERMS_CONSENT_REQUIRED);
    }

    private com.irummate.domain.user.entity.Users lockMember(Long userId) {
        var user = users.findByIdForUpdate(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        if (user.getStatus() == UserStatus.WITHDRAWN) {
            throw new BusinessException(ErrorCode.ACCOUNT_WITHDRAWN);
        }
        return user;
    }

    private boolean matchesFirstChoice(Long userId, ConsentType type, ConsentChoice.Action action, String version) {
        return history.findFirstByUserIdAndConsentTypeOrderByIdAsc(userId, type)
                .filter(entry -> entry.matches(action, version)).isPresent();
    }

    private void withdraw(PrivacyConsents current, Long userId, ConsentType type) {
        var previous = current.choice(type);
        if (previous.status() == AGREED) {
            record(current, userId, type, WITHDRAW, previous.documentVersion(), clock.instant());
        }
    }

    private void record(PrivacyConsents current, Long userId, ConsentType type,
                        ConsentChoice.Action action, String version, Instant at) {
        current.change(type, new ConsentChoice(action.status(), version, at));
        history.save(new ConsentHistory(userId, type, action, version, at));
    }

    private void validateVersion(ConsentType type, String version) {
        if (version == null || version.length() > 20 || !version.matches("[0-9]+(?:\\.[0-9]+)*")) {
            throw new BusinessException(ErrorCode.INVALID_DOCUMENT_VERSION);
        }
        if (!type.currentVersion().equals(version)) {
            throw new BusinessException(ErrorCode.CONSENT_VERSION_CONFLICT);
        }
    }

    private boolean isHistoryBacked(ConsentType type) {
        return switch (type) {
            case TERMS_OF_SERVICE, PROFILE_COLLECTION, AI_CERT_TRAINING, CONTACT_PROVISION -> false;
            default -> true;
        };
    }
}
