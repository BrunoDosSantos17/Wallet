-- Never infer the denomination of a legacy price from its ticker/type/order currency.
-- Legacy values remain stored but are excluded from BRL valuation until refreshed
-- from a source explicitly declaring a valid BRL quote.
ALTER TABLE asset ADD COLUMN quote_currency VARCHAR(3);
