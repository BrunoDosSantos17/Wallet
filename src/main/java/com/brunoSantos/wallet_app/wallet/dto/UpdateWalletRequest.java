package com.brunoSantos.wallet_app.wallet.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record UpdateWalletRequest(
        @NotBlank(message = "Nome é obrigatório.")
        @Size(max = 255, message = "Nome deve ter até 255 caracteres.") String name,
        @NotNull(message = "Identificador é obrigatório.")
        @Positive(message = "Identificador deve ser positivo.") Long id
) {
}
