package com.brunoSantos.wallet_app.transaction.exception;

public class ConversionRequiredException extends RuntimeException {
    private final Long positionVersion;
    private final String operationKey;

    public ConversionRequiredException(Long positionVersion, String operationKey) {
        super("A posição está em BRL. Confirme a conversão de USD para BRL antes de registrar.");
        this.positionVersion = positionVersion;
        this.operationKey = operationKey;
    }

    public Long getPositionVersion() { return positionVersion; }
    public String getOperationKey() { return operationKey; }
}
