USE simon_ledger;

-- Custom categories are ledger-scoped so every member of a shared trip sees the
-- same additions, renames and ordering. Existing rows keep NULL (no custom list).
ALTER TABLE ledger
    ADD COLUMN custom_categories JSON NULL AFTER currency_rates_to_cny;
