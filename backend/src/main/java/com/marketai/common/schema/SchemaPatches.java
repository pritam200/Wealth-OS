package com.marketai.common.schema;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.List;

/**
 * Schema changes Hibernate's {@code ddl-auto: update} cannot make on an existing PostgreSQL
 * database: it adds tables and columns, but never widens a column, relaxes NOT NULL, or rewrites
 * the check constraint it generated for an enum column — so a new enum value fails every insert
 * on a database created before the value existed.
 *
 * <p>Runs once the entity manager has applied its own update. Every statement is idempotent and
 * safe to re-run on every start. Skipped on anything other than PostgreSQL (the H2 test database
 * is created fresh from the entities).
 */
@Slf4j
@Component
@DependsOn("entityManagerFactory")
@RequiredArgsConstructor
public class SchemaPatches {

    static final List<String> POSTGRES = List.of(
        // Sync job outcomes PARTIAL_SUCCESS / RECONCILIATION_REQUIRED
        "ALTER TABLE sync_jobs ALTER COLUMN status TYPE varchar(30)",
        "ALTER TABLE sync_jobs DROP CONSTRAINT IF EXISTS sync_jobs_status_check",
        // Decrypted statement text (PAN, account numbers) is no longer kept
        "UPDATE pending_pdfs SET text_snippet = NULL WHERE text_snippet IS NOT NULL",
        // Plan-match evidence is derived (it can be re-matched at any time), so duplicate rows
        // from concurrent plan reads are removed before the uniqueness the entity declares is
        // enforced. Hibernate only adds a unique constraint when creating the table.
        "DELETE FROM investment_reconciliations a USING investment_reconciliations b "
            + "WHERE a.id > b.id AND a.source_kind = b.source_kind AND a.source_ref = b.source_ref",
        "CREATE UNIQUE INDEX IF NOT EXISTS uq_investment_reconciliation_source "
            + "ON investment_reconciliations (source_kind, source_ref)",

        // Expenses/incomes were unique per email, so every line of a statement after the first
        // failed to insert. The key is now the email plus the line's fingerprint (declared on the
        // entities); the old constraint is dropped.
        "ALTER TABLE expenses DROP CONSTRAINT IF EXISTS uq_expense_user_source_email",
        "DROP INDEX IF EXISTS uq_expense_user_source_email",
        "ALTER TABLE incomes DROP CONSTRAINT IF EXISTS uq_income_user_source_email",
        "DROP INDEX IF EXISTS uq_income_user_source_email",
        "CREATE UNIQUE INDEX IF NOT EXISTS uq_expense_user_source_line "
            + "ON expenses (user_id, source_email_id, source_fingerprint)",
        "CREATE UNIQUE INDEX IF NOT EXISTS uq_income_user_source_line "
            + "ON incomes (user_id, source_email_id, source_fingerprint)",

        // One rent row per schedule per month. Duplicate unpaid placeholders (written by
        // concurrent page loads) are derived and removed; a second *paid* row for the same
        // schedule and month is kept as a one-off payment (schedule_id cleared), never deleted.
        "DELETE FROM rents a USING rents b WHERE a.id <> b.id AND a.user_id = b.user_id "
            + "AND a.schedule_id = b.schedule_id AND a.rent_month = b.rent_month AND a.paid_date IS NULL "
            + "AND (b.paid_date IS NOT NULL OR b.id < a.id)",
        "UPDATE rents a SET schedule_id = NULL FROM rents b WHERE a.id > b.id AND a.user_id = b.user_id "
            + "AND a.schedule_id = b.schedule_id AND a.rent_month = b.rent_month",
        "CREATE UNIQUE INDEX IF NOT EXISTS uq_rent_schedule_month ON rents (user_id, schedule_id, rent_month)",

        // A statement's closing balance is recorded once per folio/scheme/date; every resync used
        // to append another copy. The copies are identical readings of the same statement.
        "DELETE FROM cas_balance_snapshots a USING cas_balance_snapshots b WHERE a.id > b.id "
            + "AND a.user_id = b.user_id AND a.folio = b.folio "
            + "AND COALESCE(a.scheme_code, '') = COALESCE(b.scheme_code, '') AND a.as_of_date = b.as_of_date",
        "CREATE UNIQUE INDEX IF NOT EXISTS uq_cas_balance_statement "
            + "ON cas_balance_snapshots (user_id, folio, COALESCE(scheme_code, ''), as_of_date)",

        // Before 2026-09-30, accepting a review item queued as UNKNOWN booked nothing, and the
        // email was then treated as resolved — so the transaction was lost. Those emails are
        // marked for re-reading (lines already booked are recognised and not booked twice) and
        // the items go back to the queue. Limited to decisions made before the fix, so it
        // applies once.
        "UPDATE processed_emails p SET status = 'FAILED', "
            + "result_summary = 'Re-read: an earlier review approval of this email recorded nothing' "
            + "FROM email_review_items r WHERE r.user_id = p.user_id AND r.gmail_message_id = p.gmail_message_id "
            + "AND r.status = 'ACCEPTED' AND r.parsed_payload IS NULL AND (r.proposed_type IS NULL OR r.proposed_type = 'UNKNOWN') AND r.resolved_at < TIMESTAMP '2026-09-30 00:00:00'",
        "UPDATE email_review_items r SET status = 'PENDING', resolved_at = NULL, "
            + "resolution_note = 'Reopened: the earlier approval recorded nothing. Please decide again.' "
            + "WHERE r.status = 'ACCEPTED' AND r.parsed_payload IS NULL AND (r.proposed_type IS NULL OR r.proposed_type = 'UNKNOWN') AND r.resolved_at < TIMESTAMP '2026-09-30 00:00:00'",

        // Rows written before optimistic locking have no version; Spring Data would treat them as
        // new and try to insert them again.
        "UPDATE holdings SET version = 0 WHERE version IS NULL",
        "UPDATE fixed_deposits SET version = 0 WHERE version IS NULL",
        "UPDATE recurring_deposits SET version = 0 WHERE version IS NULL",
        "UPDATE rents SET version = 0 WHERE version IS NULL",
        "UPDATE planned_investments SET version = 0 WHERE version IS NULL",
        "UPDATE cash_accounts SET version = 0 WHERE version IS NULL",
        "UPDATE credit_cards SET version = 0 WHERE version IS NULL",
        "UPDATE epf_accounts SET version = 0 WHERE version IS NULL",
        "UPDATE loans SET version = 0 WHERE version IS NULL",
        "UPDATE mf_redemptions SET version = 0 WHERE version IS NULL",

        // Missing indexes on high-cardinality FK / user-scoped tables
        "CREATE INDEX IF NOT EXISTS idx_fixed_dep_user_status ON fixed_deposits (user_id, status)",
        "CREATE INDEX IF NOT EXISTS idx_rd_user_status ON recurring_deposits (user_id, status)",
        "CREATE INDEX IF NOT EXISTS idx_loan_user ON loans (user_id)",
        "CREATE INDEX IF NOT EXISTS idx_epf_user ON epf_accounts (user_id)",
        "CREATE INDEX IF NOT EXISTS idx_ins_user ON insurance_policies (user_id)",
        "CREATE INDEX IF NOT EXISTS idx_other_asset_user ON other_assets (user_id)",
        "CREATE INDEX IF NOT EXISTS idx_rt_user ON refresh_tokens (user_id)",
        "CREATE INDEX IF NOT EXISTS idx_email_otp_email ON email_otps (email)",
        "CREATE INDEX IF NOT EXISTS idx_lt_dest ON ledger_transfers (destination_account_id)",
        "CREATE INDEX IF NOT EXISTS idx_reinv_redemption ON reinvestments (redemption_id)",
        "CREATE INDEX IF NOT EXISTS idx_family_owner ON families (owner_user_id)",
        "CREATE INDEX IF NOT EXISTS idx_reward_txn_user ON reward_transactions (user_id)",

        // Prices and NAVs to four decimals. Hibernate's update never changes an existing column's
        // type, and at two decimals a NAV of 157.7043 was stored as 157.70 — about ₹4 on a
        // 10,000-unit folio, and a different figure from the fund house's. Widening the scale
        // keeps every stored value exactly; nothing is rounded.
        "ALTER TABLE holdings ALTER COLUMN current_price TYPE numeric(18,4)",
        "ALTER TABLE holdings ALTER COLUMN average_cost TYPE numeric(18,4)",
        "ALTER TABLE transactions ALTER COLUMN price TYPE numeric(18,4)",

        // Bonus and split rows in the trade ledger. Hibernate writes an enum check constraint
        // when it creates a table and never updates it, so the old one would reject them.
        "ALTER TABLE transactions ALTER COLUMN type TYPE varchar(16)",
        "ALTER TABLE transactions DROP CONSTRAINT IF EXISTS transactions_type_check",
        "ALTER TABLE investment_lots DROP CONSTRAINT IF EXISTS investment_lots_lot_type_check",

        // A statement's content is imported once, however many emails carry it. Copies already
        // marked IMPORTED before this rule are marked as duplicates of the first (the rows are
        // kept, and their transactions are left to the data audit), so the index can be built.
        "UPDATE pending_pdfs p SET status = 'DUPLICATE_DOCUMENT', "
            + "result_summary = 'Same statement content as an earlier imported copy' "
            + "WHERE p.status = 'IMPORTED' AND p.content_hash IS NOT NULL AND EXISTS (SELECT 1 FROM pending_pdfs q "
            + "WHERE q.user_id = p.user_id AND q.content_hash = p.content_hash AND q.status = 'IMPORTED' AND q.id < p.id)",
        "CREATE UNIQUE INDEX IF NOT EXISTS uq_pending_pdf_imported_content "
            + "ON pending_pdfs (user_id, content_hash) WHERE status = 'IMPORTED' AND content_hash IS NOT NULL",

        // Gmail attachment ids run past 400 characters; at 200 every transaction read from a PDF
        // failed to record its fingerprint. Same width as pending_pdfs and email_financial_events.
        "ALTER TABLE imported_transaction_fingerprints ALTER COLUMN attachment_id TYPE varchar(500)",

        // Allow OPENING_BALANCE in canonical_transactions and ensure acquisition_date_unknown defaults false
        "ALTER TABLE canonical_transactions DROP CONSTRAINT IF EXISTS canonical_transactions_transaction_type_check",
        "UPDATE canonical_transactions SET acquisition_date_unknown = false WHERE acquisition_date_unknown IS NULL",
        "UPDATE transactions SET acquisition_date_unknown = false WHERE acquisition_date_unknown IS NULL",

        // P1: Investment lots, lot consumptions, SIP mandates/schedules/installments, and switch metadata
        "UPDATE recurring_investments SET frequency = 'MONTHLY' WHERE frequency IS NULL",
        "UPDATE mf_redemptions SET redemption_type = 'REDEMPTION' WHERE redemption_type IS NULL",
        "CREATE INDEX IF NOT EXISTS idx_inv_lot_user ON investment_lots (user_id)",
        "CREATE INDEX IF NOT EXISTS idx_inv_lot_holding ON investment_lots (holding_id)",
        "CREATE INDEX IF NOT EXISTS idx_inv_lot_txn ON investment_lots (source_transaction_id)",
        "CREATE INDEX IF NOT EXISTS idx_lot_cons_user ON lot_consumptions (user_id)",
        "CREATE INDEX IF NOT EXISTS idx_lot_cons_holding ON lot_consumptions (holding_id)",
        "CREATE INDEX IF NOT EXISTS idx_lot_cons_sale ON lot_consumptions (sale_transaction_id)",
        "CREATE INDEX IF NOT EXISTS idx_lot_cons_redemption ON lot_consumptions (redemption_id)",
        "CREATE INDEX IF NOT EXISTS idx_sip_mandate_user ON sip_mandates (user_id)",
        "CREATE INDEX IF NOT EXISTS idx_sip_sched_user ON sip_schedules (user_id)",
        "CREATE INDEX IF NOT EXISTS idx_sip_sched_ri ON sip_schedules (recurring_investment_id)",
        "CREATE INDEX IF NOT EXISTS idx_sip_inst_user ON sip_installments (user_id)",
        "CREATE INDEX IF NOT EXISTS idx_sip_inst_sched ON sip_installments (schedule_id)",

        // P2: Dividend-to-holding linkage columns & indexes on incomes
        "CREATE INDEX IF NOT EXISTS idx_income_holding ON incomes (holding_id)",
        "CREATE INDEX IF NOT EXISTS idx_income_symbol ON incomes (symbol)",

        // P3: Zero-drop sync job backoff & processed email retry tracking
        "ALTER TABLE sync_jobs ADD COLUMN IF NOT EXISTS next_retry_at timestamp",
        "CREATE INDEX IF NOT EXISTS idx_sj_status_retry_created ON sync_jobs (status, next_retry_at, created_at)",
        "ALTER TABLE processed_emails ADD COLUMN IF NOT EXISTS retry_count integer DEFAULT 0",
        "ALTER TABLE processed_emails ADD COLUMN IF NOT EXISTS next_retry_at timestamp",
        "UPDATE processed_emails SET retry_count = 0 WHERE retry_count IS NULL",

        // Locked statements: whose each one is, and saved passwords scoped to sender + holder (V10).
        // The generated unique key on (user, sender, kind) would let one holder's password overwrite another's.
        "ALTER TABLE pending_pdfs ADD COLUMN IF NOT EXISTS holder_role varchar(10)",
        "ALTER TABLE pending_pdfs ADD COLUMN IF NOT EXISTS holder_name_hash varchar(64)",
        "ALTER TABLE pending_pdfs ADD COLUMN IF NOT EXISTS holder_key varchar(80)",
        "ALTER TABLE pending_pdfs ADD COLUMN IF NOT EXISTS holder_first_name varchar(60)",
        "ALTER TABLE pending_pdfs ADD COLUMN IF NOT EXISTS holder_account_tail varchar(8)",
        "ALTER TABLE pending_pdfs ADD COLUMN IF NOT EXISTS password_rule varchar(30)",
        "ALTER TABLE pending_pdfs ADD COLUMN IF NOT EXISTS password_rule_alt varchar(30)",
        "ALTER TABLE pending_pdfs ADD COLUMN IF NOT EXISTS rule_attempted_at timestamp",
        "ALTER TABLE saved_pdf_passwords ADD COLUMN IF NOT EXISTS holder_key varchar(80)",
        "ALTER TABLE saved_pdf_passwords DROP CONSTRAINT IF EXISTS ukqbucycn3ebqmh0n3s9ywsi2il",
        "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'uk_spp_user_provider_type_holder') THEN "
            + "ALTER TABLE saved_pdf_passwords ADD CONSTRAINT uk_spp_user_provider_type_holder "
            + "UNIQUE (user_id, provider_key, document_type, holder_key); END IF; END $$",

        // V8 & V9: learning-loop column and indexes (idempotent when Flyway is disabled)
        "ALTER TABLE review_rules ADD COLUMN IF NOT EXISTS reason_code varchar(60)",
        "CREATE INDEX IF NOT EXISTS idx_instrument_alias_user ON instrument_aliases (user_id, kind, status)",
        "CREATE INDEX IF NOT EXISTS idx_doc_kind_rule_user ON doc_kind_rules (user_id, status)",
        "CREATE INDEX IF NOT EXISTS idx_learned_field_user ON learned_field_rules (user_id, sender_domain, status)",
        "CREATE INDEX IF NOT EXISTS idx_extraction_example_template ON extraction_examples (user_id, sender_domain, subject_shape, status)",
        "CREATE INDEX IF NOT EXISTS idx_parser_gap_user ON parser_gaps (user_id, status)",
        "CREATE INDEX IF NOT EXISTS idx_sip_mandate_rule_user ON sip_mandate_rules (user_id, status)",

        // V11: MF redemption proceeds receivable (safe on populated mf_redemptions tables under ddl-auto: update)
        "ALTER TABLE mf_redemptions ADD COLUMN IF NOT EXISTS proceeds_status varchar(20) NOT NULL DEFAULT 'SETTLED'",
        "UPDATE mf_redemptions SET proceeds_status = 'SETTLED' WHERE proceeds_status IS NULL",
        "ALTER TABLE mf_redemptions ADD COLUMN IF NOT EXISTS request_event_id bigint",
        "ALTER TABLE mf_redemptions ADD COLUMN IF NOT EXISTS estimated_proceeds numeric(18, 2)",
        "ALTER TABLE mf_redemptions ADD COLUMN IF NOT EXISTS settlement_date date",
        "ALTER TABLE mf_redemptions ADD COLUMN IF NOT EXISTS settlement_event_id bigint",
        "CREATE INDEX IF NOT EXISTS idx_mf_redemptions_user_proceeds ON mf_redemptions (user_id, proceeds_status)",
        "CREATE INDEX IF NOT EXISTS idx_mf_redemptions_request_event ON mf_redemptions (request_event_id)",

        // Messages deleted from Gmail (404) are permanently gone and must never be retried
        "UPDATE processed_emails SET status = 'GONE' WHERE type = 'DELETED' AND status = 'SKIPPED'"
    );

    static final List<String> V11_REDEMPTION_RECEIVABLE = List.of(
        "ALTER TABLE mf_redemptions ADD COLUMN IF NOT EXISTS proceeds_status varchar(20) NOT NULL DEFAULT 'SETTLED'",
        "UPDATE mf_redemptions SET proceeds_status = 'SETTLED' WHERE proceeds_status IS NULL",
        "ALTER TABLE mf_redemptions ADD COLUMN IF NOT EXISTS request_event_id bigint",
        "ALTER TABLE mf_redemptions ADD COLUMN IF NOT EXISTS estimated_proceeds numeric(18, 2)",
        "ALTER TABLE mf_redemptions ADD COLUMN IF NOT EXISTS settlement_date date",
        "ALTER TABLE mf_redemptions ADD COLUMN IF NOT EXISTS settlement_event_id bigint",
        "CREATE INDEX IF NOT EXISTS idx_mf_redemptions_user_proceeds ON mf_redemptions (user_id, proceeds_status)",
        "CREATE INDEX IF NOT EXISTS idx_mf_redemptions_request_event ON mf_redemptions (request_event_id)"
    );

    private final DataSource dataSource;

    @org.springframework.beans.factory.annotation.Value("${app.schema.fail-fast:true}")
    private boolean failFast = true;

    @PostConstruct
    void apply() {
        if (!isPostgres()) return;
        applyStatements(new JdbcTemplate(dataSource), POSTGRES, failFast);
    }

    static void applyStatements(JdbcTemplate jdbc, List<String> statements, boolean failFast) {
        for (String sql : statements) {
            try {
                jdbc.execute(sql);
            } catch (Exception e) {
                log.error("Schema patch failed — '{}': {}", sql, e.getMessage());
                if (failFast) {
                    throw new IllegalStateException("Required database schema patch failed: " + sql, e);
                }
            }
        }
    }

    private boolean isPostgres() {
        try (Connection c = dataSource.getConnection()) {
            return c.getMetaData().getDatabaseProductName().toLowerCase().contains("postgres");
        } catch (Exception e) {
            log.warn("Could not determine the database type; schema patches skipped: {}", e.getMessage());
            return false;
        }
    }
}
