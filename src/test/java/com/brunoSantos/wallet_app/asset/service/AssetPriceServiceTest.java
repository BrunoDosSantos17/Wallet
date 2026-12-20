package com.brunoSantos.wallet_app.asset.service;

import com.brunoSantos.wallet_app.asset.domain.Asset;
import com.brunoSantos.wallet_app.asset.domain.AssetType;
import com.brunoSantos.wallet_app.asset.provider.AssetProvider;
import com.brunoSantos.wallet_app.asset.provider.AssetTickerResult;
import com.brunoSantos.wallet_app.asset.refresh.RefreshOutcome;
import com.brunoSantos.wallet_app.asset.repository.AssetRepository;
import com.brunoSantos.wallet_app.shared.exception.TicketNotFoundException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.SocketTimeoutException;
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
            assertThat(service.refreshPrice(asset)).isEqualTo(RefreshOutcome.FAILED);
            assertThat(asset.getCurrentPrice()).isEqualByComparingTo("10");
            assertThat(asset.getLastUpdate()).isEqualTo(time);
        }
        verify(repository,never()).save(any());verify(provider,never()).getPrice(any());
        when(provider.validate("TEST")).thenReturn(quote("TEST","BRL",true));
        when(repository.save(asset)).thenReturn(asset);
        assertThat(service.updatePrice("TEST")).isSameAs(asset);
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
        assertThat(new AssetPriceService(repository,provider).refreshPrice(asset)).isEqualTo(RefreshOutcome.SKIPPED);
        verifyNoInteractions(provider);verify(repository,never()).save(any());
    }

    @Test
    void invalid_prices_preserve_last_valid_price_currency_and_timestamp() {
        var repository = mock(AssetRepository.class);
        var provider = mock(AssetProvider.class);
        var service = new AssetPriceService(repository, provider);
        var time = LocalDateTime.of(2025, 1, 1, 12, 0);
        var asset = Asset.builder().ticker("TEST").currentPrice(BigDecimal.TEN)
                .quoteCurrency("BRL").lastUpdate(time).build();
        for (var price : new BigDecimal[]{null, BigDecimal.ZERO, BigDecimal.ONE.negate(),
                new BigDecimal("0.000000001"), new BigDecimal("1E30")}) {
            when(provider.validate("TEST")).thenReturn(new AssetTickerResult("TEST", "TEST", false,
                    null, null, null, null, null, "BRL", null, null, true, price));
            assertThat(service.refreshPrice(asset)).isEqualTo(RefreshOutcome.FAILED);
            assertThat(asset.getCurrentPrice()).isEqualByComparingTo("10");
            assertThat(asset.getQuoteCurrency()).isEqualTo("BRL");
            assertThat(asset.getLastUpdate()).isEqualTo(time);
        }
        verifyNoInteractions(repository);
    }

    @Test
    void distinguishes_nested_client_timeout_from_other_failures_and_propagates_bugs() {
        var repository = mock(AssetRepository.class);
        var provider = mock(AssetProvider.class);
        var service = new AssetPriceService(repository, provider);
        var asset = Asset.builder().ticker("TEST").build();
        when(provider.validate("TEST"))
                .thenThrow(new RestClientException("client", new ResourceAccessException("read", new SocketTimeoutException())))
                .thenThrow(new ResourceAccessException("timeout", new IOException("not a timeout")))
                .thenThrow(new TicketNotFoundException(404, "ausente"))
                .thenThrow(new IllegalStateException("internal"));

        assertThat(service.refreshPrice(asset)).isEqualTo(RefreshOutcome.TIMEOUT);
        assertThat(service.refreshPrice(asset)).isEqualTo(RefreshOutcome.FAILED);
        assertThat(service.refreshPrice(asset)).isEqualTo(RefreshOutcome.FAILED);
        assertThatThrownBy(() -> service.refreshPrice(asset)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(repository);
    }

    @Test
    void unchanged_valid_quote_still_counts_as_updated_and_storage_failures_propagate() {
        var repository = mock(AssetRepository.class);
        var provider = mock(AssetProvider.class);
        var service = new AssetPriceService(repository, provider);
        var asset = Asset.builder().ticker("TEST").currentPrice(new BigDecimal("123.45")).quoteCurrency("BRL").build();
        when(provider.validate("TEST")).thenReturn(quote("TEST", "BRL", true));
        when(repository.save(asset)).thenReturn(asset).thenThrow(new DataIntegrityViolationException("storage"));

        assertThat(service.refreshPrice(asset)).isEqualTo(RefreshOutcome.UPDATED);
        assertThat(asset.getLastUpdate()).isNotNull();
        assertThatThrownBy(() -> service.refreshPrice(asset)).isInstanceOf(DataIntegrityViolationException.class);
    }
}
