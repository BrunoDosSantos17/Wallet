-- Same Unicode White_Space set as WalletName. Keep original names, even in legacy rows.
-- Flyway's target schema owns both objects. ICU secondary strength compares
-- accents, not case, even with database LC_COLLATE=C.
CREATE COLLATION wallet_name_case_insensitive
    (provider = icu, locale = 'und-u-ks-level2', deterministic = false);

-- A pre-existing collision rolls back both the index and the collation.
CREATE UNIQUE INDEX uk_wallet_name_normalized ON wallet ((
    pg_catalog.btrim(name,
        U&'\0009\000A\000B\000C\000D\0020\0085\00A0\1680\2000\2001\2002\2003\2004\2005\2006\2007\2008\2009\200A\2028\2029\202F\205F\3000'
    ) COLLATE wallet_name_case_insensitive
));
