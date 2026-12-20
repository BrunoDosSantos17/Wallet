package com.brunoSantos.wallet_app.wallet.refresh;

import com.brunoSantos.wallet_app.asset.service.AssetPriceService;
import com.brunoSantos.wallet_app.position.domain.AssetPosition;
import com.brunoSantos.wallet_app.wallet.dto.PriceRefreshResult;
import com.brunoSantos.wallet_app.wallet.dto.WalletBasicInfoResponse;
import com.brunoSantos.wallet_app.wallet.dto.WalletPriceRefreshResponse;
import com.brunoSantos.wallet_app.wallet.refresh.enums.RefreshStatus;
import com.brunoSantos.wallet_app.wallet.service.WalletService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@RequiredArgsConstructor
@Service
public class WalletPriceRefreshService {

    private final WalletService walletService;
    private final AssetPriceService assetPriceService;

    public PriceRefreshResult refreshPrices(Long walletId) {
        Set<String> seen = new LinkedHashSet<>();
        List<String> failures = new ArrayList<>();
        int timeouts = 0;
        boolean updated = false;
        for (AssetPosition position : walletService.positivePositions(walletId)) {
            var asset = position.getAsset();
            if (!seen.add(asset.getTicker())) continue;
            switch (assetPriceService.refreshPrice(asset)) {
                case SKIPPED -> { continue; }
                case UPDATED -> updated = true;
                case FAILED -> failures.add(asset.getTicker());
                case TIMEOUT -> {
                    failures.add(asset.getTicker());
                    timeouts++;
                }
            }
        }

        RefreshStatus status = RefreshStatus.AVAILABLE;
        if (!updated && !failures.isEmpty()) {
            status = timeouts == failures.size() ? RefreshStatus.TIMEOUT : RefreshStatus.PROVIDER_FAILURE;
        }
        return new PriceRefreshResult(new WalletPriceRefreshResponse(walletService.infoBasica(walletId), failures), status);
    }

    public WalletBasicInfoResponse atualizarInfoBasica(Long walletId) {
        walletService.positivePositions(walletId).stream()
                .map(position -> position.getAsset().getTicker())
                .distinct()
                .forEach(assetPriceService::updatePrice);
        return walletService.infoBasica(walletId);
    }
}
