package com.brunoSantos.wallet_app.wallet.controller;

import com.brunoSantos.wallet_app.asset.service.AssetPriceScheduler;
import com.brunoSantos.wallet_app.wallet.dto.PriceRefreshResult;
import com.brunoSantos.wallet_app.wallet.dto.WalletBasicInfoResponse;
import com.brunoSantos.wallet_app.wallet.dto.WalletPriceRefreshResponse;
import com.brunoSantos.wallet_app.wallet.exception.WalletNotFoundException;
import com.brunoSantos.wallet_app.wallet.refresh.enums.RefreshStatus;
import com.brunoSantos.wallet_app.wallet.refresh.WalletPriceRefreshService;
import com.brunoSantos.wallet_app.wallet.service.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;

import static org.hamcrest.Matchers.aMapWithSize;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(WalletController.class)
class WalletSynchronizationTest {
    @Autowired MockMvc mvc;
    @MockitoBean WalletService wallets;
    @MockitoBean WalletPriceRefreshService priceRefreshService;
    @MockitoBean AssetPriceScheduler scheduler;

    private final WalletBasicInfoResponse summary = new WalletBasicInfoResponse(
            BigDecimal.TEN, BigDecimal.ZERO, 1, List.of(), List.of());

    @Test
    void scheduler_state_is_read_on_every_request_and_not_cacheable() throws Exception {
        when(scheduler.isEnabled()).thenReturn(false, true);
        for (boolean enabled : List.of(false, true)) {
            mvc.perform(get("/wallet/scheduler/asset-price"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$", aMapWithSize(1)))
                    .andExpect(jsonPath("$.enabled").value(enabled));
        }
        verifyNoInteractions(wallets, priceRefreshService);
    }

    @Test
    void scheduler_commands_bind_actions_and_return_plain_text_not_state_json() throws Exception {
        when(scheduler.disable()).thenReturn(true);
        mvc.perform(post("/wallet/scheduler/asset-price/desativar"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(content().string("Atualização automática de preços desativada"));
        verify(scheduler).disable();

        mvc.perform(post("/wallet/scheduler/asset-price/ATIVAR"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(content().string("Atualização automática de preços ativada"));
        verify(scheduler).start();
        verifyNoInteractions(wallets, priceRefreshService);
    }

    @Test
    void provider_errors_keep_the_same_two_field_response_as_success() throws Exception {
        var failure = new WalletPriceRefreshResponse(summary, List.of("ABC3"));
        when(priceRefreshService.refreshPrices(1L))
                .thenReturn(new PriceRefreshResult(failure, RefreshStatus.PROVIDER_FAILURE))
                .thenReturn(new PriceRefreshResult(failure, RefreshStatus.TIMEOUT));
        for (int code : List.of(502, 504)) {
            mvc.perform(post("/wallet/1/price-refresh"))
                    .andExpect(status().is(code))
                    .andExpect(jsonPath("$", aMapWithSize(2)))
                    .andExpect(jsonPath("$.failedTickers[0]").value("ABC3"))
                    .andExpect(jsonPath("$.summary.patrimonioTotal").value(10))
                    .andExpect(jsonPath("$.summary.avisos").isEmpty());
        }
        verifyNoInteractions(scheduler);
    }

    @Test
    void both_routes_use_not_found_and_legacy_get_keeps_plain_summary() throws Exception {
        when(priceRefreshService.refreshPrices(99L)).thenThrow(new WalletNotFoundException());
        when(priceRefreshService.atualizarInfoBasica(99L)).thenThrow(new WalletNotFoundException());
        when(priceRefreshService.atualizarInfoBasica(1L)).thenReturn(summary);

        mvc.perform(post("/wallet/99/price-refresh")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Carteira não encontrada"));
        mvc.perform(get("/wallet/infoBasica/99/atualizar")).andExpect(status().isNotFound());
        mvc.perform(get("/wallet/infoBasica/1/atualizar")).andExpect(status().isOk())
                .andExpect(jsonPath("$.patrimonioTotal").value(10))
                .andExpect(jsonPath("$.summary").doesNotExist())
                .andExpect(jsonPath("$.failedTickers").doesNotExist());
        mvc.perform(get("/wallet/1/price-refresh")).andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "POST"))
                .andExpect(jsonPath("$.status").value(405)).andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
    }
}
