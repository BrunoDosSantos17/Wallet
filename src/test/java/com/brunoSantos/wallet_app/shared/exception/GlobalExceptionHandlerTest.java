package com.brunoSantos.wallet_app.shared.exception;

import com.brunoSantos.wallet_app.dividend.controller.DividendSyncController;
import com.brunoSantos.wallet_app.dividend.service.DividendSyncService;
import com.brunoSantos.wallet_app.imports.controller.ImportController;
import com.brunoSantos.wallet_app.imports.service.ImportService;
import com.brunoSantos.wallet_app.integration.awesomeapi.client.AwesomeApiClient;
import com.brunoSantos.wallet_app.integration.awesomeapi.controller.CurrencyController;
import com.brunoSantos.wallet_app.integration.awesomeapi.service.AwesomeApiService;
import com.brunoSantos.wallet_app.transaction.controller.TransactionController;
import com.brunoSantos.wallet_app.transaction.service.TransactionExchangeRateService;
import com.brunoSantos.wallet_app.transaction.service.TransactionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.multipart.MultipartException;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.aMapWithSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest({TransactionController.class, CurrencyController.class, ImportController.class, DividendSyncController.class})
@Import({AwesomeApiService.class, TransactionExchangeRateService.class})
class GlobalExceptionHandlerTest {
    private static final String SECRET = "https://internal.invalid/?token=private";
    @Autowired MockMvc mvc;
    @MockitoBean AwesomeApiClient provider;
    @MockitoBean TransactionService transactions;
    @MockitoBean ImportService imports;
    @MockitoBean DividendSyncService dividends;

    @Test
    void provider_failures_are_classified_by_cause_not_by_message_and_internal_errors_stay_500() throws Exception {
        when(provider.getRawQuote("USD-BRL"))
                .thenThrow(new RestClientException(SECRET + " timeout"))
                .thenThrow(new ResourceAccessException(SECRET, new ConnectException()))
                .thenThrow(new ResourceAccessException(SECRET, new SocketTimeoutException()))
                .thenThrow(new HttpServerErrorException(HttpStatus.GATEWAY_TIMEOUT, SECRET))
                .thenThrow(new IllegalStateException(SECRET))
                .thenReturn(Map.of());
        for (int status : new int[]{502, 503, 504, 504, 500, 502}) {
            var result = mvc.perform(get("/transactions/exchange-rate"))
                    .andExpect(status().is(status))
                    .andExpect(jsonPath("$", aMapWithSize(4)))
                    .andExpect(jsonPath("$.status").value(status))
                    .andExpect(jsonPath("$.code").value(HttpStatus.valueOf(status).name()))
                    .andExpect(jsonPath("$.message").isNotEmpty())
                    .andExpect(jsonPath("$.errors").isEmpty()).andReturn();
            assertThat(result.getResponse().getContentAsString()).doesNotContain("https", "token", "private", "Exception", "trace");
        }
    }

    @Test
    void malformed_json_and_unknown_enums_do_not_echo_raw_input() throws Exception {
        for (var input : Map.of("body", "{", "currency", "{\"currency\":\"" + SECRET + "\"}",
                "conversion.mode", "{\"conversion\":{\"mode\":\"" + SECRET + "\"}}",
                "quantity", "{\"quantity\":\"" + SECRET + "\"}").entrySet()) {
            var result = mvc.perform(post("/transactions").contentType("application/json").content(input.getValue()))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_JSON"))
                    .andExpect(jsonPath("$.errors[0].field").value(input.getKey()))
                    .andExpect(jsonPath("$.errors[0].message").isNotEmpty()).andReturn();
            assertThat(result.getResponse().getContentAsString()).doesNotContain("private", "https", "Exception");
        }
        verifyNoInteractions(transactions);
    }

    @Test
    void query_currency_and_multipart_bindings_report_the_parameter() throws Exception {
        mvc.perform(get("/wallet/1/transactions?page=secret")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("page"));
        mvc.perform(post("/dividendos/posicoes/1/sincronizar")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("inicio"));
        mvc.perform(get("/currencies/USDBRL")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("pair"));
        mvc.perform(multipart("/wallet/1/import")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("file"));
        mvc.perform(post("/wallet/1/import").contentType("text/plain")).andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.status").value(415));
        verifyNoInteractions(transactions, imports, dividends, provider);
    }

    @Test
    void missing_quotes_and_invalid_responses_are_distinct() throws Exception {
        when(provider.getLatestQuote("USD-BRL")).thenReturn(Map.of()).thenReturn(null);
        mvc.perform(get("/currencies/USD-BRL")).andExpect(status().isNotFound()).andExpect(jsonPath("$.status").value(404));
        mvc.perform(get("/currencies/USD-BRL")).andExpect(status().isBadGateway()).andExpect(jsonPath("$.status").value(502));
    }

    @Test
    void malformed_multipart_does_not_return_parser_details() throws Exception {
        when(imports.importTransactions(any(), any())).thenThrow(new MultipartException(SECRET));
        var result = mvc.perform(multipart("/wallet/1/import").file("file", new byte[]{1}))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("file")).andReturn();
        assertThat(result.getResponse().getContentAsString()).doesNotContain("private", "https");
    }
}
