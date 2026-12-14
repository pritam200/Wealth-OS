-- Reinvestments recorded before funding links existed name the purchase they paid for; give each
-- one the link it implies so the purchase's funding trace is complete.
--
-- A database baselined at V1 was built by Hibernate before these structures existed, so the
-- tables or reinvestments.transaction_id may be missing here. In that case there is nothing to
-- backfill yet, and V4 creates the structures and repeats this backfill. The statement is safe to
-- run any number of times: a link that already exists is never inserted again.
DO $$
BEGIN
  IF to_regclass('reinvestment_funding_links') IS NOT NULL
     AND to_regclass('reinvestments') IS NOT NULL
     AND to_regclass('mf_redemptions') IS NOT NULL
     AND EXISTS (SELECT 1 FROM information_schema.columns
                 WHERE table_schema = current_schema()
                   AND table_name = 'reinvestments' AND column_name = 'transaction_id') THEN
    INSERT INTO reinvestment_funding_links (user_id, redemption_id, transaction_id, amount, created_at)
    SELECT r.user_id, ri.redemption_id, ri.transaction_id, SUM(ri.amount), now()
    FROM reinvestments ri
    JOIN mf_redemptions r ON r.id = ri.redemption_id
    WHERE ri.transaction_id IS NOT NULL AND ri.amount IS NOT NULL
      AND NOT EXISTS (SELECT 1 FROM reinvestment_funding_links l
                      WHERE l.redemption_id = ri.redemption_id AND l.transaction_id = ri.transaction_id)
    GROUP BY r.user_id, ri.redemption_id, ri.transaction_id
    ON CONFLICT DO NOTHING;
  END IF;
END
$$;
