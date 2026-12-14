package com.marketai.learning;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Spellings a person has resolved, remembered per user. Looked up before the AMFI or stock-master match; an
 * alias never overrides an ISIN the document itself states. A different answer for the same spelling replaces
 * the old one (and starts counting again); a revoked alias stops applying until someone resolves it again.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class InstrumentAliasService {

    private final InstrumentAliasRepository repo;

    public static String norm(String name) {
        if (name == null) return "";
        String n = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9&]+", " ").trim().replaceAll("\\s+", " ");
        return n.length() > 200 ? n.substring(0, 200) : n;
    }

    static String folioKey(String folio) {
        if (folio == null) return "";
        String f = folio.replaceAll("[^0-9A-Za-z]", "");
        return f.length() > 4 ? f.substring(f.length() - 4) : f;
    }

    /** @return true when this changed what an alias says (new, different target, or revived) */
    @Transactional
    public boolean learn(Long userId, InstrumentAlias.Kind kind, String rawName, String folio, String code, String isin,
                         String resolvedName, Long sourceItemId) {
        String raw = norm(rawName);
        if (userId == null || raw.length() < 3 || (code == null || code.isBlank()) && (isin == null || isin.isBlank())) return false;
        if (raw.equals(norm(resolvedName))) return false;
        String fk = folioKey(folio);
        LocalDateTime now = LocalDateTime.now();
        InstrumentAlias a = repo.findByUserIdAndKindAndRawNameNormAndFolioKey(userId, kind, raw, fk).orElse(null);
        if (a == null) {
            repo.save(InstrumentAlias.builder().userId(userId).kind(kind).rawNameNorm(raw).folio(fk.isEmpty() ? null : fk).folioKey(fk)
                .resolvedCode(code).isin(isin).resolvedName(trim(resolvedName, 200)).sourceReviewItemId(sourceItemId)
                .confidence(BigDecimal.ONE).confirmCount(1).status(LearningStatus.ACTIVE).createdAt(now).updatedAt(now).build());
            log.info("Learned {} alias for user {}", kind, userId);
            return true;
        }
        boolean same = eq(a.getResolvedCode(), code) && eq(a.getIsin(), isin);
        boolean changed = !same || a.getStatus() != LearningStatus.ACTIVE;
        if (same) {
            a.setConfirmCount(a.getConfirmCount() + 1);
        } else {
            a.setResolvedCode(code);
            a.setIsin(isin);
            a.setResolvedName(trim(resolvedName, 200));
            a.setConfirmCount(1);
        }
        a.setStatus(LearningStatus.ACTIVE);
        a.setSourceReviewItemId(sourceItemId != null ? sourceItemId : a.getSourceReviewItemId());
        a.setUpdatedAt(now);
        repo.save(a);
        return changed;
    }

    /** The active alias for a spelling: one stated for this folio first, then one that holds for any folio. */
    public Optional<InstrumentAlias> lookup(Long userId, InstrumentAlias.Kind kind, String rawName, String folio) {
        if (userId == null) return Optional.empty();
        String raw = norm(rawName);
        if (raw.isEmpty()) return Optional.empty();
        String fk = folioKey(folio);
        if (!fk.isEmpty()) {
            Optional<InstrumentAlias> specific = repo.findByUserIdAndKindAndRawNameNormAndFolioKey(userId, kind, raw, fk)
                .filter(a -> a.getStatus() == LearningStatus.ACTIVE);
            if (specific.isPresent()) return specific;
        }
        return repo.findByUserIdAndKindAndRawNameNormAndFolioKey(userId, kind, raw, "").filter(a -> a.getStatus() == LearningStatus.ACTIVE);
    }

    public List<InstrumentAlias> list(Long userId) { return repo.findByUserIdOrderByUpdatedAtDesc(userId); }

    @Transactional
    public boolean setStatus(Long userId, Long id, LearningStatus status) {
        return repo.findByIdAndUserId(id, userId).map(a -> {
            a.setStatus(status);
            a.setUpdatedAt(LocalDateTime.now());
            repo.save(a);
            return true;
        }).orElse(false);
    }

    private static boolean eq(String a, String b) {
        return (a == null ? "" : a).equalsIgnoreCase(b == null ? "" : b);
    }

    private static String trim(String s, int max) { return s == null || s.length() <= max ? s : s.substring(0, max); }
}
