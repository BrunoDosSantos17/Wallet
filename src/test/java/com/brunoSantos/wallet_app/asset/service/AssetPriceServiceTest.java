package com.brunoSantos.wallet_app.asset.service;

import com.brunoSantos.wallet_app.asset.domain.Asset;
import com.brunoSantos.wallet_app.asset.domain.AssetType;
import com.brunoSantos.wallet_app.asset.provider.AssetProvider;
import com.brunoSantos.wallet_app.asset.provider.AssetTickerResult;
import com.brunoSantos.wallet_app.asset.repository.AssetRepository;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

class AssetPriceServiceTest {
    private AssetTickerResult quote(String symbol,String currency,boolean active) {
        return new AssetTickerResult(symbol,symbol,false,"Synthetic","Synthetic","stock","stock",null,currency,null,null,active,new BigDecimal("123.45"));
    }

    @Test void refresh_rejects_currencyless_usd_inactive_or_wrong_ticker_and_never_uses_scalar_price() {
        var repository=mock(AssetRepository.class);var provider=mock(AssetProvider.class);
        var service=new AssetPriceService(repository,provider);
        var time=LocalDateTime.of(2026,1,1,12,0);
        var asset=Asset.builder().ticker("TEST").type(AssetType.STOCK).currentPrice(BigDecimal.TEN).quoteCurrency("BRL").lastUpdate(time).build();
        when(repository.findByTicker("TEST")).thenReturn(Optional.of(asset));
        for(var quote:new AssetTickerResult[]{null,quote("TEST",null,true),quote("TEST","USD",true),quote("TEST","BRL",false),quote(null,"BRL",true),quote("OTHER","BRL",true)}) {
            when(provider.validate("TEST")).thenReturn(quote);
            assertThat(service.updatePrice("TEST")).isSameAs(asset);
            assertThat(asset.getCurrentPrice()).isEqualByComparingTo("10");
            assertThat(asset.getLastUpdate()).isEqualTo(time);
        }
        verify(repository,never()).save(any());verify(provider,never()).getPrice(any());
        when(provider.validate("TEST")).thenReturn(quote("TEST","BRL",true));
        service.updatePrice("TEST");
        verify(repository).save(asset);
        assertThat(asset.getCurrentPrice()).isEqualByComparingTo("123.45");
        assertThat(asset.getQuoteCurrency()).isEqualTo("BRL");
        assertThat(asset.getLastUpdate()).isAfter(time);
    }

    @Test void unsupported_foreign_refresh_does_not_call_a_provider_or_write() {
        var repository=mock(AssetRepository.class);var provider=mock(AssetProvider.class);
        var asset=Asset.builder().ticker("US").type(AssetType.STOCK_ABROAD).build();
        when(repository.findByTicker("US")).thenReturn(Optional.of(asset));
        assertThat(new AssetPriceService(repository,provider).updatePrice("US")).isSameAs(asset);
        verifyNoInteractions(provider);verify(repository,never()).save(any());
    }
}
