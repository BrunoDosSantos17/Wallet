package com.brunoSantos.wallet_app.transaction.service;

import com.brunoSantos.wallet_app.position.domain.AssetPosition;
import com.brunoSantos.wallet_app.transaction.domain.TransactionCurrency;
import com.brunoSantos.wallet_app.transaction.dto.CreateTransactionRequest;
import com.brunoSantos.wallet_app.transaction.dto.ConversionRequest;
import com.brunoSantos.wallet_app.transaction.exception.ConversionRequiredException;
import com.brunoSantos.wallet_app.transaction.exception.TransactionException;
import com.brunoSantos.wallet_app.transaction.exception.TransactionConflictException;
import com.brunoSantos.wallet_app.shared.financial.FinancialPrecision;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class TransactionCurrencyPolicy {
    private final TransactionExchangeRateService exchangeRates;

    public record AppliedPrice(BigDecimal price, TransactionCurrency currency, BigDecimal rate) {}

    /** Called under the wallet write lock, before any managed entity is mutated. */
    public AppliedPrice apply(CreateTransactionRequest request, AssetPosition position, boolean imported) {
        boolean hasBalance = position.getQuantity().signum() > 0;
        if (imported) {
            if (hasBalance && position.getCurrency() != request.currency()) {
                if (request.currency() == null) {
                    throw new TransactionException("Importação sem moeda não pode alterar posição com moeda definida. Reconcilie os dados.");
                }
                throw new TransactionException("Moeda da importação incompatível com a moeda da posição. Reconcilie os dados.");
            }
            return new AppliedPrice(request.price(), request.currency(), null);
        }
        if (hasBalance && position.getCurrency() == null) {
            throw new TransactionConflictException("currency", "A moeda da posição legada é desconhecida. Reconcilie a posição antes de operar.");
        }
        boolean needsConversion = hasBalance && position.getCurrency() == TransactionCurrency.BRL
                && request.currency() == TransactionCurrency.USD;
        if (!needsConversion) {
            if (request.conversion() != null) throw conflict();
            if (hasBalance && position.getCurrency() != request.currency()) {
                throw new TransactionConflictException("currency", "Operação BRL sobre posição USD não é suportada. Nenhuma conversão foi realizada.");
            }
            return new AppliedPrice(request.price(), request.currency(), null);
        }
        String key = operationKey(request, position);
        var confirmation = request.conversion();
        if (confirmation == null) throw new ConversionRequiredException(position.getVersion(), key);
        if (!Objects.equals(position.getVersion(), confirmation.positionVersion())
                || !key.equals(confirmation.operationKey()) || confirmation.mode() == null) throw conflict();
        BigDecimal rate;
        if (confirmation.mode() == ConversionRequest.Mode.CURRENT) {
            // Preview is not authoritative. Always fetch again on confirmed submission.
            rate = exchangeRates.currentRate();
        } else {
            rate = confirmation.rate();
            if (rate == null || rate.signum() <= 0 || rate.scale() > 2) {
                throw new TransactionException("conversion.rate", "Cotação manual deve ser positiva e ter no máximo duas casas decimais.");
            }
        }
        try {
            BigDecimal converted = FinancialPrecision.normalizePrice(request.price().multiply(rate));
            if (converted.signum() <= 0) throw new IllegalArgumentException("Preço convertido deve permanecer positivo.");
            return new AppliedPrice(converted, TransactionCurrency.BRL, rate);
        } catch (IllegalArgumentException ex) {
            throw new TransactionException("conversion.rate", ex.getMessage());
        }
    }

    private ResponseStatusException conflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT,
                "A operação ou posição mudou. Volte ao formulário e solicite uma nova confirmação.");
    }

    private String operationKey(CreateTransactionRequest request, AssetPosition position) {
        String context = String.join("|", request.walletId().toString(), request.ticker().trim().toUpperCase(java.util.Locale.ROOT),
                request.type().name(), String.valueOf(request.assetType()), request.quantity().stripTrailingZeros().toPlainString(),
                request.price().stripTrailingZeros().toPlainString(), String.valueOf(request.date()), request.currency().name(),
                String.valueOf(position.getId()), String.valueOf(position.getVersion()), position.getCurrency().name());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(context.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
