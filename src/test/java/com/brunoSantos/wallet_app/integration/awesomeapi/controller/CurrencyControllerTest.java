package com.brunoSantos.wallet_app.integration.awesomeapi.controller;

import com.brunoSantos.wallet_app.integration.awesomeapi.client.AwesomeApiClient;
import com.brunoSantos.wallet_app.integration.awesomeapi.dto.AwesomeApiQuote;
import com.brunoSantos.wallet_app.integration.awesomeapi.service.AwesomeApiService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.ResourceAccessException;

import java.math.BigDecimal;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.json.JsonCompareMode.STRICT;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(CurrencyController.class)
@Import(AwesomeApiService.class)
class CurrencyControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean AwesomeApiClient client;

    @Test
    void normalizes_pair_and_serializes_provider_names_and_rounded_numbers() throws Exception {
        var quote = new AwesomeApiQuote("EUR", "BRL", "Euro/Real",
                new BigDecimal("6.123"), new BigDecimal("5.987"), new BigDecimal("-0.031"),
                new BigDecimal("-0.51"), new BigDecimal("6.001"), new BigDecimal("6.011"),
                "1618315045", "2021-04-13 08:57:27");
        when(client.getLatestQuote("EUR-BRL")).thenReturn(Map.of("EURBRL", quote));

        mvc.perform(get("/currencies/eur-brl")).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {"code":"EUR","codein":"BRL","name":"Euro/Real","high":6.123,"low":5.987,
                         "varBid":-0.031,"pctChange":-0.51,"bid":6.01,"ask":6.02,
                         "timestamp":"1618315045","create_date":"2021-04-13 08:57:27"}
                        """, STRICT));
        verify(client).getLatestQuote("EUR-BRL");
    }

    @Test
    void valid_bid_preserves_explicit_nulls_for_missing_optional_data() throws Exception {
        when(client.getLatestQuote("USD-BRL")).thenReturn(Map.of("USDBRL", quote("BRL", BigDecimal.ONE)));

        mvc.perform(get("/currencies/USD-BRL")).andExpect(status().isOk())
                .andExpect(content().json("""
                        {"code":"USD","codein":"BRL","name":null,"high":null,"low":null,
                         "varBid":null,"pctChange":null,"bid":1,"ask":null,"timestamp":null,"create_date":null}
                        """, STRICT));
    }

    @ParameterizedTest
    @CsvSource({"USDEUR,EUR,5", "USDBRL,EUR,5", "USDBRL,BRL,", "USDBRL,BRL,0", "USDBRL,BRL,-1"})
    void missing_or_inconsistent_quote_is_bad_gateway(String key, String codeIn, BigDecimal bid) throws Exception {
        when(client.getLatestQuote("USD-BRL")).thenReturn(Map.of(key, quote(codeIn, bid)));

        mvc.perform(get("/currencies/USD-BRL")).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.status").value(502))
                .andExpect(jsonPath("$.code").value("BAD_GATEWAY"))
                .andExpect(jsonPath("$.errors").isEmpty());
    }

    @Test
    void connection_failure_and_timeout_return_safe_provider_errors() throws Exception {
        when(client.getLatestQuote("USD-BRL"))
                .thenThrow(new ResourceAccessException("private-url", new ConnectException()))
                .thenThrow(new ResourceAccessException("private-url", new SocketTimeoutException()));

        for (var expected : List.of(HttpStatus.SERVICE_UNAVAILABLE, HttpStatus.GATEWAY_TIMEOUT)) {
            mvc.perform(get("/currencies/USD-BRL")).andExpect(status().is(expected.value()))
                    .andExpect(jsonPath("$.status").value(expected.value()))
                    .andExpect(jsonPath("$.code").value(expected.name()))
                    .andExpect(jsonPath("$.message").isNotEmpty())
                    .andExpect(jsonPath("$.errors").isEmpty())
                    .andExpect(content().string(not(containsString("private-url"))));
        }
    }

    private AwesomeApiQuote quote(String codeIn, BigDecimal bid) {
        return new AwesomeApiQuote("USD", codeIn, null, null, null, null, null, bid, null, null, null);
    }
}
