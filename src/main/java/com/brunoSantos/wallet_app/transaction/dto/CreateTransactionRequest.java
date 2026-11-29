package com.brunoSantos.wallet_app.transaction.dto;

import com.brunoSantos.wallet_app.transaction.domain.TransactionType;
import com.brunoSantos.wallet_app.transaction.domain.TransactionCurrency;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.DecimalMax;

import java.math.BigDecimal;

public record CreateTransactionRequest(
        @NotNull
        @Positive
        Long walletId,

        @NotBlank
        String ticker,

        @NotNull
        TransactionType type,

        String assetType,
        BigDecimal lastPrice,

        @NotNull
        @Positive
        BigDecimal quantity,

        @NotNull
        @Positive
        @DecimalMax(value = MAX_MANUAL_UNIT_PRICE, message = UNIT_PRICE_LIMIT_MESSAGE)
        BigDecimal price,

        @Pattern(regexp = "^\\d{2}/\\d{2}/\\d{4}$", message = "Data deve estar no formato dd/MM/yyyy")
        String date,
        TransactionCurrency currency,
        ConversionRequest conversion
) {
    public static final String MAX_MANUAL_UNIT_PRICE = "1000000.00";
    public static final String UNIT_PRICE_LIMIT_MESSAGE = "Preço unitário deve ser no máximo 1.000.000,00.";

    // Import contracts have no reliable currency. Never manufacture a default.
    public CreateTransactionRequest(Long walletId, String ticker, TransactionType type, String assetType,
                                    BigDecimal lastPrice, BigDecimal quantity, BigDecimal price, String date) {
        this(walletId, ticker, type, assetType, lastPrice, quantity, price, date, null, null);
    }
}
