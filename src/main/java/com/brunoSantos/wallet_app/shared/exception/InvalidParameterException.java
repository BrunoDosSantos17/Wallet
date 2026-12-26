package com.brunoSantos.wallet_app.shared.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public class InvalidParameterException extends ResponseStatusException {
    private final String field;

    public InvalidParameterException(String field, String message) {
        super(HttpStatus.BAD_REQUEST, message);
        this.field = field;
    }

    public String getField() { return field; }
}
