package com.marketai.card.rewards.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * A reward currency as one issuer runs it for a family of cards (HDFC Regalia Gold Reward Points,
 * IndusInd Tiger Reward Points...). Redemption options and earn rules hang off the program key.
 */
@Entity
@Table(name = "reward_program")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class RewardProgram {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "program_key", nullable = false, length = 60, unique = true)
    private String programKey;

    @Column(name = "program_name", nullable = false, length = 160)
    private String programName;

    @Column(name = "currency_name", nullable = false, length = 60)
    private String currencyName;

    @Column(nullable = false, length = 60)
    private String issuer;

    /** Comma-separated lower-case fragments; any one found in the card's issuer or name ties the card to this issuer. */
    @Column(name = "issuer_keywords", nullable = false, length = 200)
    private String issuerKeywords;

    /** Comma-separated fragments that pick out this program's cards by name. Blank = no explicit match. */
    @Column(name = "name_keywords", length = 300)
    private String nameKeywords;

    /** A card whose name contains any of these is never matched, even by issuer. */
    @Column(name = "exclude_keywords", length = 300)
    private String excludeKeywords;

    /** Programs sharing a group are variants of one issuer line-up (e.g. INDUSIND). */
    @Column(name = "variant_group", length = 40)
    private String variantGroup;

    /** May be assumed for a card of this issuer when its variant cannot be told from its name. */
    @Column(name = "group_default", nullable = false)
    private boolean groupDefault;

    /** Points are cash-denominated (1 point = a rupee-like unit) rather than a loyalty currency. */
    @Column(name = "cashback_like", nullable = false)
    private boolean cashbackLike;

    @Column(name = "expiry_months")
    private Integer expiryMonths;

    @Enumerated(EnumType.STRING)
    @Column(name = "verification_status", nullable = false, length = 40)
    private RewardDataStatus verificationStatus;

    @Column(name = "source_url", length = 600)
    private String sourceUrl;

    @Column(name = "last_verified_at")
    private LocalDate lastVerifiedAt;

    @Column(length = 2000)
    private String notes;

    /** SEED, PIPELINE or MANUAL. Only SEED rows are rewritten when the bundled seed data is revised. */
    @Column(name = "data_source", nullable = false, length = 20)
    private String dataSource;

    @Column(name = "seed_revision", nullable = false)
    private int seedRevision;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist @PreUpdate
    void touch() { updatedAt = LocalDateTime.now(); }
}
