USE simon_ledger;

-- Existing rows keep equal splitting; 010 only adds the discriminator column.
ALTER TABLE ledger_transaction
    ADD COLUMN split_mode VARCHAR(16) NOT NULL DEFAULT 'EQUAL' AFTER payer_person_id;
