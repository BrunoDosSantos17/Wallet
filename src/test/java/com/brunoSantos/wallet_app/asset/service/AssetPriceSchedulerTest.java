package com.brunoSantos.wallet_app.asset.service;

import com.brunoSantos.wallet_app.asset.domain.Asset;
import com.brunoSantos.wallet_app.asset.repository.AssetRepository;
import com.brunoSantos.wallet_app.shared.testing.LogCapture;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ScheduledFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AssetPriceSchedulerTest {

    @Mock
    private AssetRepository assetRepository;

    @Mock
    private AssetPriceService assetPriceService;

    @Mock
    private TaskScheduler taskScheduler;

    @InjectMocks
    private AssetPriceScheduler assetPriceScheduler;

    @Test
    void repeated_commands_do_not_duplicate_tasks_and_new_instance_starts_enabled() {
        var first = mock(ScheduledFuture.class);
        var next = mock(ScheduledFuture.class);
        doReturn(first, next).when(taskScheduler)
                .scheduleWithFixedDelay(any(Runnable.class), any(Instant.class), any(Duration.class));
        when(first.cancel(false)).thenReturn(true);

        assetPriceScheduler.start();
        assetPriceScheduler.start();
        assertThat(assetPriceScheduler.isEnabled()).isTrue();
        verify(taskScheduler).scheduleWithFixedDelay(any(Runnable.class), any(Instant.class), any(Duration.class));
        assertThat(assetPriceScheduler.disable()).isTrue();
        assertThat(assetPriceScheduler.disable()).isFalse();
        assertThat(assetPriceScheduler.isEnabled()).isFalse();
        verify(first).cancel(false);

        var restarted = new AssetPriceScheduler(assetRepository, assetPriceService, taskScheduler);
        restarted.start();
        assertThat(restarted.isEnabled()).isTrue();
        assertThat(assetPriceScheduler.isEnabled()).isFalse();
        restarted.stop();
        verify(next).cancel(false);
        assertThat(restarted.isEnabled()).isFalse();
    }

    @Test
    void should_update_price_for_every_registered_asset() {
        when(assetRepository.findAll()).thenReturn(List.of(
                Asset.builder().ticker("PETR4").build(),
                Asset.builder().ticker("VALE3").build()
        ));

        assetPriceScheduler.updateAssetPrices();

        verify(assetPriceService).updatePrice("PETR4");
        verify(assetPriceService).updatePrice("VALE3");
    }

    @Test
    void should_continue_updating_assets_after_one_ticker_fails() {
        when(assetRepository.findAll()).thenReturn(List.of(
                Asset.builder().ticker("PETR4").build(),
                Asset.builder().ticker("VALE3").build()
        ));
        doThrow(new IllegalStateException("Brapi indisponível"))
                .when(assetPriceService).updatePrice("PETR4");

        try (var logs = new LogCapture(AssetPriceScheduler.class)) {
            assetPriceScheduler.updateAssetPrices();
            assertThat(logs.messagesWithoutThrowables()).containsExactly(
                    "asset_price_scheduler_update_failed assetIndex=1 ticker=PETR4 category=INTERNAL_ERROR");
        }

        verify(assetPriceService).updatePrice("PETR4");
        verify(assetPriceService).updatePrice("VALE3");
    }

    @Test
    void classifies_local_http_failure_without_logging_url_token_body_or_unsafe_ticker() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/quote", exchange -> {
            try (exchange) {
                var body = "T5_SYNTHETIC_RESPONSE".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(503, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try (var logs = new LogCapture(AssetPriceScheduler.class)) {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/quote?token=T5_SYNTHETIC_TOKEN";
            String unsafeTicker = "T5_SYNTHETIC_CELL\nforged-log";
            when(assetRepository.findAll()).thenReturn(List.of(
                    Asset.builder().ticker(unsafeTicker).build(), Asset.builder().ticker("VALE3").build()));
            when(assetPriceService.updatePrice(unsafeTicker)).thenAnswer(call ->
                    RestClient.create().get().uri(url).retrieve().body(Asset.class));

            assetPriceScheduler.updateAssetPrices();

            assertThat(logs.messagesWithoutThrowables()).containsExactly(
                    "asset_price_scheduler_update_failed assetIndex=1 ticker=OMITIDO category=UNAVAILABLE");
            verify(assetPriceService).updatePrice("VALE3");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void repository_failure_does_not_escape_to_scheduler_logging() {
        when(assetRepository.findAll()).thenThrow(new IllegalStateException("T5_SYNTHETIC_SQL"));

        try (var logs = new LogCapture(AssetPriceScheduler.class)) {
            assetPriceScheduler.updateAssetPrices();
            assertThat(logs.messagesWithoutThrowables())
                    .containsExactly("asset_price_scheduler_load_failed category=INTERNAL_ERROR");
        }
    }

    @Test
    void should_cancel_scheduled_price_updates_when_disabled() {
        @SuppressWarnings("unchecked")
        ScheduledFuture<Object> future = org.mockito.Mockito.mock(ScheduledFuture.class);
        org.mockito.Mockito.doReturn(future).when(taskScheduler).scheduleWithFixedDelay(
                org.mockito.ArgumentMatchers.any(Runnable.class),
                org.mockito.ArgumentMatchers.any(Instant.class),
                org.mockito.ArgumentMatchers.any(Duration.class)
        );
        when(future.cancel(false)).thenReturn(true);
        assetPriceScheduler.start();

        boolean disabled = assetPriceScheduler.disable();

        org.assertj.core.api.Assertions.assertThat(disabled).isTrue();
        verify(future).cancel(false);
    }

    @Test
    void should_schedule_updates_again_after_being_disabled() {
        @SuppressWarnings("unchecked")
        ScheduledFuture<Object> future = org.mockito.Mockito.mock(ScheduledFuture.class);
        org.mockito.Mockito.doReturn(future).when(taskScheduler).scheduleWithFixedDelay(
                org.mockito.ArgumentMatchers.any(Runnable.class),
                org.mockito.ArgumentMatchers.any(Instant.class),
                org.mockito.ArgumentMatchers.any(Duration.class)
        );
        when(future.cancel(false)).thenReturn(true);

        assetPriceScheduler.start();
        assetPriceScheduler.disable();
        assetPriceScheduler.start();

        verify(taskScheduler, org.mockito.Mockito.times(2)).scheduleWithFixedDelay(
                org.mockito.ArgumentMatchers.any(Runnable.class),
                org.mockito.ArgumentMatchers.any(Instant.class),
                org.mockito.ArgumentMatchers.any(Duration.class)
        );
    }

    @Test
    void should_not_cancel_task_when_scheduler_was_not_started() {
        org.assertj.core.api.Assertions.assertThat(assetPriceScheduler.disable()).isFalse();
        verify(taskScheduler, never()).scheduleWithFixedDelay(
                org.mockito.ArgumentMatchers.any(Runnable.class),
                org.mockito.ArgumentMatchers.any(Instant.class),
                org.mockito.ArgumentMatchers.any(Duration.class)
        );
    }
}
