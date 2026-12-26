package com.brunoSantos.wallet_app.transaction.exception;

public class TransactionException extends RuntimeException {

    private final String field;

    public TransactionException(String message) {
        this(null, message);
    }

    public TransactionException(String field, String message) {
        super(message);
        this.field = field;
    }

    public String getField() { return field; }
}
