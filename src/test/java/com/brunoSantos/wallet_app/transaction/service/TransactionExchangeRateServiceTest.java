package com.brunoSantos.wallet_app.transaction.service;

import com.brunoSantos.wallet_app.integration.awesomeapi.client.AwesomeApiClient;
import com.brunoSantos.wallet_app.integration.awesomeapi.dto.RawCurrencyQuote;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.Map;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

class TransactionExchangeRateServiceTest {
    @Test void rejects_unavailable_missing_wrong_pair_and_nonpositive_quotes() {
        var client=mock(AwesomeApiClient.class);
        var service=new TransactionExchangeRateService(client);
        when(client.getRawQuote("USD-BRL")).thenReturn(null);
        assertThatThrownBy(service::currentRate).hasMessageContaining("502");
        when(client.getRawQuote("USD-BRL")).thenReturn(Map.of());
        assertThatThrownBy(service::currentRate).hasMessageContaining("indisponível");
        for(var quote:new RawCurrencyQuote[]{new RawCurrencyQuote("EUR","BRL",BigDecimal.ONE),
                new RawCurrencyQuote("USD","EUR",BigDecimal.ONE),new RawCurrencyQuote("USD","BRL",null),
                new RawCurrencyQuote("USD","BRL",BigDecimal.ZERO),new RawCurrencyQuote("USD","BRL",BigDecimal.ONE.negate())}) {
            when(client.getRawQuote("USD-BRL")).thenReturn(Map.of("USDBRL",quote));
            assertThatThrownBy(service::currentRate).hasMessageContaining("indisponível");
        }
    }
}
