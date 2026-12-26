package com.brunoSantos.wallet_app.asset.service;

import com.brunoSantos.wallet_app.asset.domain.Asset;
import com.brunoSantos.wallet_app.asset.repository.AssetRepository;
import com.brunoSantos.wallet_app.shared.exception.ProviderFailure;
import com.brunoSantos.wallet_app.shared.exception.TicketNotFoundException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.regex.Pattern;

@Slf4j
@Component
@RequiredArgsConstructor
public class AssetPriceScheduler {

    private static final Pattern LISTED_TICKER = Pattern.compile("[A-Z]{4}[0-9]{1,2}");

    private final AssetRepository assetRepository;
    private final AssetPriceService assetPriceService;
    private final TaskScheduler taskScheduler;

    @Value("${wallet.assets.price-update-delay:300000}")
    private long updateDelayMillis;

    @Value("${wallet.assets.price-update-initial-delay:300000}")
    private long initialDelayMillis;

    private ScheduledFuture<?> scheduledTask;
    private boolean enabled;

    @PostConstruct
    public synchronized void start() {
        if (!enabled) {
            Instant firstExecution = Instant.now().plusMillis(initialDelayMillis);
            scheduledTask = taskScheduler.scheduleWithFixedDelay(
                    this::updateAssetPrices,
                    firstExecution,
                    Duration.ofMillis(updateDelayMillis)
            );
            enabled = true;
        }
    }

    public void updateAssetPrices() {
        List<Asset> assets;
        try {
            assets = assetRepository.findAll();
        } catch (RuntimeException ex) {
            log.error("asset_price_scheduler_load_failed category=INTERNAL_ERROR");
            return;
        }
        int assetIndex = 0;
        for (Asset asset : assets) {
            assetIndex++;
            String ticker = asset.getTicker();
            try {
                assetPriceService.updatePrice(ticker);
            } catch (TicketNotFoundException | RestClientException ex) {
                logFailure(ticker, assetIndex, ProviderFailure.classify(ex).name());
            } catch (RuntimeException ex) {
                logFailure(ticker, assetIndex, "INTERNAL_ERROR");
            }
        }
    }

    private void logFailure(String ticker, int assetIndex, String category) {
        String listedTicker = ticker != null && LISTED_TICKER.matcher(ticker).matches() ? ticker : "OMITIDO";
        log.warn("asset_price_scheduler_update_failed assetIndex={} ticker={} category={}", assetIndex, listedTicker, category);
    }

    public synchronized boolean disable() {
        if (!enabled || scheduledTask == null) {
            return false;
        }
        boolean cancelled = scheduledTask.cancel(false);
        if (cancelled) {
            enabled = false;
            log.info("Atualização automática de preços dos ativos desativada");
        }
        return cancelled;
    }

    public synchronized boolean isEnabled() {
        return enabled;
    }

    @PreDestroy
    public synchronized void stop() {
        if (scheduledTask != null) {
            scheduledTask.cancel(false);
            enabled = false;
        }
    }
}
