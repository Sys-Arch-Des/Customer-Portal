-- M2-71 (PP contract D28): the rate Payment locked when it charged a VND quote in USD, carried into PP-04.
-- fx_rate is the number of quote-currency units for 1 USD; both stay null when nothing was converted.
ALTER TABLE booking_order
    ADD COLUMN fx_rate     numeric(20, 8) CHECK (fx_rate > 0),
    ADD COLUMN fx_quote_id varchar(4000),
    ADD CONSTRAINT booking_order_fx_quote_needs_rate CHECK (fx_quote_id IS NULL OR fx_rate IS NOT NULL);
