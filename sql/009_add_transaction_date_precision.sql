USE simon_ledger;

-- Fresh 001 and upgraded databases both apply this migration exactly once.
-- Existing transactions keep their original time semantics; only new DAY
-- precision rows are normalized to midnight by the API.
ALTER TABLE ledger_transaction
    ADD COLUMN date_precision VARCHAR(8) NOT NULL DEFAULT 'TIME' AFTER note;
