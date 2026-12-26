package com.brunoSantos.wallet_app.integration.brapi.service;

import com.brunoSantos.wallet_app.asset.domain.AssetType;
import com.brunoSantos.wallet_app.integration.brapi.client.BrapiClient;
import com.brunoSantos.wallet_app.integration.brapi.dto.BrapiDividendResponses.Data;
import com.brunoSantos.wallet_app.integration.brapi.dto.BrapiDividendResponses.Event;
import com.brunoSantos.wallet_app.integration.brapi.dto.BrapiDividendResponses.Fiis;
import com.brunoSantos.wallet_app.integration.brapi.dto.BrapiDividendResponses.Result;
import com.brunoSantos.wallet_app.integration.brapi.dto.BrapiDividendResponses.Stocks;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BrapiDividendProviderTest {
    private static final LocalDate START = LocalDate.parse("2026-10-01");
    private static final LocalDate END = LocalDate.parse("2026-10-31");
    private static final String TOKEN = "T5_SYNTHETIC_TOKEN";
    private final BrapiClient client = mock(BrapiClient.class);
    private final BrapiDividendProvider provider = new BrapiDividendProvider(client, TOKEN);

    @Test
    void empty_stock_dividends_are_valid_but_missing_dividends_are_not() {
        when(client.getStockDividends("PETR4", START.toString(), END.toString(), "true", "Bearer " + TOKEN))
                .thenReturn(new Stocks(List.of(new Result("PETR4", "PETR4", new Data(List.of())))),
                        new Stocks(List.of(new Result("PETR4", "PETR4", new Data(null)))));

        assertThat(provider.getEvents("PETR4", AssetType.STOCK, START, END)).isEmpty();
        assertThatThrownBy(() -> provider.getEvents("PETR4", AssetType.STOCK, START, END))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
                    assertThat(ex.getStatusCode().value()).isEqualTo(502);
                    assertThat(ex.getReason()).isEqualTo("Resposta de proventos incompleta ou ativo divergente");
                });
    }

    @Test
    void empty_fii_dividends_are_valid_but_an_invalid_event_date_is_not() {
        var malformed = new Event("HGLG11", "Rendimento", "T5_SYNTHETIC_BAD_DATE", "2026-10-15",
                null, null, null, "T5_SYNTHETIC_BODY", BigDecimal.ONE);
        when(client.getFiiDividends("HGLG11", START.toString(), END.toString(), "Bearer " + TOKEN))
                .thenReturn(new Fiis(List.of()), new Fiis(List.of(malformed)));

        assertThat(provider.getEvents("HGLG11", AssetType.FII, START, END)).isEmpty();
        assertThatThrownBy(() -> provider.getEvents("HGLG11", AssetType.FII, START, END))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
                    assertThat(ex.getStatusCode().value()).isEqualTo(502);
                    assertThat(ex.getReason()).isEqualTo("Data do evento ausente ou inválida");
                    assertThat(ex.getCause()).isNull();
                });
    }
}
