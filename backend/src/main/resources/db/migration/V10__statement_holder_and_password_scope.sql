-- Whose each locked statement is, and the password rule its email states. holder_role is SELF, FAMILY or
-- UNKNOWN; a family member's locked statement moves to status FAMILY_HELD (never tried, counted or imported).
-- holder_name_hash / holder_key are one-way: no name, PAN or full account number is stored.
-- Saved passwords are scoped to sender + holder, so one holder's password never overwrites another's;
-- rows saved before this keep holder_key NULL and stay encrypted as they were.
-- Idempotent, so a database Hibernate `ddl-auto: update` already patched finds everything in place.

ALTER TABLE pending_pdfs ADD COLUMN IF NOT EXISTS holder_role character varying(10);
ALTER TABLE pending_pdfs ADD COLUMN IF NOT EXISTS holder_name_hash character varying(64);
ALTER TABLE pending_pdfs ADD COLUMN IF NOT EXISTS holder_key character varying(80);
ALTER TABLE pending_pdfs ADD COLUMN IF NOT EXISTS holder_first_name character varying(60);
ALTER TABLE pending_pdfs ADD COLUMN IF NOT EXISTS holder_account_tail character varying(8);
ALTER TABLE pending_pdfs ADD COLUMN IF NOT EXISTS password_rule character varying(30);
ALTER TABLE pending_pdfs ADD COLUMN IF NOT EXISTS password_rule_alt character varying(30);
ALTER TABLE pending_pdfs ADD COLUMN IF NOT EXISTS rule_attempted_at timestamp(6) without time zone;

ALTER TABLE saved_pdf_passwords ADD COLUMN IF NOT EXISTS holder_key character varying(80);
ALTER TABLE saved_pdf_passwords DROP CONSTRAINT IF EXISTS ukqbucycn3ebqmh0n3s9ywsi2il;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'uk_spp_user_provider_type_holder') THEN
        ALTER TABLE saved_pdf_passwords ADD CONSTRAINT uk_spp_user_provider_type_holder
            UNIQUE (user_id, provider_key, document_type, holder_key);
    END IF;
END $$;
