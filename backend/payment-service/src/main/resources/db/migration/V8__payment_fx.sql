-- M2-71 (PP contract D28): a quote in VND is charged in USD. amount_minor/currency stay the quote (baseAmount);
-- charge_amount_minor/charge_currency are what PayPal is asked to charge, fixed when the attempt is created.
-- fx_rate is the number of quote-currency units for 1 charge-currency unit, locked per attempt.
ALTER TABLE payment_transaction
    ADD COLUMN charge_amount_minor bigint,
    ADD COLUMN charge_currency     char(3),
    ADD COLUMN fx_rate             numeric(20, 8),
    ADD COLUMN fx_source           varchar(16),
    ADD COLUMN fx_quote_id         varchar(4000);

UPDATE payment_transaction SET charge_amount_minor = amount_minor, charge_currency = currency;

ALTER TABLE payment_transaction
    ALTER COLUMN charge_amount_minor SET NOT NULL,
    ALTER COLUMN charge_currency SET NOT NULL,
    ADD CONSTRAINT payment_transaction_fx_source CHECK (fx_source IN ('PAYPAL', 'VIETCOMBANK', 'FIXED')),
    -- A converted attempt has a positive rate and its source; an unconverted one has neither.
    ADD CONSTRAINT payment_transaction_fx_locked CHECK (
        (charge_currency = currency AND charge_amount_minor = amount_minor
            AND fx_rate IS NULL AND fx_source IS NULL AND fx_quote_id IS NULL)
        OR (charge_currency <> currency AND fx_rate > 0 AND fx_source IS NOT NULL
            AND (fx_source = 'PAYPAL' OR fx_quote_id IS NULL)));
