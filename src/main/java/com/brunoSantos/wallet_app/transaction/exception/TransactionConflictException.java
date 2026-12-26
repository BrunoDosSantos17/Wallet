package com.brunoSantos.wallet_app.transaction.exception;

public class TransactionConflictException extends TransactionException {
    public TransactionConflictException(String field, String message) {
        super(field, message);
    }
}
