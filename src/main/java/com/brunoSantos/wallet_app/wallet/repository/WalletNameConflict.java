package com.brunoSantos.wallet_app.wallet.repository;

import org.postgresql.util.PSQLException;
import org.springframework.dao.DataIntegrityViolationException;

public final class WalletNameConflict {
    private static final String UNIQUE_VIOLATION = "23505";
    private static final String WALLET_NAME_INDEX = "uk_wallet_name_normalized";

    private WalletNameConflict() {}

    public static boolean matches(DataIntegrityViolationException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof PSQLException sql && UNIQUE_VIOLATION.equals(sql.getSQLState())) {
                var details = sql.getServerErrorMessage();
                if (details != null && WALLET_NAME_INDEX.equals(details.getConstraint())) return true;
            }
        }
        return false;
    }
}
