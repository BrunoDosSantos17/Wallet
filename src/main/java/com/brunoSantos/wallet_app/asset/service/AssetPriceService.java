package com.brunoSantos.wallet_app.asset.service;

import com.brunoSantos.wallet_app.asset.domain.Asset;
import com.brunoSantos.wallet_app.asset.domain.AssetType;
import com.brunoSantos.wallet_app.asset.provider.AssetProvider;
import com.brunoSantos.wallet_app.asset.repository.AssetRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class AssetPriceService {

    private final AssetRepository assetRepository;
    private final AssetProvider priceProvider;

    public Asset updatePrice(String ticker) {

        var asset = assetRepository.findByTicker(ticker)
                .orElseThrow();

        if (asset.getType() == AssetType.STOCK_ABROAD) return asset;

        // The scalar getPrice contract discards currency; never use it for persistence.
        var quote = priceProvider.validate(ticker);
        if (quote == null || !Boolean.TRUE.equals(quote.isActive()) || quote.symbol() == null
                || !asset.getTicker().equalsIgnoreCase(quote.symbol())
                || !asset.updatePrice(quote.lastPrice(), quote.currency(), LocalDateTime.now())) return asset;

        return assetRepository.save(asset);
    }

}
