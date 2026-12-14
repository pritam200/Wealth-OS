package com.marketai.card.rewards.spi;

import java.util.Collection;

/**
 * A source of reward-programme data: redemption routes, earn rules and transfer partners.
 *
 * <p>The valuation never reads the tables directly; it asks every registered provider and merges
 * the answers, so a second source can refine the data without touching the engine. The bundled
 * {@code DbRedemptionOptionProvider} serves the seeded and stored rows. The scheduled
 * card-benefit refresh pipeline should either (a) write its findings through
 * {@code RewardDataUpsertService}, which stamps the rows PIPELINE and protects them from being
 * overwritten by seed revisions, or (b) register its own provider (annotate it with
 * {@code @Order} higher than the DB provider) that derives program views from {@code card_benefit}.
 * Where two providers return the same program, option or rule key, the later-ordered one wins.
 */
public interface RedemptionOptionProvider {

    /** Short name used in diagnostics. */
    String sourceName();

    /** Programmes this provider has data for. A provider may return a subset of a programme's options. */
    Collection<RewardProgramView> programs();

    /** Transfer partners and their assumed rupee-per-unit values. */
    Collection<TransferPartnerView> partners();
}
