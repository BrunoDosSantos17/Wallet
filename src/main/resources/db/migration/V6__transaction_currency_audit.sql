-- Legacy costs have no reliable currency. NULL requires reconciliation, not BRL backfill.
ALTER TABLE asset_position ADD COLUMN currency VARCHAR(3);
ALTER TABLE "transaction" ADD COLUMN currency VARCHAR(3);
ALTER TABLE "transaction" ADD COLUMN original_currency VARCHAR(3);
ALTER TABLE "transaction" ADD COLUMN original_price NUMERIC(38,8);
ALTER TABLE "transaction" ADD COLUMN exchange_rate NUMERIC;
ALTER TABLE asset_position ADD CONSTRAINT ck_position_currency CHECK (currency IN ('BRL','USD'));
ALTER TABLE "transaction" ADD CONSTRAINT ck_transaction_currency CHECK (currency IN ('BRL','USD'));
ALTER TABLE "transaction" ADD CONSTRAINT ck_original_currency CHECK (original_currency IN ('BRL','USD'));
ALTER TABLE "transaction" ADD CONSTRAINT ck_exchange_rate CHECK (exchange_rate > 0);
