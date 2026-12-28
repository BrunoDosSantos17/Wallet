package com.brunoSantos.wallet_app.wallet.service;

import com.brunoSantos.wallet_app.asset.domain.Asset;
import com.brunoSantos.wallet_app.asset.domain.AssetType;
import com.brunoSantos.wallet_app.position.domain.AssetPosition;
import com.brunoSantos.wallet_app.position.repository.AssetPositionRepository;
import com.brunoSantos.wallet_app.dividend.repository.DividendoRecebidoRepository;
import com.brunoSantos.wallet_app.integration.awesomeapi.client.AwesomeApiClient;
import com.brunoSantos.wallet_app.integration.awesomeapi.dto.RawCurrencyQuote;
import com.brunoSantos.wallet_app.wallet.domain.Wallet;
import com.brunoSantos.wallet_app.wallet.exception.WalletExistsException;
import com.brunoSantos.wallet_app.wallet.exception.WalletNotFoundException;
import com.brunoSantos.wallet_app.wallet.repository.WalletRepository;
import com.brunoSantos.wallet_app.shared.exception.InvalidParameterException;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;
import org.postgresql.util.ServerErrorMessage;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.ArgumentMatchers.any;

@ExtendWith(MockitoExtension.class)
class WalletServiceTest {

    @Mock
    private WalletRepository walletRepository;

    @Mock
    private AssetPositionRepository assetPositionRepository;

    @Mock
    private DividendoRecebidoRepository dividendRepository;

    @Mock
    private AwesomeApiClient awesomeApiClient;

    @InjectMocks
    private WalletService walletService;

    @Test
    void direct_create_rejects_invalid_names_before_accessing_repository() {
        for (String name : java.util.Arrays.asList(null, "\u0085\u00a0", "A".repeat(256), "A\0Z")) {
            assertThatThrownBy(() -> walletService.createWallet(name))
                    .isInstanceOfSatisfying(InvalidParameterException.class,
                            invalid -> assertThat(invalid.getField()).isEqualTo("name"));
        }
        verifyNoInteractions(walletRepository);
    }

    @Test
    void localized_unique_violation_uses_structured_constraint_even_when_hibernate_cannot_extract_it() {
        var repositoryFailure = integrityFailure(
                serverError("23505", "uk_wallet_name_normalized", "Une clé dupliquée viole la contrainte unique"));
        when(walletRepository.saveAndFlush(any(Wallet.class))).thenThrow(repositoryFailure);
        assertThatThrownBy(() -> walletService.createWallet("Carteira"))
                .isInstanceOf(WalletExistsException.class).hasCause(repositoryFailure);
    }

    @Test
    void unrelated_errors_or_missing_structured_fields_are_not_wallet_name_conflicts() {
        String misleadingMessage = "Texto menciona uk_wallet_name_normalized";
        for (var driverError : List.of(
                serverError("23505", "uk_asset_position_wallet_asset", misleadingMessage),
                serverError("23505", null, misleadingMessage),
                new PSQLException(misleadingMessage, PSQLState.UNIQUE_VIOLATION),
                serverError("23503", "uk_wallet_name_normalized", misleadingMessage))) {
            var repositoryFailure = integrityFailure(driverError);
            when(walletRepository.saveAndFlush(any(Wallet.class))).thenThrow(repositoryFailure);
            assertThatThrownBy(() -> walletService.createWallet("Carteira")).isSameAs(repositoryFailure);
        }
    }

    private static DataIntegrityViolationException integrityFailure(PSQLException driverError) {
        return new DataIntegrityViolationException("write failed",
                new ConstraintViolationException("constraint unknown to Hibernate", driverError, (String) null));
    }

    private static PSQLException serverError(String state, String constraint, String message) {
        var fields = "SERROR\0C" + state + "\0M" + message + "\0";
        if (constraint != null) fields += "n" + constraint + "\0";
        return new PSQLException(new ServerErrorMessage(fields + "\0"));
    }

    @Test
    void converts_monthly_usd_and_reports_unavailable_exchange_without_blocking() {
        var wallet = Wallet.builder().id(1L).build();
        when(walletRepository.findById(1L)).thenReturn(Optional.of(wallet));
        when(assetPositionRepository.findAllByWallet(wallet)).thenReturn(List.of());
        when(dividendRepository.sumByWalletAndPeriodAndCurrency(org.mockito.ArgumentMatchers.eq(1L), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("BRL"))).thenReturn(BigDecimal.TEN);
        when(dividendRepository.sumByWalletAndPeriodAndCurrency(org.mockito.ArgumentMatchers.eq(1L), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("USD"))).thenReturn(new BigDecimal("2"));
        when(awesomeApiClient.getRawQuote("USD-BRL"))
                .thenReturn(java.util.Map.of("USDBRL", new RawCurrencyQuote("USD", "BRL", new BigDecimal("5.1234"))))
                .thenThrow(new IllegalStateException("sem cotação"));
        assertThat(walletService.infoBasica(1L).rendaMensalEst()).isEqualByComparingTo("20.25");
        var result = walletService.infoBasica(1L);
        assertThat(result.rendaMensalEst()).isEqualByComparingTo("10.00");
        assertThat(result.avisos()).containsExactly("ConversaoMoedaIndisponivel");
    }

    @Test
    void should_return_basic_wallet_info_with_market_value_distribution() {
        Wallet wallet = Wallet.builder().id(1L).name("Principal").build();
        Asset petr4 = Asset.builder()
                .ticker("PETR4")
                .name("Petrobras")
                .type(AssetType.STOCK)
                .currentPrice(new BigDecimal("40.00"))
                .quoteCurrency("BRL")
                .build();
        Asset vale3 = Asset.builder()
                .ticker("VALE3")
                .name("Vale")
                .type(AssetType.STOCK)
                .currentPrice(new BigDecimal("60.00"))
                .quoteCurrency("BRL")
                .build();
        Asset hglg11 = Asset.builder()
                .ticker("HGLG11")
                .name("Fundo Logístico")
                .type(AssetType.FII)
                .currentPrice(new BigDecimal("50.00"))
                .quoteCurrency("BRL")
                .build();
        when(walletRepository.findById(1L)).thenReturn(Optional.of(wallet));
        when(assetPositionRepository.findAllByWallet(wallet)).thenReturn(List.of(
                AssetPosition.builder().asset(petr4).quantity(new BigDecimal("2")).build(),
                AssetPosition.builder().asset(vale3).quantity(BigDecimal.ONE).build(),
                AssetPosition.builder().asset(hglg11).quantity(new BigDecimal("20")).build()
        ));

        var response = walletService.infoBasica(1L);

        assertThat(response.patrimonioTotal()).isEqualByComparingTo("1140.00");
        assertThat(response.rendaMensalEst()).isEqualByComparingTo("0.00");
        assertThat(response.ativosCarteira()).isEqualTo(3);
        assertThat(response.distribuicao()).containsExactly(
                new com.brunoSantos.wallet_app.wallet.dto.WalletBasicInfoResponse.AssetDistribution(
                        "FII", "87,72%", "1000", "20", 1),
                new com.brunoSantos.wallet_app.wallet.dto.WalletBasicInfoResponse.AssetDistribution(
                        "STOCK", "12,28%", "140", "3", 2)
        );
    }

    @Test
    void preserves_fractional_units_and_counts_positions_with_missing_prices() {
        Wallet wallet = Wallet.builder().id(1L).build();
        Asset unknown = Asset.builder().ticker("A").currentPrice(null).build();
        Asset zero = Asset.builder().ticker("B").currentPrice(BigDecimal.ZERO).quoteCurrency("BRL").build();
        when(walletRepository.findById(1L)).thenReturn(Optional.of(wallet));
        when(assetPositionRepository.findAllByWallet(wallet)).thenReturn(List.of(
                AssetPosition.builder().asset(unknown).quantity(new BigDecimal("1.123456789012")).build(),
                AssetPosition.builder().asset(zero).quantity(new BigDecimal("2.5")).build(),
                AssetPosition.builder().asset(zero).quantity(BigDecimal.ZERO).build()));
        when(dividendRepository.sumByWalletAndPeriodAndCurrency(org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("BRL"))).thenReturn(new BigDecimal("14.123"));
        var result = walletService.infoBasica(1L);
        assertThat(result.patrimonioTotal()).isEqualByComparingTo("0.00");
        assertThat(result.rendaMensalEst()).isEqualByComparingTo("14.12");
        assertThat(result.ativosCarteira()).isEqualTo(2);
        assertThat(result.distribuicao()).containsExactly(
                new com.brunoSantos.wallet_app.wallet.dto.WalletBasicInfoResponse.AssetDistribution("OUTROS", "0,00%", "0", "3.623456789012", 2));
        var month = java.time.YearMonth.now(java.time.ZoneId.of("America/Sao_Paulo"));
        verify(dividendRepository).sumByWalletAndPeriodAndCurrency(1L, month.atDay(1), month.plusMonths(1).atDay(1), "BRL");
    }

    @Test
    void converts_usd_at_unrounded_bid_and_reports_nonblocking_failure() {
        Wallet wallet = Wallet.builder().id(1L).build();
        when(walletRepository.findById(1L)).thenReturn(Optional.of(wallet));
        when(assetPositionRepository.findAllByWallet(wallet)).thenReturn(List.of());
        when(dividendRepository.sumByWalletAndPeriodAndCurrency(org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("BRL"))).thenReturn(BigDecimal.TEN);
        when(dividendRepository.sumByWalletAndPeriodAndCurrency(org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("USD"))).thenReturn(new BigDecimal("2"));
        when(awesomeApiClient.getRawQuote("USD-BRL"))
                .thenReturn(java.util.Map.of("USDBRL", new RawCurrencyQuote("USD", "BRL", new BigDecimal("5.1234"))))
                .thenThrow(new IllegalStateException("sem cotação"));
        assertThat(walletService.infoBasica(1L).rendaMensalEst()).isEqualByComparingTo("20.25");
        var result = walletService.infoBasica(1L);
        assertThat(result.rendaMensalEst()).isEqualByComparingTo("10.00");
        assertThat(result.avisos()).containsExactly("ConversaoMoedaIndisponivel");
    }

    @Test
    void excludes_foreign_and_unknown_quotes_from_brl_totals_and_distribution_without_converting() {
        var wallet=Wallet.builder().id(1L).build();
        when(walletRepository.findById(1L)).thenReturn(Optional.of(wallet));
        when(assetPositionRepository.findAllByWallet(wallet)).thenReturn(List.of(
                AssetPosition.builder().asset(Asset.builder().type(AssetType.STOCK).currentPrice(BigDecimal.TEN).quoteCurrency("BRL").build()).quantity(new BigDecimal("2")).build(),
                AssetPosition.builder().asset(Asset.builder().type(AssetType.STOCK).currentPrice(new BigDecimal("100")).quoteCurrency("USD").build()).quantity(new BigDecimal("3")).build(),
                AssetPosition.builder().asset(Asset.builder().type(AssetType.STOCK).currentPrice(new BigDecimal("200")).build()).quantity(new BigDecimal("4")).build()));
        var result=walletService.infoBasica(1L);
        assertThat(result.patrimonioTotal()).isEqualByComparingTo("20");
        assertThat(result.ativosCarteira()).isEqualTo(3);
        assertThat(result.distribuicao().getFirst().valor()).isEqualTo("20");
        assertThat(result.distribuicao().getFirst().quantidade()).isEqualTo("9");
        assertThat(result.avisos()).containsExactly("PatrimonioParcial");
        org.mockito.Mockito.verifyNoInteractions(awesomeApiClient);
    }

    @Test
    void should_return_zero_totals_for_wallet_without_positions() {
        Wallet wallet = Wallet.builder().id(1L).name("Vazia").build();
        when(walletRepository.findById(1L)).thenReturn(Optional.of(wallet));
        when(assetPositionRepository.findAllByWallet(wallet)).thenReturn(List.of());

        var response = walletService.infoBasica(1L);

        assertThat(response.patrimonioTotal()).isEqualByComparingTo("0.00");
        assertThat(response.rendaMensalEst()).isEqualByComparingTo("0.00");
        assertThat(response.ativosCarteira()).isZero();
        assertThat(response.distribuicao()).isEmpty();
    }

    @Test
    void should_throw_when_wallet_does_not_exist() {
        when(walletRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> walletService.infoBasica(99L))
                .isInstanceOf(WalletNotFoundException.class);
    }
}
