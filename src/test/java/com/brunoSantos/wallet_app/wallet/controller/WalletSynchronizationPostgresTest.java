package com.brunoSantos.wallet_app.wallet.controller;

import com.brunoSantos.wallet_app.integration.awesomeapi.client.AwesomeApiClient;
import com.brunoSantos.wallet_app.integration.brapi.client.BrapiClient;
import com.brunoSantos.wallet_app.shared.testing.IsolatedPostgres;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariables;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;
import org.springframework.web.util.UriComponentsBuilder;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** MockMvc, real JPA commits and Brapi provider, with HTTP confined to loopback. */
@SpringBootTest(properties = {
        "spring.datasource.driver-class-name=org.postgresql.Driver",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.flyway.enabled=true",
        "wallet.assets.price-update-initial-delay=3600000", "brapi.token=synthetic"
})
@AutoConfigureMockMvc
@Import(WalletSynchronizationPostgresTest.LocalBrapi.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledIfEnvironmentVariables({
        @EnabledIfEnvironmentVariable(named = "C3_TEST_DB_URL", matches = "jdbc:postgresql:.*"),
        @EnabledIfEnvironmentVariable(named = "DB_PASSWORD", matches = ".+")
})
class WalletSynchronizationPostgresTest {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", IsolatedPostgres::url);
        registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("C3_TEST_DB_USER", "proposaldb"));
        registry.add("spring.datasource.password", () -> System.getenv("DB_PASSWORD"));
    }

    private static HttpServer server;
    private static final List<String> requests = new CopyOnWriteArrayList<>();
    private static final CountDownLatch releaseSlowResponse = new CountDownLatch(1);

    @TestConfiguration(proxyBeanMethods = false)
    static class LocalBrapi {
        @Bean @Primary
        BrapiClient localBrapiClient() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v2/tickers", exchange -> {
                try (exchange) {
                    var ticker = UriComponentsBuilder.fromUri(exchange.getRequestURI()).build()
                            .getQueryParams().getFirst("search");
                    requests.add(ticker);
                    if (ticker.startsWith("SLOW")) {
                        try {
                            releaseSlowResponse.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                        return;
                    }
                    if (ticker.startsWith("DOWN")) {
                        exchange.sendResponseHeaders(503, -1);
                        return;
                    }
                    var symbol = ticker.startsWith("WRONG") ? "OTHER" : ticker;
                    var currency = ticker.startsWith("USD") ? "USD" : "BRL";
                    var body = """
                            {"results":[{"symbol":"%s","currency":"%s","isActive":true,"quote":{"lastPrice":12.345678915}}]}
                            """.formatted(symbol, currency).getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            server.start();
            var factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(Duration.ofSeconds(2));
            factory.setReadTimeout(Duration.ofSeconds(2));
            var client = RestClient.builder().baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                    .requestFactory(factory).build();
            return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(client))
                    .build().createClient(BrapiClient.class);
        }
    }

    @AfterAll
    static void stopServer() {
        releaseSlowResponse.countDown();
        if (server != null) server.stop(0);
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean AwesomeApiClient exchangeRates;
    private long wallet;
    private final List<String> tickers = new ArrayList<>();
    private static final LocalDateTime PREVIOUS = LocalDateTime.of(2024, 1, 2, 10, 30);

    @BeforeEach
    void createWallet() {
        assertThat(jdbc.queryForObject("select current_database()", String.class))
                .isEqualTo(IsolatedPostgres.url().substring(IsolatedPostgres.url().lastIndexOf('/') + 1));
        requests.clear();
        wallet = jdbc.queryForObject("insert into wallet(name) values (?) returning id", Long.class,
                "S1 " + UUID.randomUUID());
    }

    @AfterEach
    void cleanup() {
        jdbc.update("delete from asset_position where wallet_id=?", wallet);
        for (var ticker : tickers) jdbc.update("delete from asset where ticker=?", ticker);
        jdbc.update("delete from wallet where id=?", wallet);
    }

    private String position(String prefix, String type, int quantity) {
        String ticker = prefix + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        jdbc.update("insert into asset(ticker, type, current_price, quote_currency, last_update) values (?, ?, 10, 'BRL', ?)",
                ticker, type, PREVIOUS);
        tickers.add(ticker);
        jdbc.update("insert into asset_position(wallet_id, asset_ticker, quantity, average_price) values (?, ?, ?, 5)",
                wallet, ticker, quantity);
        return ticker;
    }

    private void assertQuote(String ticker, String price, boolean changed) {
        var row = jdbc.queryForMap("select current_price, quote_currency, last_update from asset where ticker=?", ticker);
        assertThat((BigDecimal) row.get("current_price")).isEqualByComparingTo(price);
        assertThat(row.get("quote_currency")).isEqualTo("BRL");
        var timestamp = ((java.sql.Timestamp) row.get("last_update")).toLocalDateTime();
        if (changed) assertThat(timestamp).isAfter(PREVIOUS);
        else assertThat(timestamp).isEqualTo(PREVIOUS);
    }

    private void state(boolean enabled) throws Exception {
        mvc.perform(get("/wallet/scheduler/asset-price")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.enabled").value(enabled));
    }

    @Test
    void repeated_commands_and_manual_refresh_while_disabled_commit_without_reenabling() throws Exception {
        var ticker = position("GOOD", "STOCK", 2);
        state(true);
        try {
            mvc.perform(post("/wallet/scheduler/asset-price/DESATIVAR")).andExpect(status().isOk())
                    .andExpect(content().string("Atualização automática de preços desativada"));
            mvc.perform(post("/wallet/scheduler/asset-price/DESATIVAR")).andExpect(status().isOk())
                    .andExpect(content().string("A atualização automática de preços já estava desativada"));
            state(false);
            mvc.perform(post("/wallet/{id}/price-refresh", wallet)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.summary.patrimonioTotal").value(24.69))
                    .andExpect(jsonPath("$.failedTickers").isEmpty());
            assertQuote(ticker, "12.34567892", true);
            mvc.perform(get("/wallet/infoBasica/{id}/atualizar", wallet)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.patrimonioTotal").value(24.69))
                    .andExpect(jsonPath("$.summary").doesNotExist());
            assertThat(requests).containsExactly(ticker, ticker);
            state(false);
        } finally {
            mvc.perform(post("/wallet/scheduler/asset-price/ATIVAR")).andExpect(status().isOk());
        }
        mvc.perform(post("/wallet/scheduler/asset-price/ATIVAR")).andExpect(status().isOk())
                .andExpect(content().string("Atualização automática de preços ativada"));
        state(true);
    }

    @Test
    void partial_failure_retains_previous_quotes_and_commits_successes() throws Exception {
        var usd = position("USD", "STOCK", 1);
        var wrong = position("WRONG", "FII", 1);
        var valid = position("GOOD", "ETF", 1);
        mvc.perform(post("/wallet/{id}/price-refresh", wallet)).andExpect(status().isOk())
                .andExpect(jsonPath("$.failedTickers", containsInAnyOrder(usd, wrong)))
                .andExpect(jsonPath("$.summary.patrimonioTotal").value(32.35))
                .andExpect(jsonPath("$.summary.ativosCarteira").value(3))
                .andExpect(jsonPath("$.summary.avisos").isEmpty());
        assertThat(requests).containsExactlyInAnyOrder(usd, wrong, valid);
        assertQuote(usd, "10", false);
        assertQuote(wrong, "10", false);
        assertQuote(valid, "12.34567892", true);
    }

    @Test
    void no_eligible_quotes_or_missing_wallet_never_contact_provider() throws Exception {
        position("ZERO", "STOCK", 0);
        position("US", "STOCK_ABROAD", 1);
        mvc.perform(post("/wallet/{id}/price-refresh", wallet)).andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.ativosCarteira").value(1))
                .andExpect(jsonPath("$.failedTickers").isEmpty());
        mvc.perform(post("/wallet/{id}/price-refresh", Long.MAX_VALUE)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Carteira não encontrada"));
        assertThat(requests).isEmpty();
    }

    @Test
    void provider_unavailable_returns_502_and_keeps_persisted_summary() throws Exception {
        var ticker = position("DOWN", "STOCK", 1);
        mvc.perform(post("/wallet/{id}/price-refresh", wallet)).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.failedTickers[0]").value(ticker))
                .andExpect(jsonPath("$.summary.patrimonioTotal").value(10));
        assertThat(requests).containsExactly(ticker);
        assertQuote(ticker, "10", false);
    }

    @Test
    void actual_rest_client_read_timeout_returns_504_and_keeps_persisted_summary() throws Exception {
        var ticker = position("SLOW", "STOCK", 1);
        try {
            mvc.perform(post("/wallet/{id}/price-refresh", wallet)).andExpect(status().isGatewayTimeout())
                    .andExpect(jsonPath("$.failedTickers[0]").value(ticker))
                    .andExpect(jsonPath("$.summary.patrimonioTotal").value(10));
        } finally {
            releaseSlowResponse.countDown();
        }
        assertThat(requests).containsExactly(ticker);
        assertQuote(ticker, "10", false);
    }
}
