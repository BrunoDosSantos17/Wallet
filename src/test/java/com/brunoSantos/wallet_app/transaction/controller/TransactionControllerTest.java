package com.brunoSantos.wallet_app.transaction.controller;

import com.brunoSantos.wallet_app.asset.domain.Asset;
import com.brunoSantos.wallet_app.transaction.domain.Transaction;
import com.brunoSantos.wallet_app.transaction.domain.TransactionType;
import com.brunoSantos.wallet_app.transaction.exception.TransactionConflictException;
import com.brunoSantos.wallet_app.transaction.service.TransactionService;
import com.brunoSantos.wallet_app.wallet.domain.Wallet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(TransactionController.class)
class TransactionControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private TransactionService transactionService;

    @MockitoBean
    private com.brunoSantos.wallet_app.transaction.service.TransactionExchangeRateService exchangeRates;

    @Test
    void should_return_buy_with_separate_effective_and_registration_dates() throws Exception {
        var saved = Transaction.builder().id(42L)
                .wallet(Wallet.builder().name("Principal").build())
                .asset(Asset.builder().ticker("PETR4").name("Petrobras").build())
                .type(TransactionType.BUY).quantity(BigDecimal.TEN)
                .price(new BigDecimal("38.75"))
                .date(LocalDate.of(2026, 11, 14))
                .dataTransaction(LocalDate.of(2026, 10, 30)).build();
        when(transactionService.create(argThat(request -> request != null
                && request.walletId() == 7L && "PETR4".equals(request.ticker())
                && request.type() == TransactionType.BUY
                && "30/10/2026".equals(request.date())))).thenReturn(saved);

        mockMvc.perform(post("/transactions").contentType("application/json")
                        .content("""
                                {"walletId":7,"ticker":"PETR4","type":"BUY","assetType":"stock",
                                 "currency":"BRL","lastPrice":null,"quantity":10,"price":38.75,"date":"30/10/2026"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Location"))
                .andExpect(jsonPath("$.id").value(42))
                .andExpect(jsonPath("$.type").value("BUY"))
                .andExpect(jsonPath("$.ticker").value("PETR4"))
                .andExpect(jsonPath("$.transactionDate").value("2026-10-30"))
                .andExpect(jsonPath("$.date").value("2026-11-14"))
                .andExpect(jsonPath("$.nameWallet").value("Principal"))
                .andExpect(jsonPath("$.nameAsset").value("Petrobras"))
                .andExpect(jsonPath("$.quantity").value(10))
                .andExpect(jsonPath("$.price").value(38.75));
        verify(transactionService).create(argThat(request -> request != null && request.walletId() == 7L));
    }

    @Test
    void explicit_null_type_and_iso_input_date_are_rejected_before_trading() throws Exception {
        mockMvc.perform(post("/transactions").contentType("application/json")
                        .content("""
                                {"walletId":7,"ticker":"PETR4","type":null,"assetType":"stock",
                                 "currency":"BRL","quantity":1,"price":38.75,"date":"2026-10-30"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors[*].field", org.hamcrest.Matchers.containsInAnyOrder("type", "date")));
        verifyNoInteractions(transactionService, exchangeRates);
    }

    @Test
    void should_preserve_transaction_error_response() throws Exception {
        when(transactionService.create(argThat(request -> request != null && request.type() == TransactionType.SELL)))
                .thenThrow(new TransactionConflictException("date", "Operação retroativa não permitida"));

        mockMvc.perform(post("/transactions").contentType("application/json")
                        .content("""
                                {"walletId":7,"ticker":"PETR4","type":"SELL","assetType":"stock","currency":"BRL",
                                 "quantity":1,"price":38.75,"date":"30/10/2026"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errors[0].field").value("date"))
                .andExpect(jsonPath("$.message").value("Operação retroativa não permitida"));
    }

    @Test
    void should_reject_above_million_at_rest_boundary_without_invoking_service() throws Exception {
        for (String price : new String[]{"1000000.01", "1000001", "9007199254740993.12"}) {
            mockMvc.perform(post("/transactions").contentType("application/json")
                            .content("""
                                    {"walletId":1,"ticker":"PETR4","type":"BUY","assetType":"stock","currency":"BRL",
                                     "date":"30/10/2026","quantity":1,"price":%s}
                                    """.formatted(price)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors[0].field").value("price"));
        }
        verifyNoInteractions(transactionService);
    }

    @Test
    void should_reject_missing_required_fields_at_the_rest_boundary() throws Exception {
        mockMvc.perform(post("/transactions")
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.errors[*].field", org.hamcrest.Matchers.containsInAnyOrder(
                        "walletId", "ticker", "type", "assetType", "quantity", "price", "currency", "date")));

        verifyNoInteractions(transactionService);
    }

    @Test
    void should_reject_non_positive_quantity_and_price_at_the_rest_boundary() throws Exception {
        mockMvc.perform(post("/transactions")
                        .contentType("application/json")
                        .content("""
                                {"walletId":1,"ticker":"PETR4","type":"BUY","assetType":"stock","currency":"BRL","date":"30/10/2026",
                                 "quantity":0,"price":-1}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[*].field", org.hamcrest.Matchers.containsInAnyOrder("quantity", "price")));

        verifyNoInteractions(transactionService);
    }
}
