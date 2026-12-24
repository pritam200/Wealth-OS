-- recommendation_history stays append-only: no UPDATE ever, and no DELETE in normal operation.
-- The one exception is a customer deleting their account, whose rows must go with it. Account
-- deletion sets marketai.account_erasure for its own transaction only (set_config(..., true)),
-- so the flag cannot leak into any other statement or session.
CREATE OR REPLACE FUNCTION recommendation_history_immutable() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' AND current_setting('marketai.account_erasure', true) = 'on' THEN
        RETURN OLD;
    END IF;
    RAISE EXCEPTION 'recommendation_history is append-only';
END;
$$ LANGUAGE plpgsql;
