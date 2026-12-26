package com.brunoSantos.wallet_app.asset.service;

import com.brunoSantos.wallet_app.asset.domain.Asset;
import com.brunoSantos.wallet_app.asset.domain.AssetType;
import com.brunoSantos.wallet_app.asset.provider.AssetProvider;
import com.brunoSantos.wallet_app.asset.provider.AssetTickerResult;
import com.brunoSantos.wallet_app.asset.refresh.RefreshOutcome;
import com.brunoSantos.wallet_app.asset.repository.AssetRepository;
import com.brunoSantos.wallet_app.shared.exception.TicketNotFoundException;
import com.brunoSantos.wallet_app.shared.exception.ProviderFailure;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;

import java.time.LocalDateTime;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class AssetPriceService {

    private final AssetRepository assetRepository;
    private final AssetProvider priceProvider;

    public Asset updatePrice(String ticker) {

        var asset = assetRepository.findByTicker(ticker)
                .orElseThrow(() -> new TicketNotFoundException(404, "Ativo não encontrado"));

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
            return ProviderFailure.classify(ex) == ProviderFailure.TIMEOUT ? RefreshOutcome.TIMEOUT : RefreshOutcome.FAILED;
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

}
