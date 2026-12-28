package com.brunoSantos.wallet_app.wallet.dto;


import com.brunoSantos.wallet_app.wallet.domain.WalletName;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import org.hibernate.validator.constraints.CodePointLength;

public record CreateWalletRequest(
        @NotEmpty(message = WalletName.REQUIRED)
        @CodePointLength(max = WalletName.MAX_LENGTH, message = WalletName.TOO_LONG)
        @Pattern(regexp = WalletName.WITHOUT_NUL, message = WalletName.INVALID_CHARACTER)
        @Schema(description = WalletName.DESCRIPTION, minLength = 1, requiredMode = Schema.RequiredMode.REQUIRED)
        String name
) {
    public CreateWalletRequest {
        name = WalletName.normalize(name);
    }
}
