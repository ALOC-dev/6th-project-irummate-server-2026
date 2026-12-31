package com.irummate.domain.privacy.service;
import com.irummate.domain.certification.repository.CertificationRepository;
import com.irummate.domain.matching.entity.MatchRequests;
import com.irummate.domain.matching.repository.MatchRepository;
import com.irummate.domain.matching.service.MatchingPeriodProvider;
import com.irummate.domain.privacy.dto.ConsentRequests.ChangeRequest;
import com.irummate.domain.privacy.dto.ConsentsResponse.ContactContext;
import com.irummate.domain.privacy.entity.ConsentHistory;
import com.irummate.domain.privacy.repository.ConsentHistoryRepository;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.util.HashIdsUtils;
import com.irummate.global.util.SemesterUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import static com.irummate.domain.privacy.entity.ConsentChoice.Action.*;
import static com.irummate.domain.privacy.entity.ConsentChoice.Status.AGREED;
import static com.irummate.domain.privacy.entity.ConsentType.*;

@Service
@RequiredArgsConstructor
public class ContactConsentService {
    private final MatchRepository matches;
    private final UsersRepository users;
    private final ConsentHistoryRepository history;
    private final CertificationRepository certifications;
    private final MatchingPeriodProvider periods;
    private final com.irummate.domain.block.repository.UserBlockRepository blocks;
    private final HashIdsUtils ids;
    private final Clock clock;
    private final ConsentEffects effects;

    private String scope(MatchRequests pair) {
        return pair.getPairRef() + "/" + pair.getContactRevision();
    }

    private boolean agreed(ConsentHistory h) {
        return h != null && h.getConsentType().isCurrentAgreement(h.choice().status(), h.choice().documentVersion());
    }

    private ConsentHistory decision(Long userId, String scope) {
        return history.findFirstByUserIdAndConsentTypeAndScopeKeyOrderByIdDesc(userId, CONTACT_PROVISION, scope)
                .orElse(null);
    }

    private Users partner(MatchRequests pair, Long actor) {
        if (actor.equals(pair.getUserLow().getId())) return pair.getUserHigh();
        if (actor.equals(pair.getUserHigh().getId())) return pair.getUserLow();
        throw new BusinessException(ErrorCode.NOT_MATCH_PARTICIPANT);
    }

    private boolean eligible(MatchRequests pair) {
        var now = LocalDateTime.now(clock);
        var semester = SemesterUtils.currentSemester(clock);
        var low = pair.getUserLow();
        var high = pair.getUserHigh();
        return Boolean.TRUE.equals(pair.getActivePair()) && pair.isConfirmed() && semester.equals(pair.getConfirmedSemester())
                && low.getStatus() == UserStatus.ACTIVE && high.getStatus() == UserStatus.ACTIVE
                && low.getUserDetails() != null && high.getUserDetails() != null
                && !blocks.existsBetween(low.getId(), high.getId())
                && periods.getRequired().isMatchOpen(now)
                && certifications.existsApprovedCertification(low.getId(), semester, now)
                && certifications.existsApprovedCertification(high.getId(), semester, now);
    }

    public List<ContactContext> contexts(Long actor) {
        return matches.findConfirmedPairs(actor, SemesterUtils.currentSemester(clock)).stream().map(pair -> {
            var other = partner(pair, actor);
            var mine = decision(actor, scope(pair));
            boolean allowed = eligible(pair);
            var details = allowed ? users.findById(actor).orElseThrow().getUserDetails() : null;
            return new ContactContext(pair.getPairRef(), pair.getContactRevision(), pair.getConfirmedSemester(),
                    allowed ? ids.encode(other.getId()) : null, allowed ? other.getNickname() : null,
                    allowed ? details.getRealName() : null, allowed ? details.getPhoneNumber() : null,
                    mine == null ? "NOT_DECIDED" : mine.choice().status().name(), mine == null ? null : mine.getId(),
                    allowed && agreed(mine) && agreed(decision(other.getId(), scope(pair))), allowed);
        }).toList();
    }

    private MatchRequests locked(Long actor, UUID ref, Long revision) {
        if (ref == null || revision == null) throw new BusinessException(ErrorCode.INVALID_INPUT);
        var participants = matches.findParticipants(ref).orElseThrow(() -> new BusinessException(ErrorCode.CONTACT_UNAVAILABLE));
        if (!actor.equals(participants.getLow()) && !actor.equals(participants.getHigh()))
            throw new BusinessException(ErrorCode.NOT_MATCH_PARTICIPANT);
        users.findByIdForUpdate(participants.getLow()).orElseThrow();
        users.findByIdForUpdate(participants.getHigh()).orElseThrow();
        var pair = matches.findByPairRef(ref).orElseThrow(() -> new BusinessException(ErrorCode.CONTACT_UNAVAILABLE));
        if (!Objects.equals(revision, pair.getContactRevision())) throw new BusinessException(ErrorCode.CONSENT_STATE_CHANGED);
        return pair;
    }

    @Transactional
    public void change(Long actor, ChangeRequest request) {
        var pair = locked(actor, request.pairRef(), request.revision());
        var previous = decision(actor, scope(pair));
        var action = request.action();
        if (action == WITHDRAW && (previous == null || previous.choice().status() != AGREED)) return;
        if (action == AGREE) {
            if (!CONTACT_PROVISION.currentVersion().equals(request.documentVersion()))
                throw new BusinessException(ErrorCode.CONSENT_VERSION_CONFLICT);
            if (!eligible(pair)) throw new BusinessException(ErrorCode.CONTACT_UNAVAILABLE);
            if (agreed(previous)) return;
        } else if (action != WITHDRAW) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        if (!Objects.equals(request.expectedDecisionId(), previous == null ? null : previous.getId()))
            throw new BusinessException(ErrorCode.CONSENT_STATE_CHANGED);
        String version = action == WITHDRAW ? previous.choice().documentVersion() : CONTACT_PROVISION.currentVersion();
        history.save(new ConsentHistory(actor, CONTACT_PROVISION, action, version,
                clock.instant(), scope(pair)));
    }

    @Transactional
    public Users authorize(Long actor, Long receiver) {
        var participants = matches.findPairIdentity(Math.min(actor, receiver), Math.max(actor, receiver))
                .orElseThrow(() -> new BusinessException(ErrorCode.CONTACT_UNAVAILABLE));
        var pair = locked(actor, participants.getRef(), participants.getRevision());
        var other = partner(pair, actor);
        var mine = decision(actor, scope(pair));
        var theirs = decision(receiver, scope(pair));
        if (!receiver.equals(other.getId()) || !eligible(pair) || !agreed(mine) || !agreed(theirs))
            throw new BusinessException(ErrorCode.CONTACT_UNAVAILABLE);
        effects.recordProvision(receiver, actor, CONTACT_PROVISION, theirs.getId(), scope(pair));
        return other;
    }
}
