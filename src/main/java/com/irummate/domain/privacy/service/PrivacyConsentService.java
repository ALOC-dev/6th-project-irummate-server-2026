package com.irummate.domain.privacy.service;

import com.irummate.domain.privacy.dto.ConsentsResponse.ConsentView;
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
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import static com.irummate.domain.privacy.entity.ConsentChoice.Action.*;
import static com.irummate.domain.privacy.entity.ConsentChoice.Status.AGREED;
import static com.irummate.domain.privacy.entity.ConsentType.*;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PrivacyConsentService {
    private static final String PROFILE_DOCUMENT_VERSION = "1.0";
    private static final String AI_DOCUMENT_VERSION = "1.0";
    private static final String FAQ_TRANSFER_DOCUMENT_VERSION = "1.0";

    private final UsersRepository users;
    private final PrivacyConsentsRepository consents;
    private final ConsentHistoryRepository history;
    private final Clock clock;

    public List<ConsentView> findMyConsents(Long userId) {
        var current = consents.findById(userId).orElseGet(() -> new PrivacyConsents(userId));
        return Arrays.stream(ConsentType.values()).map(type -> {
            var choice = isHistoryBacked(type) ? historyChoice(userId, type) : current.choice(type);
            return new ConsentView(type, type == TERMS_OF_SERVICE || type == PROFILE_COLLECTION, choice.status().name(),
                    choice.documentVersion(), currentVersion(type), choice.updatedAt());
        }).toList();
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
        if (choice.status() != AGREED || !FAQ_TRANSFER_DOCUMENT_VERSION.equals(choice.documentVersion())) {
            throw new BusinessException(ErrorCode.FAQ_OPENAI_TRANSFER_CONSENT_REQUIRED);
        }
    }

    @Transactional
    public void changeFaqTransferConsent(Long userId, ConsentChoice.Action action, String version) {
        changeHistoryConsent(userId, FAQ_OPENAI_TRANSFER, action, version);
    }
    @Transactional
    public void changeHistoryConsent(Long userId, ConsentType type, ConsentChoice.Action action, String version) {
        lockMember(userId);
        var previous = historyChoice(userId, type);
        if (action == WITHDRAW) {
            if (previous.status() != AGREED) return;
            version = previous.documentVersion();
        } else if (action == AGREE) {
            validateVersion(type, version);
            if (previous.status() == AGREED && version.equals(previous.documentVersion())) return;
        } else {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        history.save(new ConsentHistory(userId, type, action, version, clock.instant()));
    }

    @Transactional
    public void submitOnboarding(Long userId, boolean termsAgreed, String termsVersion,
                                 boolean profileAgreed, String profileVersion,
                                 Boolean aiAgreed, String aiVersion) {
        if (!profileAgreed) {
            throw new BusinessException(ErrorCode.PROFILE_CONSENT_REQUIRED);
        }
        if (!termsAgreed) throw new BusinessException(ErrorCode.TERMS_CONSENT_REQUIRED);
        lockMember(userId);
        ConsentChoice.Action aiAction = aiAgreed == null ? null : (aiAgreed ? AGREE : DECLINE);
        var existing = consents.findById(userId);
        if (existing.isPresent()) {
            if (matchesFirstChoice(userId, TERMS_OF_SERVICE, AGREE, termsVersion)
                    && matchesFirstChoice(userId, PROFILE_COLLECTION, AGREE, profileVersion)
                    && (aiAction == null || matchesFirstChoice(userId, AI_CERT_TRAINING, aiAction, aiVersion))) {
                return;
            }
            throw new BusinessException(ErrorCode.ONBOARDING_CONSENT_ALREADY_SUBMITTED);
        }

        validateVersion(TERMS_OF_SERVICE, termsVersion);
        validateVersion(PROFILE_COLLECTION, profileVersion);
        if (aiAgreed != null) validateVersion(AI_CERT_TRAINING, aiVersion);
        var current = new PrivacyConsents(userId);
        Instant now = clock.instant();
        record(current, userId, TERMS_OF_SERVICE, AGREE, termsVersion, now);
        record(current, userId, PROFILE_COLLECTION, AGREE, profileVersion, now);
        if (aiAgreed != null) record(current, userId, AI_CERT_TRAINING, aiAction, aiVersion, now);
        consents.save(current);
    }

    @Transactional
    public void changeAiConsent(Long userId, ConsentChoice.Action action, String version) {
        lockMember(userId);
        if (action == AGREE) {
            validateVersion(AI_CERT_TRAINING, version);
        }
        var current = consents.findById(userId).orElse(null);
        if (current == null) {
            if (action == WITHDRAW) {
                return;
            }
            throw new BusinessException(ErrorCode.PROFILE_CONSENT_REQUIRED);
        }
        var previous = current.choice(AI_CERT_TRAINING);
        if (action == WITHDRAW) {
            withdraw(current, userId, AI_CERT_TRAINING);
        } else if (previous.status() != AGREED || !version.equals(previous.documentVersion())) {
            record(current, userId, AI_CERT_TRAINING, AGREE, version, clock.instant());
        }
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
                .filter(choice -> choice.status() == AGREED)
                .filter(choice -> PROFILE_DOCUMENT_VERSION.equals(choice.documentVersion()))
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
        requireProfileConsent(userId);
        boolean agreed = consents.findById(userId).map(c -> c.choice(TERMS_OF_SERVICE))
                .filter(c -> c.status() == AGREED && currentVersion(TERMS_OF_SERVICE).equals(c.documentVersion()))
                .isPresent();
        if (!agreed) throw new BusinessException(ErrorCode.TERMS_CONSENT_REQUIRED);
    }

    private void lockMember(Long userId) {
        var user = users.findByIdForUpdate(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        if (user.getStatus() == UserStatus.WITHDRAWN) {
            throw new BusinessException(ErrorCode.ACCOUNT_WITHDRAWN);
        }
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
        if (!currentVersion(type).equals(version)) {
            throw new BusinessException(ErrorCode.CONSENT_VERSION_CONFLICT);
        }
    }

    private String currentVersion(ConsentType type) {
        return switch (type) {
            case TERMS_OF_SERVICE -> "1.0";
            case PROFILE_COLLECTION -> PROFILE_DOCUMENT_VERSION;
            case AI_CERT_TRAINING -> AI_DOCUMENT_VERSION;
            case FAQ_OPENAI_TRANSFER, CERTIFICATION_COLLECTION, SURVEY_COLLECTION, MATCH_PROFILE_PROVISION, APPLE_LOGIN_TRANSFER, PUSH_TRANSFER -> "1.0";
        };
    }
    private boolean isHistoryBacked(ConsentType type) { return type == FAQ_OPENAI_TRANSFER || type.ordinal() >= CERTIFICATION_COLLECTION.ordinal(); }
}
