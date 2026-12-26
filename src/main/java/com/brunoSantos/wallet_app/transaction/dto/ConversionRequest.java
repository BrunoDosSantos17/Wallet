package com.brunoSantos.wallet_app.transaction.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record ConversionRequest(
        @NotNull(message = "Informe o modo de conversão.") Mode mode, BigDecimal rate,
        @NotNull(message = "Informe a versão da posição.") Long positionVersion,
        @NotBlank(message = "Informe a chave da operação.") String operationKey) {
    public enum Mode { CURRENT, MANUAL }
}
