package com.brunoSantos.wallet_app.wallet.refresh;

import com.brunoSantos.wallet_app.asset.domain.Asset;
import com.brunoSantos.wallet_app.asset.domain.AssetType;
import com.brunoSantos.wallet_app.asset.refresh.RefreshOutcome;
import com.brunoSantos.wallet_app.asset.service.AssetPriceService;
import com.brunoSantos.wallet_app.dividend.repository.DividendoRecebidoRepository;
import com.brunoSantos.wallet_app.integration.awesomeapi.client.AwesomeApiClient;
import com.brunoSantos.wallet_app.position.domain.AssetPosition;
import com.brunoSantos.wallet_app.position.repository.AssetPositionRepository;
import com.brunoSantos.wallet_app.shared.exception.TicketNotFoundException;
import com.brunoSantos.wallet_app.wallet.domain.Wallet;
import com.brunoSantos.wallet_app.wallet.refresh.enums.RefreshStatus;
import com.brunoSantos.wallet_app.wallet.repository.WalletRepository;
import com.brunoSantos.wallet_app.wallet.service.WalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WalletPriceRefreshServiceTest {

    @Mock private WalletRepository walletRepository;
    @Mock private AssetPositionRepository assetPositionRepository;
    @Mock private DividendoRecebidoRepository dividendRepository;
    @Mock private AwesomeApiClient awesomeApiClient;
    @Mock private AssetPriceService assetPriceService;
    @InjectMocks private WalletService walletService;

    private WalletPriceRefreshService priceRefreshService;

    @BeforeEach
    void setUp() {
        priceRefreshService = new WalletPriceRefreshService(walletService, assetPriceService);
    }

    @Test
    void refresh_attempts_distinct_positive_holdings_and_reads_summary_after_partial_failure() {
        var wallet = Wallet.builder().id(1L).build();
        var missing = Asset.builder().ticker("MISSING").build();
        var good = Asset.builder().ticker("GOOD").build();
        var sold = Asset.builder().ticker("SOLD").build();
        var holding = AssetPosition.builder().asset(missing).quantity(BigDecimal.ONE).build();
        var other = AssetPosition.builder().asset(good).quantity(BigDecimal.ONE).build();
        when(walletRepository.findById(1L)).thenReturn(Optional.of(wallet));
        when(assetPositionRepository.findAllByWallet(wallet)).thenReturn(List.of(holding, holding, other,
                AssetPosition.builder().asset(sold).quantity(BigDecimal.ZERO).build(),
                AssetPosition.builder().asset(sold).quantity(BigDecimal.ONE.negate()).build(),
                AssetPosition.builder().asset(sold).quantity(null).build()))
                .thenReturn(List.of(holding, other));
        when(assetPriceService.refreshPrice(missing)).thenReturn(RefreshOutcome.TIMEOUT);
        when(assetPriceService.refreshPrice(good)).thenAnswer(invocation -> {
            good.setCurrentPrice(BigDecimal.TEN);
            good.setQuoteCurrency("BRL");
            return RefreshOutcome.UPDATED;
        });

        var result = priceRefreshService.refreshPrices(1L);

        assertThat(result.status()).isEqualTo(RefreshStatus.AVAILABLE);
        assertThat(result.response().failedTickers()).containsExactly("MISSING");
        assertThat(result.response().summary().patrimonioTotal()).isEqualByComparingTo("10");
        assertThat(result.response().summary().ativosCarteira()).isEqualTo(2);
        assertThat(result.response().summary().avisos()).containsExactly("PatrimonioParcial");
        verify(assetPriceService).refreshPrice(missing);
        verify(assetPriceService).refreshPrice(good);
        verifyNoMoreInteractions(assetPriceService);
    }

    @Test
    void only_exclusively_timed_out_eligible_tickers_produce_timeout_status() {
        var wallet = Wallet.builder().id(1L).build();
        var first = Asset.builder().ticker("FIRST").build();
        var second = Asset.builder().ticker("SECOND").build();
        var foreign = Asset.builder().ticker("US").type(AssetType.STOCK_ABROAD).build();
        when(walletRepository.findById(1L)).thenReturn(Optional.of(wallet));
        when(assetPositionRepository.findAllByWallet(wallet)).thenReturn(List.of(
                AssetPosition.builder().asset(first).quantity(BigDecimal.ONE).build(),
                AssetPosition.builder().asset(second).quantity(BigDecimal.ONE).build(),
                AssetPosition.builder().asset(foreign).quantity(BigDecimal.ONE).build()));
        when(assetPriceService.refreshPrice(first)).thenReturn(RefreshOutcome.TIMEOUT);
        when(assetPriceService.refreshPrice(second)).thenReturn(RefreshOutcome.FAILED, RefreshOutcome.TIMEOUT);
        when(assetPriceService.refreshPrice(foreign)).thenReturn(RefreshOutcome.SKIPPED);

        var mixed = priceRefreshService.refreshPrices(1L);
        assertThat(mixed.status()).isEqualTo(RefreshStatus.PROVIDER_FAILURE);
        assertThat(mixed.response().failedTickers()).containsExactly("FIRST", "SECOND");
        var timeouts = priceRefreshService.refreshPrices(1L);
        assertThat(timeouts.status()).isEqualTo(RefreshStatus.TIMEOUT);
        assertThat(timeouts.response().failedTickers()).containsExactly("FIRST", "SECOND");
    }

    @Test
    void should_refresh_wallet_assets_once_per_ticker_before_returning_basic_info() {
        Wallet wallet = Wallet.builder().id(1L).name("Principal").build();
        Asset petr4 = Asset.builder().ticker("PETR4").name("Petrobras").build();
        AssetPosition firstPosition = AssetPosition.builder()
                .asset(petr4)
                .quantity(new BigDecimal("10"))
                .build();
        AssetPosition secondPosition = AssetPosition.builder()
                .asset(petr4)
                .quantity(new BigDecimal("5"))
                .build();
        when(walletRepository.findById(1L)).thenReturn(Optional.of(wallet));
        when(assetPositionRepository.findAllByWallet(wallet))
                .thenReturn(List.of(firstPosition, secondPosition));

        priceRefreshService.atualizarInfoBasica(1L);

        verify(assetPriceService, times(1)).updatePrice("PETR4");
        verify(assetPositionRepository, times(2)).findAllByWallet(wallet);
    }

    @Test
    void legacy_refresh_propagates_provider_failure_without_reading_summary() {
        var wallet = Wallet.builder().id(1L).build();
        var missing = Asset.builder().ticker("MISSING").build();
        var failure = new TicketNotFoundException(404, "ausente");
        when(walletRepository.findById(1L)).thenReturn(Optional.of(wallet));
        when(assetPositionRepository.findAllByWallet(wallet)).thenReturn(List.of(
                AssetPosition.builder().asset(missing).quantity(BigDecimal.ONE).build()));
        when(assetPriceService.updatePrice("MISSING")).thenThrow(failure);

        assertThatThrownBy(() -> priceRefreshService.atualizarInfoBasica(1L)).isSameAs(failure);
        verify(assetPositionRepository).findAllByWallet(wallet);
    }
}
