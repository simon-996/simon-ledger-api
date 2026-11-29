USE simon_ledger;

-- Read-only audit before deploying 009 / stricter write validation.
-- Run these SELECTs while the old API is still serving traffic (no writes).

-- 1. Existing notes longer than the API limit. MySQL counts code points; Java
-- @Size counts UTF-16 units, so emoji-heavy rows may still need manual review.
SELECT t.uuid, t.ledger_id, CHAR_LENGTH(t.note) AS note_chars, t.note
FROM ledger_transaction t
WHERE t.note IS NOT NULL
  AND CHAR_LENGTH(t.note) > 512
ORDER BY t.created_at DESC;

-- 2. Transactions whose happened_at is in the future. They remain editable
-- after 009 only when the date/precision did not change.
SELECT t.uuid, t.ledger_id, t.happened_at, t.currency_code, t.amount
FROM ledger_transaction t
WHERE t.happened_at > NOW()
ORDER BY t.happened_at DESC;

-- 3. Active transactions using a currency that is neither CNY, the ledger base
-- currency, nor present in the ledger's effective rate map. These remain
-- editable after the write validation as long as the currency is unchanged.
SELECT t.uuid, t.ledger_id, t.currency_code,
       l.base_currency_code, l.exchange_rate_to_cny, l.currency_rates_to_cny
FROM ledger_transaction t
JOIN ledger l ON l.id = t.ledger_id
WHERE t.deleted_at IS NULL
  AND UPPER(TRIM(t.currency_code)) <> 'CNY'
  AND UPPER(TRIM(t.currency_code)) <> UPPER(TRIM(l.base_currency_code))
  AND JSON_EXTRACT(
        COALESCE(l.currency_rates_to_cny, JSON_OBJECT()),
        CONCAT('$."', UPPER(TRIM(t.currency_code)), '"')
      ) IS NULL
ORDER BY t.created_at DESC;

-- 3b. Active transactions whose own currency code is empty or malformed.
-- They remain readable and only block writes that try to change the currency.
SELECT t.uuid, t.ledger_id, t.currency_code, t.amount, t.created_at
FROM ledger_transaction t
WHERE t.deleted_at IS NULL
  AND (t.currency_code IS NULL
       OR UPPER(TRIM(t.currency_code)) NOT REGEXP '^[A-Z][A-Z0-9]{2,15}$')
ORDER BY t.created_at DESC;

-- 4. Ledgers whose base currency itself is not a valid 3-16 character code.
-- Such rows predate strict currency validation and should be fixed explicitly.
SELECT l.uuid, l.name, l.base_currency_code
FROM ledger l
WHERE UPPER(TRIM(l.base_currency_code)) NOT REGEXP '^[A-Z][A-Z0-9]{2,15}$'
ORDER BY l.created_at DESC;

-- Local SharedPreferences JSON cannot be audited in SQL. Before release, use
-- the app's local backup key (`<key>.backup`) and verify a corrupted primary
-- can still be read; the client now throws LocalStorageCorruptionException
-- instead of silently returning an empty list when both copies are broken.
