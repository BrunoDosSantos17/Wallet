package com.brunoSantos.wallet_app.asset.domain;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Column;
import com.brunoSantos.wallet_app.shared.financial.FinancialPrecision;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Asset {

    // Wallet market totals are BRL. This is NOT inferred from an order or asset type.
    public static final String MARKET_CURRENCY = "BRL";

    @Id
    private String ticker;

    private String name;

    @Enumerated(EnumType.STRING)
    private AssetType type;

    @Column(precision = FinancialPrecision.PRICE_PRECISION, scale = FinancialPrecision.PRICE_SCALE)
    private BigDecimal currentPrice;

    @Column(length = 3)
    private String quoteCurrency;

    private LocalDateTime lastUpdate;


    public boolean updatePrice(BigDecimal price, String currency, LocalDateTime lastUpdate) {
        if (!MARKET_CURRENCY.equals(currency) || price == null || price.signum() <= 0) return false;
        BigDecimal normalized;
        try {
            normalized = FinancialPrecision.normalizePrice(price);
        } catch (IllegalArgumentException ex) {
            return false;
        }
        if (normalized.signum() <= 0) return false;
        this.currentPrice = normalized;
        this.quoteCurrency = currency;
        this.lastUpdate = lastUpdate;
        return true;
    }

    public BigDecimal marketPriceInBrl() {
        return MARKET_CURRENCY.equals(quoteCurrency) && currentPrice != null && currentPrice.signum() >= 0
                ? currentPrice : null;
    }

}
