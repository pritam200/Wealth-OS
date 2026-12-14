package com.marketai.mf.service;

import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Finds the mutual fund a user already holds that a document's scheme name refers to.
 *
 * <p>Fund houses, banks and registrars each spell a scheme their own way, and the AMFI name is
 * only one of them: "HDFC Flexi Cap Fund DP Growth" on a bank statement is the "HDFC Flexi Cap
 * Fund - Direct Plan - Growth Option" the CAS loaded. Booking under the name-derived symbol made a
 * redemption fail with "no matching holding" and a purchase start a second holding of the same fund.
 *
 * <p>Deliberately conservative: the answer is a holding only when exactly one fits. An ISIN settles
 * it outright; otherwise the name must fit one holding better than any other, and a folio, when the
 * document states one, must be one the holding carries.
 */
@Service
@RequiredArgsConstructor
public class HeldFundResolver {

    public record Held(Portfolio portfolio, Holding holding) { }

    private final PortfolioRepository portfolioRepository;
    private final HoldingRepository holdingRepository;
    private final MfSchemeLinkService schemeLinks;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.learning.InstrumentAliasService aliases;

    public Optional<Held> find(Long userId, String fundName, String folio, String isin) {
        return find(userId, fundName, folio, isin, null);
    }

    /**
     * @param statedNav the NAV the document prints, when it does: it tells a Direct plan from a
     *                  Regular one when the name states neither
     */
    @Transactional(readOnly = true)
    public Optional<Held> find(Long userId, String fundName, String folio, String isin, java.math.BigDecimal statedNav) {
        Optional<Held> found = findCandidate(userId, fundName, folio, isin);
        if (found.isEmpty() || schemeLinks.statesPlan(fundName) || !schemeLinks.statesPlan(found.get().holding().getName())) return found;
        // The text names no plan but the holding does: a Regular and a Direct plan of one fund are
        // different schemes, so the published code, when it can be settled, must be this holding's.
        String heldCode = found.get().holding().getAmfiSchemeCode();
        Optional<String> code = schemeLinks.resolveSchemeCodeByFundName(fundName, statedNav);
        if (heldCode != null && code.isPresent() && !heldCode.equals(code.get())) return Optional.empty();
        return found;
    }

    private Optional<Held> findCandidate(Long userId, String fundName, String folio, String isin) {
        List<Held> all = new ArrayList<>();
        for (Portfolio p : portfolioRepository.findByUserIdOrderByIdAsc(userId)) {
            for (Holding h : holdingRepository.findByPortfolioId(p.getId())) {
                if (h.getSymbol() != null && h.getSymbol().endsWith(".MF")) all.add(new Held(p, h));
            }
        }
        if (all.isEmpty()) return Optional.empty();

        // A spelling the person has already settled names its holding outright.
        if (aliases != null) {
            Optional<com.marketai.learning.InstrumentAlias> alias = aliases.lookup(userId, com.marketai.learning.InstrumentAlias.Kind.SCHEME, fundName, folio);
            if (alias.isPresent()) {
                com.marketai.learning.InstrumentAlias a = alias.get();
                List<Held> named = all.stream().filter(x -> a.getResolvedName() != null && a.getResolvedName().equalsIgnoreCase(x.holding().getName())
                    || a.getIsin() != null && a.getIsin().equalsIgnoreCase(x.holding().getIsin())
                    || a.getResolvedCode() != null && a.getResolvedCode().equals(x.holding().getAmfiSchemeCode())).toList();
                if (named.size() == 1) return Optional.of(named.get(0));
            }
        }

        if (isin != null && !isin.isBlank()) {
            List<Held> byIsin = all.stream().filter(x -> isin.trim().equalsIgnoreCase(x.holding().getIsin())).toList();
            if (byIsin.size() == 1) return Optional.of(byIsin.get(0));
        }
        List<Holding> ranked = schemeLinks.matchHeld(all.stream().map(Held::holding).toList(), fundName);
        if (ranked.isEmpty()) return Optional.empty();

        List<Held> candidates = new ArrayList<>();
        for (Holding h : ranked) for (Held x : all) if (x.holding().getId().equals(h.getId())) candidates.add(x);
        if (folio != null && !folio.isBlank() && candidates.size() > 1) {
            List<Held> sameFolio = candidates.stream().filter(x -> carriesFolio(x.holding(), folio)).toList();
            if (!sameFolio.isEmpty()) candidates = sameFolio;
        }
        if (candidates.size() == 1) return Optional.of(candidates.get(0));
        // Several fit: the first stands only when it fits strictly better than the next one,
        // which matchHeld expresses by order — so compare the plan the text states.
        Holding first = candidates.get(0).holding();
        Holding second = candidates.get(1).holding();
        if (schemeLinks.statesPlan(fundName)) return Optional.empty();
        boolean firstStatesNone = !schemeLinks.statesPlan(first.getName());
        boolean secondStatesNone = !schemeLinks.statesPlan(second.getName());
        return firstStatesNone && !secondStatesNone ? Optional.of(candidates.get(0)) : Optional.empty();
    }

    /** A holding's folio field lists every folio the fund is held under, e.g. "44403217/61,44442492/91". */
    static boolean carriesFolio(Holding h, String folio) {
        if (h.getFolio() == null || folio == null) return false;
        String want = folio.replaceAll("[^A-Za-z0-9]", "").toLowerCase();
        if (want.isEmpty()) return false;
        for (String have : h.getFolio().split(",")) {
            String bare = have.replaceAll("[^A-Za-z0-9]", "").toLowerCase();
            if (bare.startsWith(want) || want.startsWith(bare) || bare.endsWith(want)) return true;
        }
        return false;
    }
}
