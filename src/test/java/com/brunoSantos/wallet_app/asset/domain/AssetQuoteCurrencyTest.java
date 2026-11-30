package com.brunoSantos.wallet_app.asset.domain;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import static org.assertj.core.api.Assertions.*;

class AssetQuoteCurrencyTest {
    @Test void only_valid_explicit_brl_quotes_update_price_currency_and_timestamp_together() {
        var asset=Asset.builder().build();
        var time=LocalDateTime.of(2026,11,24,12,0);
        assertThat(asset.updatePrice(new BigDecimal("12.123456785"),"BRL",time)).isTrue();
        assertThat(asset.getCurrentPrice()).isEqualByComparingTo("12.12345679");
        assertThat(asset.getQuoteCurrency()).isEqualTo("BRL");
        assertThat(asset.marketPriceInBrl()).isEqualByComparingTo("12.12345679");
        for(String currency:new String[]{null,"USD","EUR","","brl"})
            assertThat(asset.updatePrice(new BigDecimal("999"),currency,time.plusDays(1))).isFalse();
        for(BigDecimal invalid:new BigDecimal[]{null,BigDecimal.ZERO,BigDecimal.ONE.negate(),new BigDecimal("0.00000000001"),BigDecimal.TEN.pow(30)})
            assertThat(asset.updatePrice(invalid,"BRL",time.plusDays(1))).isFalse();
        assertThat(asset.getCurrentPrice()).isEqualByComparingTo("12.12345679");
        assertThat(asset.getQuoteCurrency()).isEqualTo("BRL");
        assertThat(asset.getLastUpdate()).isEqualTo(time);
    }

    @Test void read_guard_excludes_unknown_foreign_and_invalid_legacy_quotes_without_relabeling() {
        for(String currency:new String[]{null,"USD","EUR"}) {
            var asset=Asset.builder().currentPrice(new BigDecimal("123.45")).quoteCurrency(currency).build();
            assertThat(asset.marketPriceInBrl()).isNull();
            assertThat(asset.getCurrentPrice()).isEqualByComparingTo("123.45");
        }
        assertThat(Asset.builder().quoteCurrency("BRL").build().marketPriceInBrl()).isNull();
        assertThat(Asset.builder().quoteCurrency("BRL").currentPrice(BigDecimal.ONE.negate()).build().marketPriceInBrl()).isNull();
        assertThat(Asset.builder().quoteCurrency("BRL").currentPrice(BigDecimal.ZERO).build().marketPriceInBrl()).isEqualByComparingTo("0");
    }
}
