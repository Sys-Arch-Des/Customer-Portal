-- A NULL rate made the V8 CHECK evaluate to UNKNOWN, which PostgreSQL accepts.
-- Validate existing rows too. Never reconstruct a historical rate or PayPal ID.
ALTER TABLE payment_transaction
    DROP CONSTRAINT payment_transaction_fx_locked,
    ADD CONSTRAINT payment_transaction_fx_locked CHECK (
        (charge_currency = currency AND charge_amount_minor = amount_minor
            AND fx_rate IS NULL AND fx_source IS NULL AND fx_quote_id IS NULL)
        OR (charge_currency <> currency AND fx_rate IS NOT NULL AND fx_rate > 0
            AND fx_rate < 'Infinity'::numeric -- PostgreSQL sorts NaN above all numeric values.
            AND fx_source IS NOT NULL
            AND ((fx_source = 'PAYPAL' AND fx_quote_id IS NOT NULL AND fx_quote_id ~ '[^[:space:]]')
                OR (fx_source <> 'PAYPAL' AND fx_quote_id IS NULL))));
