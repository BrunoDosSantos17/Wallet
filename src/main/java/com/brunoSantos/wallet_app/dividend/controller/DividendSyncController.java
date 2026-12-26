package com.brunoSantos.wallet_app.dividend.controller;

import com.brunoSantos.wallet_app.dividend.service.DividendSyncService;
import com.brunoSantos.wallet_app.shared.config.OpenApiConfiguration.ApiErrors;
import jakarta.validation.constraints.Positive;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;

@RestController
@RequestMapping("/dividendos")
public class DividendSyncController {
    private final DividendSyncService service;

    public DividendSyncController(DividendSyncService service) { this.service = service; }

    @PostMapping("/posicoes/{id}/sincronizar")
    @ApiErrors({400, 404, 409, 502, 503, 504})
    public DividendSyncService.SyncResult sync(@PathVariable @Positive Long id,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate inicio) {
        return service.sync(id, inicio);
    }
}
