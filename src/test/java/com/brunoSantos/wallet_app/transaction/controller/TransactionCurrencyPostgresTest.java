package com.brunoSantos.wallet_app.transaction.controller;

import com.brunoSantos.wallet_app.asset.provider.AssetProvider;
import com.brunoSantos.wallet_app.asset.provider.AssetTickerResult;
import com.brunoSantos.wallet_app.integration.awesomeapi.client.AwesomeApiClient;
import com.brunoSantos.wallet_app.shared.testing.IsolatedPostgres;
import com.brunoSantos.wallet_app.wallet.domain.Wallet;
import com.brunoSantos.wallet_app.wallet.repository.WalletRepository;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Real PostgreSQL/Flyway/JPA commits, with an actual loopback HTTP exchange-rate provider. */
@SpringBootTest(properties = {
        "spring.datasource.driver-class-name=org.postgresql.Driver",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.flyway.enabled=true",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.PostgreSQLDialect",
        "spring.jpa.show-sql=false", "brapi.token=synthetic-unused-token"
})
@AutoConfigureMockMvc
@Import(TransactionCurrencyPostgresTest.ExchangeFixture.class)
@EnabledIfEnvironmentVariables({
        @EnabledIfEnvironmentVariable(named = "C3_TEST_DB_URL", matches = "jdbc:postgresql:.*"),
        @EnabledIfEnvironmentVariable(named = "DB_PASSWORD", matches = ".+")
})
class TransactionCurrencyPostgresTest {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", IsolatedPostgres::url);
        registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("C3_TEST_DB_USER", "proposaldb"));
        registry.add("spring.datasource.password", () -> System.getenv("DB_PASSWORD"));
    }

    record Reply(int status, String body) {}
    private static HttpServer server;
    private static ExecutorService httpExecutor;
    private static final AtomicReference<Reply> reply = new AtomicReference<>();
    private static final AtomicInteger requests = new AtomicInteger();

    private static synchronized String exchangeUrl() throws Exception {
        if (server == null) {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            httpExecutor = Executors.newVirtualThreadPerTaskExecutor();
            server.setExecutor(httpExecutor);
            server.createContext("/json/last/USD-BRL", exchange -> {
                requests.incrementAndGet();
                Reply current = reply.get();
                byte[] bytes = current.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(current.status(), bytes.length);
                try (var output = exchange.getResponseBody()) { output.write(bytes); }
            });
            server.start();
        }
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ExchangeFixture {
        @Bean @Primary
        AwesomeApiClient fixtureExchangeClient() throws Exception {
            var factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(Duration.ofSeconds(3));
            factory.setReadTimeout(Duration.ofSeconds(5));
            var client = RestClient.builder().baseUrl(exchangeUrl()).requestFactory(factory).build();
            return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(client)).build().createClient(AwesomeApiClient.class);
        }
    }

    @AfterAll static void closeHttp() {
        if (server != null) server.stop(0);
        if (httpExecutor != null) httpExecutor.close();
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired WalletRepository wallets;
    @MockitoBean AssetProvider provider;
    private final com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
    private final List<Fixture> fixtures = new ArrayList<>();
    record Fixture(long wallet, String ticker) {}
    record State(BigDecimal quantity, BigDecimal average, long version, int transactions, LocalDateTime quoteTime) {}

    @BeforeEach void verify_postgres_and_reset_exchange() throws Exception {
        try (var connection = jdbc.getDataSource().getConnection()) {
            assertThat(connection.getMetaData().getDatabaseProductName()).isEqualTo("PostgreSQL");
        }
        assertThat(jdbc.queryForObject("select current_database()", String.class))
                .isEqualTo(IsolatedPostgres.url().substring(IsolatedPostgres.url().lastIndexOf('/') + 1));
        assertThat(jdbc.queryForObject("select count(*) from flyway_schema_history where success and version='7'", Integer.class)).isEqualTo(1);
        quote("USD", "BRL", "5.12"); requests.set(0);
    }

    @AfterEach void remove_only_this_test_data() {
        for (Fixture f : fixtures) {
            jdbc.update("delete from \"transaction\" where wallet_id=?", f.wallet());
            jdbc.update("delete from asset_position where wallet_id=?", f.wallet());
            jdbc.update("delete from asset where ticker=?", f.ticker());
            jdbc.update("delete from wallet where id=?", f.wallet());
        }
    }

    private Fixture fixture() {
        var f = new Fixture(wallets.saveAndFlush(Wallet.builder().name("PG fixture " + UUID.randomUUID()).build()).getId(),
                "PG" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase());
        fixtures.add(f);
        when(provider.validate(f.ticker())).thenReturn(new AssetTickerResult(f.ticker(), f.ticker(), false,
                "Synthetic", "Synthetic", "stock", "stock", "Synthetic", "BRL", null, null, true, new BigDecimal("100")));
        return f;
    }

    private static void quote(String from, String to, String bid) {
        reply.set(new Reply(200, "{\"USDBRL\":{\"code\":\"" + from + "\",\"codein\":\"" + to + "\",\"bid\":\"" + bid + "\"}}"));
    }
    private String body(Fixture f, String currency, String type, String quantity, String price, String extra) {
        return "{\"walletId\":" + f.wallet() + ",\"ticker\":\"" + f.ticker() + "\",\"type\":\"" + type
                + "\",\"assetType\":\"stock\",\"quantity\":" + quantity + ",\"price\":" + price
                + ",\"date\":\"01/01/2026\",\"currency\":\"" + currency + "\"" + extra + "}";
    }
    private String order(Fixture f, String currency, String extra) { return body(f, currency, "BUY", "0.5", "10.25", extra); }
    private String submit(String body, int expectedStatus) throws Exception {
        return mvc.perform(post("/transactions").contentType("application/json").content(body)).andExpect(status().is(expectedStatus))
                .andReturn().getResponse().getContentAsString();
    }
    private String consent(String challenge, String mode, String rate) throws Exception {
        var c = json.readTree(challenge);
        assertThat(c.get("code").asText()).isEqualTo("CONVERSION_REQUIRED");
        return ",\"conversion\":{\"mode\":\"" + mode + "\",\"positionVersion\":" + c.get("positionVersion")
                + ",\"operationKey\":" + c.get("operationKey") + (rate == null ? "" : ",\"rate\":" + rate) + "}";
    }
    private State state(Fixture f) {
        return jdbc.queryForObject("select p.quantity,p.average_price,p.version,a.last_update,(select count(*) from \"transaction\" t where t.wallet_id=p.wallet_id) n from asset_position p join asset a on a.ticker=p.asset_ticker where p.wallet_id=?",
                (row, n) -> new State(row.getBigDecimal("quantity"), row.getBigDecimal("average_price"), row.getLong("version"), row.getInt("n"), row.getObject("last_update", LocalDateTime.class)), f.wallet());
    }

    @Test void native_buy_sell_commit_the_remaining_balance_without_currency_conversion() throws Exception {
        for (String currency : new String[]{"BRL", "USD"}) {
            var f = fixture();
            var buy = json.readTree(submit(body(f, currency, "BUY", "1.5", "38.75", ""), 201));
            submit(body(f, currency, "SELL", "0.5", "39.25", ""), 201);
            assertThat(state(f).quantity()).isEqualByComparingTo("1");
            assertThat(state(f).transactions()).isEqualTo(2);
            assertThat(buy.get("originalCurrency").asText()).isEqualTo(currency);
            assertThat(buy.get("originalPrice").decimalValue()).isEqualByComparingTo("38.75");
            assertThat(buy.get("exchangeRate").isNull()).isTrue();
            assertThat(jdbc.queryForObject("select currency from asset_position where wallet_id=?", String.class, f.wallet())).isEqualTo(currency);
        }
        assertThat(requests.get()).isZero();
    }

    @Test void current_preview_is_requeried_over_real_http_and_audit_is_exact_in_postgres() throws Exception {
        var f = fixture(); submit(order(f, "BRL", ""), 201);
        var before = state(f);
        String challenge = submit(order(f, "USD", ""), 409);
        assertThat(state(f)).isEqualTo(before); // Challenge/cancel without confirmation has no write.
        quote("USD", "BRL", "5.123456789");
        mvc.perform(get("/transactions/exchange-rate")).andExpect(status().isOk());
        quote("USD", "BRL", "5.223456789");
        String confirmed = order(f, "USD", consent(challenge, "CURRENT", "999"));
        var saved = json.readTree(submit(confirmed, 201));
        long id = saved.get("id").longValue();
        assertThat(saved.get("exchangeRate").isTextual()).isTrue();
        assertThat(saved.get("exchangeRate").asText()).isEqualTo("5.223456789");
        assertThat(jdbc.queryForObject("select exchange_rate from \"transaction\" where id=?", BigDecimal.class, id)).isEqualByComparingTo("5.223456789");
        assertThat(jdbc.queryForObject("select original_price from \"transaction\" where id=?", BigDecimal.class, id)).isEqualByComparingTo("10.25");
        assertThat(jdbc.queryForObject("select price from \"transaction\" where id=?", BigDecimal.class, id)).isEqualByComparingTo("53.54043209");
        assertThat(state(f).quantity()).isEqualByComparingTo("1");
        assertThat(requests.get()).isEqualTo(2);
        submit(confirmed, 409); // old consent cannot be reused or requery FX
        assertThat(requests.get()).isEqualTo(2);
        assertThat(state(f).transactions()).isEqualTo(2);
    }

    @Test void manual_rate_limits_and_insufficient_sale_roll_back_real_commits_without_http() throws Exception {
        var f = fixture(); submit(order(f, "BRL", ""), 201);
        var before = state(f);
        String sale = body(f, "USD", "SELL", "0.75", "10.25", "");
        String challenge = submit(sale, 409);
        for (String rate : new String[]{null, "0", "-1", "5.123"})
            submit(body(f, "USD", "SELL", "0.75", "10.25", consent(challenge, "MANUAL", rate)), 400);
        submit(body(f, "USD", "SELL", "0.75", "10.25", consent(challenge, "MANUAL", "5.12")), 409);
        assertThat(state(f)).isEqualTo(before);
        String buyChallenge = submit(order(f, "USD", ""), 409);
        var saved = json.readTree(submit(order(f, "USD", consent(buyChallenge, "MANUAL", "5.12")), 201));
        assertThat(saved.get("price").decimalValue()).isEqualByComparingTo("52.48");
        assertThat(state(f).average()).isEqualByComparingTo("31.365");
        assertThat(requests.get()).isZero();
    }

    @Test void unavailable_invalid_pair_underflow_and_overflow_never_write_and_consent_can_retry() throws Exception {
        var f = fixture(); submit(order(f, "BRL", ""), 201);
        var before = state(f); String challenge = submit(order(f, "USD", ""), 409);
        String confirmed = order(f, "USD", consent(challenge, "CURRENT", null));
        for (int status : List.of(502, 503, 504)) {
            reply.set(new Reply(status, "{\"message\":\"https://provider.invalid/?token=private\"}"));
            assertThat(submit(confirmed, status)).contains("\"status\":" + status).doesNotContain("private", "https", "token");
            assertThat(state(f)).isEqualTo(before);
        }
        quote("EUR", "BRL", "5.12"); submit(confirmed, 502);
        quote("USD", "BRL", "0.00000000000000000001"); submit(confirmed, 400);
        quote("USD", "BRL", "1000000000000000000000000000000"); submit(confirmed, 400);
        assertThat(state(f)).isEqualTo(before);
        quote("USD", "BRL", "5.12"); submit(confirmed, 201);
        assertThat(state(f).transactions()).isEqualTo(2);
    }

    @Test void concurrent_confirmations_lock_and_revalidate_the_same_position_version_in_postgres() throws Exception {
        var f = fixture(); submit(order(f, "BRL", ""), 201);
        String challenge = submit(order(f, "USD", ""), 409);
        String confirmed = order(f, "USD", consent(challenge, "MANUAL", "5.12"));
        var start = new CountDownLatch(1);
        java.util.concurrent.Callable<Integer> attempt = () -> {
            start.await();
            return mvc.perform(post("/transactions").contentType("application/json").content(confirmed)).andReturn().getResponse().getStatus();
        };
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(attempt); var second = executor.submit(attempt); start.countDown();
            assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS))).containsExactlyInAnyOrder(201, 409);
        }
        assertThat(state(f).transactions()).isEqualTo(2);
        assertThat(state(f).quantity()).isEqualByComparingTo("1");
        assertThat(state(f).average()).isEqualByComparingTo("31.365");
        assertThat(requests.get()).isZero();
    }
}
