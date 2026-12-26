package com.brunoSantos.wallet_app.transaction.dto;

import com.brunoSantos.wallet_app.transaction.domain.TransactionType;
import com.brunoSantos.wallet_app.transaction.domain.TransactionCurrency;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.DecimalMax;

import java.math.BigDecimal;

public record CreateTransactionRequest(
        @NotNull(message = "Carteira é obrigatória.")
        @Positive(message = "Identificador deve ser positivo.")
        Long walletId,

        @NotBlank(message = "Ticker é obrigatório.")
        @Size(max = 255, message = "Ticker deve ter até 255 caracteres.")
        String ticker,

        @NotNull(message = "Tipo da operação é obrigatório.")
        TransactionType type,

        @NotBlank(message = "Selecione o tipo de ativo.") String assetType,
        BigDecimal lastPrice,

        @NotNull(message = "Quantidade é obrigatória.")
        @Positive(message = "Quantidade deve ser maior que zero.")
        BigDecimal quantity,

        @NotNull(message = "Preço é obrigatório.")
        @Positive(message = "Preço deve ser maior que zero.")
        @DecimalMax(value = MAX_MANUAL_UNIT_PRICE, message = UNIT_PRICE_LIMIT_MESSAGE)
        BigDecimal price,

        @Pattern(regexp = "^\\d{2}/\\d{2}/\\d{4}$", message = "Data deve estar no formato dd/MM/yyyy")
        @NotNull(message = "Data da operação é obrigatória.") String date,
        @NotNull(message = "Moeda é obrigatória: BRL ou USD.") TransactionCurrency currency,
        @Valid ConversionRequest conversion
) {
    public static final String MAX_MANUAL_UNIT_PRICE = "1000000.00";
    public static final String UNIT_PRICE_LIMIT_MESSAGE = "Preço unitário deve ser no máximo 1.000.000,00.";

    // The legacy spreadsheet layout has no reliable currency.
    public CreateTransactionRequest(Long walletId, String ticker, TransactionType type, String assetType,
                                    BigDecimal lastPrice, BigDecimal quantity, BigDecimal price, String date) {
        this(walletId, ticker, type, assetType, lastPrice, quantity, price, date, null, null);
    }
}
