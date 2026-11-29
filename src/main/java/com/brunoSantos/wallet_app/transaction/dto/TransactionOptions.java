package com.brunoSantos.wallet_app.transaction.dto;

import com.brunoSantos.wallet_app.asset.domain.AssetType;
import com.brunoSantos.wallet_app.transaction.domain.TransactionCurrency;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public record TransactionOptions(List<Option> assetTypes, List<Option> currencies) {
    public record Option(String code, String label) {}

    public static TransactionOptions available() {
        return new TransactionOptions(Arrays.stream(AssetType.values()).map(type -> new Option(
                type.name().toLowerCase(Locale.ROOT), switch (type) {
                    case STOCK -> "Ações brasileiras";
                    case STOCK_ABROAD -> "Ações no exterior";
                    case FII -> "Fundos imobiliários";
                    case ETF -> "ETFs";
                    case BDR -> "BDRs";
                    case FIXED_INCOME -> "Renda fixa";
                })).toList(), Arrays.stream(TransactionCurrency.values()).map(currency -> new Option(
                        currency.name(), currency == TransactionCurrency.BRL ? "Real (BRL)" : "Dólar (USD)")).toList());
    }
}
