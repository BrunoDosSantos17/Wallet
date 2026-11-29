package com.brunoSantos.wallet_app.transaction.dto;

import com.brunoSantos.wallet_app.transaction.domain.Transaction;
import com.brunoSantos.wallet_app.transaction.domain.TransactionType;
import com.brunoSantos.wallet_app.transaction.domain.TransactionCurrency;

import java.math.BigDecimal;
import java.time.LocalDate;

public record TransactionResponse(
        String nameWallet,
        String nameAsset,
        BigDecimal quantity,
        BigDecimal price,
        LocalDate date,
        Long id,
        TransactionType type,
        String ticker,
        LocalDate transactionDate,
        TransactionCurrency currency,
        TransactionCurrency originalCurrency,
        BigDecimal originalPrice,
        String exchangeRate

) {
    public static TransactionResponse fromEntity(Transaction transaction) {
        return new TransactionResponse(
                transaction.getWallet().getName(),
                transaction.getAsset().getName(),
                transaction.getQuantity(),
                transaction.getPrice(),
                transaction.getDate(),
                transaction.getId(),
                transaction.getType(),
                transaction.getAsset().getTicker(),
                transaction.getDataTransaction(),
                transaction.getCurrency(), transaction.getOriginalCurrency(),
                transaction.getOriginalPrice(),
                transaction.getExchangeRate() == null ? null : transaction.getExchangeRate().toPlainString()
        );
    }

}
