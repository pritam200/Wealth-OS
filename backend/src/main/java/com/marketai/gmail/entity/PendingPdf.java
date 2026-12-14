package com.marketai.gmail.entity;

import lombok.*;
import jakarta.persistence.*;
import java.time.LocalDateTime;

/**
 * A financial-looking email that carried a password-protected (or otherwise unread) PDF
 * attachment and produced no imported transactions from its body text — instead of silently
 * dropping it, it's queued here so the user can supply the password once. On successful
 * unlock the password is saved (encrypted, see SavedPdfPassword) per sender/provider so future
 * statements from the same institution unlock automatically without asking again.
 */
@Entity
@Table(name = "pending_pdfs",
       uniqueConstraints = @UniqueConstraint(columnNames = {"user_id", "gmail_message_id", "attachment_id"}),
       indexes = {
           @Index(name = "idx_ppdf_user_status", columnList = "user_id, status"),
           @Index(name = "idx_ppdf_user_content", columnList = "user_id, content_hash")
       })
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class PendingPdf {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "gmail_message_id", nullable = false)
    private String gmailMessageId;

    @Column(name = "attachment_id", nullable = false, length = 500)
    private String attachmentId;

    private String filename;
    private String sender;

    @Column(length = 500)
    private String subject;

    // Normalized sender domain (e.g. "mstock.com") — the key used to look up/save a
    // reusable password, since a given institution's statements always come from the
    // same domain even when the account holder differs.
    @Column(length = 200)
    private String providerKey;

    // What last read the document: "rules" for a fixed parser, else the model's provider. A
    // contract note the model read is read once more when a fixed parser comes to cover it.
    @Column(name = "read_by", length = 40)
    private String readBy;

    // Best-effort guess from the subject line (see SubjectPatternStage), one of
    // com.marketai.document.classify.DocTypes, or null when unclassifiable. Lets password
    // learning distinguish "this is a card-statement password" from "this is a bank-statement
    // password" for the same sender domain, instead of treating every statement from an
    // institution as needing the same password.
    @Column(name = "document_type", length = 40)
    private String documentType;

    // Best-effort guess at the password format, extracted from the email body (e.g. "PAN
    // (uppercase) + Date of Birth DDMMYYYY"). Null when it can't be determined — shown to
    // the user as "format unknown" rather than silently omitted.
    @Column(length = 300)
    private String passwordHint;

    /**
     * SHA-256 of the decrypted document bytes — the attachment's content identity.
     *
     * <p>The table's unique constraint is (user, gmail_message_id, attachment_id), which only
     * catches the same attachment on the same message. It does not catch the same statement
     * arriving as a forward (new message id), re-sent by the provider, or attached to two
     * threads — and Gmail is documented to return a different attachment_id for the same
     * physical attachment across fetches, which is why the lookup code had already fallen back
     * to matching on filename. Filename is no better: providers name statements
     * "Statement.pdf" every month.
     *
     * <p>Content hashing is the only identifier that survives all of those, so a document that
     * has already been parsed is recognised as DUPLICATE_DOCUMENT rather than re-imported.
     *
     * <p>Nullable: rows created before this column existed, and rows still locked (bytes never
     * successfully decrypted), legitimately have no hash.
     */
    @Column(name = "content_hash", length = 64)
    private String contentHash;

    @Builder.Default
    @Column(length = 20)
    private String status = "NEEDS_PASSWORD"; // NEEDS_PASSWORD | PASSWORD_FAILED | IMPORTED | FAILED | NEEDS_OCR | DUPLICATE_DOCUMENT | DISMISSED | FAMILY_HELD

    /** SELF, FAMILY or UNKNOWN (see com.marketai.gmail.holder.StatementHolderDetector); null until detected. */
    @Column(name = "holder_role", length = 10)
    private String holderRole;

    /** Per-user hash of the addressee's normalised name; the name itself is not stored. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "holder_name_hash", length = 64)
    private String holderNameHash;

    /** What a saved password for this statement is keyed on together with the sender ("name:…", "acct:9546"). */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "holder_key", length = 80)
    private String holderKey;

    /** A family member's first name, for display; null for the user's own statements. */
    @Column(name = "holder_first_name", length = 60)
    private String holderFirstName;

    /** Visible last digits (up to 4) of the account or folio the email names. */
    @Column(name = "holder_account_tail", length = 8)
    private String holderAccountTail;

    /** The com.marketai.identity.service.StatementPasswordRule the email states (or the issuer's, as a fallback). */
    @Column(name = "password_rule", length = 30)
    private String passwordRule;

    /** A second rule the same email allows, or null. */
    @Column(name = "password_rule_alt", length = 30)
    private String passwordRuleAlt;

    /** When the candidates the rule allows were last tried, so each is tried once until the data behind it changes. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "rule_attempted_at")
    private LocalDateTime ruleAttemptedAt;

    @Column(length = 500)
    private String resultSummary;

    // Per-step pipeline trace stored as JSON array — each element is a step object with
    // {step, status, detail}. Updated by PdfImportService.attemptUnlock() so the Contract
    // Note Debug View can show exactly where the pipeline succeeded or failed.
    @Column(columnDefinition = "TEXT")
    private String pipelineSteps;

    private Integer tradesExtracted;
    private Integer tradesImported;

    /** What the statement produced, line by line. */
    @Embedded
    private DocumentCounts counts;

    @Column(columnDefinition = "TEXT")
    private String textSnippet;

    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();

    private LocalDateTime unlockedAt;

    /**
     * Why a PASSWORD_FAILED statement is still locked (WRONG_PASSWORD, ENCRYPTION_KEY_CHANGED,
     * ENCRYPTION_KEY_TEMPORARY, IDENTITY_MISSING, FORMAT_UNKNOWN); null for any other status.
     */
    @com.fasterxml.jackson.annotation.JsonProperty("failureCode")
    public String getFailureCode() {
        return com.marketai.gmail.service.PdfLockFailure.codeOf(status, resultSummary);
    }

    /** The password instruction the email gives, worded for whoever the statement belongs to; null when no rule is known. */
    @com.fasterxml.jackson.annotation.JsonProperty("passwordRuleHint")
    public String getPasswordRuleHint() {
        var rule = com.marketai.identity.service.StatementPasswordRule.parse(passwordRule);
        if (rule == null) return null;
        String issuer = providerKey == null ? null
            : com.marketai.document.classify.IssuerDomainRegistry.issuerFor(providerKey).orElse(null);
        return com.marketai.identity.service.PasswordRuleHints.describe(rule,
            com.marketai.identity.service.StatementPasswordRule.parse(passwordRuleAlt),
            !"FAMILY".equals(holderRole), holderFirstName, issuer, holderAccountTail);
    }
}
