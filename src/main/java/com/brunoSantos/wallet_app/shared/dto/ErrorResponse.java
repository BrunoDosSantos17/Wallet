package com.brunoSantos.wallet_app.shared.dto;

import java.util.List;

public record ErrorResponse(int status, String code, String message, List<FieldError> errors) {
    public record FieldError(String field, String message) {}

    public record ConversionRequired(int status, String code, String message, List<FieldError> errors,
                                     Long positionVersion, String operationKey) {}
}
