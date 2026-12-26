package com.brunoSantos.wallet_app.transaction.controller;

import com.brunoSantos.wallet_app.transaction.dto.CreateTransactionRequest;
import com.brunoSantos.wallet_app.transaction.dto.TransactionResponse;
import com.brunoSantos.wallet_app.transaction.dto.TransactionOptions;
import com.brunoSantos.wallet_app.transaction.service.TransactionExchangeRateService;
import com.brunoSantos.wallet_app.transaction.service.TransactionService;
import com.brunoSantos.wallet_app.shared.config.OpenApiConfiguration.ApiErrors;
import com.brunoSantos.wallet_app.shared.dto.ErrorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.ResponseStatus;

@RestController
@RequiredArgsConstructor
@Tag(name = "Transações", description = "Registro de operações de ativos")
public class TransactionController {

    private final TransactionService transactionService;

    private final TransactionExchangeRateService exchangeRates;

    @GetMapping("/transactions/options")
    public TransactionOptions options() {
        return TransactionOptions.available();
    }

    @GetMapping("/transactions/exchange-rate")
    @ApiErrors({502, 503, 504})
    public java.util.Map<String, String> exchangeRate() {
        return java.util.Map.of("rate", exchangeRates.currentRate().toPlainString());
    }

    @PostMapping("/transactions")
    @ResponseStatus(HttpStatus.CREATED)
    @ApiErrors({400, 404, 415, 502, 503, 504})
    @ApiResponse(responseCode = "201", description = "Operação registrada, sem GET individual",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = TransactionResponse.class)))
    @ApiResponse(responseCode = "409", description = "Conflito ou desafio CONVERSION_REQUIRED com positionVersion e operationKey",
            content = @Content(mediaType = "application/json",
                    schema = @Schema(anyOf = {ErrorResponse.class, ErrorResponse.ConversionRequired.class})))
    @Operation(summary = "Registrar transação")
    public TransactionResponse create(@RequestBody @Valid CreateTransactionRequest request) {

        var transaction = transactionService.create(request);

        return TransactionResponse.fromEntity(transaction);
    }

    @GetMapping("/wallet/{walletId}/transactions")
    @ApiErrors({400, 404})
    @Operation(summary = "Listar histórico de transações da carteira",
            description = "from/to: yyyy-MM-dd inclusivos sobre transactionDate. type: BUY ou SELL. page >= 0; size de 1 a 100.")
    public PagedModel<TransactionResponse> history(
            @PathVariable @Positive Long walletId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String ticker,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to) {
        return new PagedModel<>(transactionService.findHistory(walletId, page, size, ticker, type, from, to));
    }
}
