package com.brunoSantos.wallet_app.imports.requests;

import com.brunoSantos.wallet_app.transaction.domain.TransactionCurrency;
import com.brunoSantos.wallet_app.transaction.domain.TransactionType;

import java.math.BigDecimal;
import java.time.LocalDate;

public record ImportRow(int rowNumber, LocalDate date, String ticker, BigDecimal quantity,
                        BigDecimal price, TransactionType type, TransactionCurrency currency) {}
