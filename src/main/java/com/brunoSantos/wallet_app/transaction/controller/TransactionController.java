package com.brunoSantos.wallet_app.transaction.controller;

import com.brunoSantos.wallet_app.transaction.dto.CreateTransactionRequest;
import com.brunoSantos.wallet_app.transaction.dto.TransactionResponse;
import com.brunoSantos.wallet_app.transaction.dto.TransactionOptions;
import com.brunoSantos.wallet_app.transaction.service.TransactionExchangeRateService;
import com.brunoSantos.wallet_app.transaction.service.TransactionService;
import com.brunoSantos.wallet_app.wallet.exception.WalletNotFoundException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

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
    public java.util.Map<String, String> exchangeRate() {
        return java.util.Map.of("rate", exchangeRates.currentRate().toPlainString());
    }

    @PostMapping("/transactions")
    @Operation(summary = "Registrar transação")
    public TransactionResponse create(@RequestBody @Valid CreateTransactionRequest request) {

        var transaction = transactionService.create(request);

        return TransactionResponse.fromEntity(transaction);
    }

    @GetMapping("/wallet/{walletId}/transactions")
    @Operation(summary = "Listar histórico de transações da carteira")
    public PagedModel<TransactionResponse> history(
            @PathVariable Long walletId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String ticker,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to) {
        try {
            return new PagedModel<>(transactionService.findHistory(walletId, page, size, ticker, type, from, to));
        } catch (WalletNotFoundException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Carteira não encontrada", ex);
        }
    }
}
