package com.brunoSantos.wallet_app.asset.service;

import com.brunoSantos.wallet_app.asset.domain.Asset;
import com.brunoSantos.wallet_app.asset.domain.AssetType;
import com.brunoSantos.wallet_app.asset.provider.AssetProvider;
import com.brunoSantos.wallet_app.asset.provider.AssetTickerResult;
import com.brunoSantos.wallet_app.asset.refresh.RefreshOutcome;
import com.brunoSantos.wallet_app.asset.repository.AssetRepository;
import com.brunoSantos.wallet_app.shared.exception.TicketNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.concurrent.TimeoutException;

@Service
@RequiredArgsConstructor
public class AssetPriceService {

    private final AssetRepository assetRepository;
    private final AssetProvider priceProvider;

    public Asset updatePrice(String ticker) {

        var asset = assetRepository.findByTicker(ticker)
                .orElseThrow();

        if (asset.getType() == AssetType.STOCK_ABROAD) return asset;

        return saveQuote(asset, priceProvider.validate(ticker)).orElse(asset);
    }

    public RefreshOutcome refreshPrice(Asset asset) {
        if (asset.getType() == AssetType.STOCK_ABROAD) return RefreshOutcome.SKIPPED;

        AssetTickerResult quote;
        try {
            // The scalar getPrice contract discards currency; never use it for persistence.
            quote = priceProvider.validate(asset.getTicker());
        } catch (TicketNotFoundException | RestClientException ex) {
            return isTimeout(ex) ? RefreshOutcome.TIMEOUT : RefreshOutcome.FAILED;
        }
        return saveQuote(asset, quote).isPresent() ? RefreshOutcome.UPDATED : RefreshOutcome.FAILED;
    }

    private Optional<Asset> saveQuote(Asset asset, AssetTickerResult quote) {
        if (quote == null || !Boolean.TRUE.equals(quote.isActive()) || quote.symbol() == null
                || !asset.getTicker().equalsIgnoreCase(quote.symbol())
                || !asset.updatePrice(quote.lastPrice(), quote.currency(), LocalDateTime.now())) {
            return Optional.empty();
        }
        return Optional.of(assetRepository.save(asset));
    }

    private boolean isTimeout(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException || cause instanceof HttpTimeoutException
                    || cause instanceof TimeoutException) return true;
            if (cause instanceof RestClientResponseException response
                    && (response.getStatusCode().value() == 408 || response.getStatusCode().value() == 504)) return true;
        }
        return false;
    }

}
