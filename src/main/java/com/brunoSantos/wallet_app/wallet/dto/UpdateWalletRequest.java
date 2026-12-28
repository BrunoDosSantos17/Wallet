package com.brunoSantos.wallet_app.wallet.dto;

import com.brunoSantos.wallet_app.wallet.domain.WalletName;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import org.hibernate.validator.constraints.CodePointLength;

public record UpdateWalletRequest(
        @NotEmpty(message = WalletName.REQUIRED)
        @CodePointLength(max = WalletName.MAX_LENGTH, message = WalletName.TOO_LONG)
        @Pattern(regexp = WalletName.WITHOUT_NUL, message = WalletName.INVALID_CHARACTER)
        @Schema(description = WalletName.DESCRIPTION, minLength = 1, requiredMode = Schema.RequiredMode.REQUIRED)
        String name,
        @NotNull(message = "Identificador é obrigatório.")
        @Positive(message = "Identificador deve ser positivo.") Long id
) {
    public UpdateWalletRequest {
        name = WalletName.normalize(name);
    }
}
