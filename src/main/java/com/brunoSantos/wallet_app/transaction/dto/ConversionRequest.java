package com.brunoSantos.wallet_app.transaction.dto;

import java.math.BigDecimal;

public record ConversionRequest(Mode mode, BigDecimal rate, Long positionVersion, String operationKey) {
    public enum Mode { CURRENT, MANUAL }
}
