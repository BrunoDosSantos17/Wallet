package com.brunoSantos.wallet_app.transaction.controller;

import com.brunoSantos.wallet_app.transaction.dto.TransactionResponse;
import com.brunoSantos.wallet_app.transaction.service.TransactionService;
import com.brunoSantos.wallet_app.wallet.exception.WalletNotFoundException;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequiredArgsConstructor
public class TransactionHistoryController {
    private final TransactionService transactionService;

    @GetMapping("/wallet/{walletId}/transactions")
    @Operation(summary = "Listar histórico de transações da carteira")
    public PagedModel<TransactionResponse> history(
            @PathVariable Long walletId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Página inválida ou tamanho fora do intervalo de 1 a 100");
        }
        try {
            return new PagedModel<>(transactionService.findHistory(walletId, PageRequest.of(page, size)));
        } catch (WalletNotFoundException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Carteira não encontrada", ex);
        }
    }
}
