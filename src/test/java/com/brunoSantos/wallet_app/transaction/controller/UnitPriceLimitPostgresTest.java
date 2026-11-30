package com.brunoSantos.wallet_app.transaction.controller;

import com.brunoSantos.wallet_app.asset.provider.AssetProvider;
import com.brunoSantos.wallet_app.asset.provider.AssetTickerResult;
import com.brunoSantos.wallet_app.integration.awesomeapi.client.AwesomeApiClient;
import com.brunoSantos.wallet_app.integration.awesomeapi.dto.RawCurrencyQuote;
import com.brunoSantos.wallet_app.shared.testing.IsolatedPostgres;
import com.brunoSantos.wallet_app.transaction.domain.TransactionType;
import com.brunoSantos.wallet_app.transaction.dto.CreateTransactionRequest;
import com.brunoSantos.wallet_app.transaction.service.TransactionService;
import com.brunoSantos.wallet_app.wallet.domain.Wallet;
import com.brunoSantos.wallet_app.wallet.repository.WalletRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariables;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Real PostgreSQL/Flyway and committed HTTP/JPA; financial integrations are synthetic. */
@SpringBootTest(properties = {
        "spring.datasource.driver-class-name=org.postgresql.Driver",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.flyway.enabled=true",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.PostgreSQLDialect",
        "spring.jpa.show-sql=false", "brapi.token=synthetic-unused",
        "spring.datasource.hikari.maximum-pool-size=2", "spring.datasource.hikari.minimum-idle=0"
})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledIfEnvironmentVariables({
        @EnabledIfEnvironmentVariable(named = "C3_TEST_DB_URL", matches = "jdbc:postgresql:.*"),
        @EnabledIfEnvironmentVariable(named = "DB_PASSWORD", matches = ".+")
})
class UnitPriceLimitPostgresTest {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", IsolatedPostgres::url);
        registry.add("spring.datasource.username", () -> System.getenv("C3_TEST_DB_USER"));
        registry.add("spring.datasource.password", () -> System.getenv("DB_PASSWORD"));
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired WalletRepository wallets;
    @Autowired TransactionService service;
    @MockitoBean AssetProvider provider;
    @MockitoBean AwesomeApiClient quotes;
    private final com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();

    record Fixture(long wallet, String ticker) {}
    private Fixture fixture() {
        return new Fixture(wallets.saveAndFlush(Wallet.builder().name("Price limit " + UUID.randomUUID()).build()).getId(),
                "L" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase(java.util.Locale.ROOT));
    }
    private AssetTickerResult info(String ticker) {
        return new AssetTickerResult(ticker, ticker, false, "Synthetic", "Synthetic", "stock", "stock", "B3", "BRL",
                null, null, true, new BigDecimal("2000000"));
    }
    private String body(Fixture f, String currency, String type, String price, String extra) {
        return "{\"walletId\":" + f.wallet() + ",\"ticker\":\"" + f.ticker() + "\",\"type\":\"" + type
                + "\",\"assetType\":\"stock\",\"quantity\":1,\"price\":" + price
                + ",\"date\":\"01/01/2026\",\"currency\":\"" + currency + "\"" + extra + "}";
    }
    private com.fasterxml.jackson.databind.JsonNode postBody(String body, int statusCode) throws Exception {
        return json.readTree(mvc.perform(post("/transactions").contentType("application/json").content(body))
                .andExpect(status().is(statusCode)).andReturn().getResponse().getContentAsString());
    }
    private void cleanup(Fixture f) {
        jdbc.update("delete from \"transaction\" where wallet_id=?", f.wallet());
        jdbc.update("delete from asset_position where wallet_id=?", f.wallet());
        jdbc.update("delete from asset where ticker=?", f.ticker());
        jdbc.update("delete from wallet where id=?", f.wallet());
    }

    @Test void native_limits_persist_exactly_in_both_currencies_for_buy_and_sell_without_capping_quotes() throws Exception {
        for (String currency : new String[]{"BRL", "USD"}) {
            for (String price : new String[]{"999999.99", "1000000.00"}) {
                var f = fixture();
                when(provider.validate(f.ticker())).thenReturn(info(f.ticker()));
                try {
                    for (String type : new String[]{"BUY", "SELL"}) {
                        var saved = postBody(body(f, currency, type, price, ""), 200);
                        assertThat(saved.get("currency").asText()).isEqualTo(currency);
                        assertThat(saved.get("originalCurrency").asText()).isEqualTo(currency);
                        assertThat(saved.get("originalPrice").decimalValue()).isEqualByComparingTo(price);
                        assertThat(jdbc.queryForObject("select price from \"transaction\" where id=?", BigDecimal.class,
                                saved.get("id").longValue())).isEqualByComparingTo(price);
                    }
                    assertThat(jdbc.queryForObject("select quantity from asset_position where wallet_id=?", BigDecimal.class, f.wallet())).isZero();
                    assertThat(jdbc.queryForObject("select current_price from asset where ticker=?", BigDecimal.class, f.ticker())).isEqualByComparingTo("2000000");
                } finally { cleanup(f); }
            }
        }
        verifyNoInteractions(quotes);
    }

    @Test void invalid_prices_never_call_provider_or_write_even_for_existing_position() throws Exception {
        var f = fixture();
        try {
            for (String currency : new String[]{"BRL", "USD"}) {
                for (String price : new String[]{"1000000.01", "1000001", "9007199254740993.12", "0", "-1",
                        "999999.999", "1000000.000", "1.00000001e6"}) {
                    postBody(body(f, currency, "BUY", price, ""), 400);
                    assertThat(jdbc.queryForObject("select count(*) from \"transaction\" where wallet_id=?", Integer.class, f.wallet())).isZero();
                    assertThat(jdbc.queryForObject("select count(*) from asset_position where wallet_id=?", Integer.class, f.wallet())).isZero();
                    assertThat(jdbc.queryForObject("select count(*) from asset where ticker=?", Integer.class, f.ticker())).isZero();
                }
            }
            verifyNoInteractions(provider, quotes);
            when(provider.validate(f.ticker())).thenReturn(info(f.ticker()));
            postBody(body(f, "BRL", "BUY", "1000000.00", ""), 200);
            clearInvocations(provider);
            postBody(body(f, "BRL", "SELL", "1000000.01", ""), 400);
            assertThat(jdbc.queryForObject("select count(*) from \"transaction\" where wallet_id=?", Integer.class, f.wallet())).isEqualTo(1);
            assertThat(jdbc.queryForObject("select quantity from asset_position where wallet_id=?", BigDecimal.class, f.wallet())).isEqualByComparingTo("1");
            assertThat(jdbc.queryForObject("select average_price from asset_position where wallet_id=?", BigDecimal.class, f.wallet())).isEqualByComparingTo("1000000");
            verifyNoInteractions(provider, quotes);
        } finally { cleanup(f); }
    }

    @Test void current_and_manual_conversion_may_exceed_limit_but_original_price_cannot() throws Exception {
        for (String mode : new String[]{"CURRENT", "MANUAL"}) {
            var f = fixture();
            when(provider.validate(f.ticker())).thenReturn(info(f.ticker()));
            if (mode.equals("CURRENT")) when(quotes.getRawQuote("USD-BRL")).thenReturn(Map.of("USDBRL",
                    new RawCurrencyQuote("USD", "BRL", new BigDecimal("5.12"))));
            try {
                postBody(body(f, "BRL", "BUY", "1.00", ""), 200);
                var challenge = postBody(body(f, "USD", "BUY", "1000000.00", ""), 409);
                String conversion = ",\"conversion\":{\"mode\":\"" + mode + "\",\"positionVersion\":" + challenge.get("positionVersion")
                        + ",\"operationKey\":\"" + challenge.get("operationKey").asText() + "\"" + (mode.equals("MANUAL") ? ",\"rate\":5.12" : "") + "}";
                postBody(body(f, "USD", "BUY", "1000000.01", conversion), 400);
                assertThat(jdbc.queryForObject("select count(*) from \"transaction\" where wallet_id=?", Integer.class, f.wallet())).isEqualTo(1);
                var saved = postBody(body(f, "USD", "BUY", "1000000.00", conversion), 200);
                assertThat(saved.get("price").decimalValue()).isEqualByComparingTo("5120000");
                assertThat(saved.get("originalPrice").decimalValue()).isEqualByComparingTo("1000000");
                assertThat(saved.get("originalCurrency").asText()).isEqualTo("USD");
                assertThat(saved.get("currency").asText()).isEqualTo("BRL");
                assertThat(jdbc.queryForObject("select price from \"transaction\" where id=?", BigDecimal.class,
                        saved.get("id").longValue())).isEqualByComparingTo("5120000");
                postBody(body(f, "USD", "BUY", "1000000.00", conversion), 409);
            } finally { cleanup(f); }
        }
        verify(quotes, times(1)).getRawQuote("USD-BRL");
    }

    @Test void imported_price_keeps_existing_eight_decimal_contract_without_manual_ceiling() {
        var f = fixture();
        try {
            var saved = service.createImported(new CreateTransactionRequest(f.wallet(), f.ticker(), TransactionType.BUY,
                    "stock", null, BigDecimal.ONE, new BigDecimal("1000000.12345678"), "01/01/2026"), info(f.ticker()));
            assertThat(jdbc.queryForObject("select price from \"transaction\" where id=?", BigDecimal.class,
                    saved.getId())).isEqualByComparingTo("1000000.12345678");
            assertThat(saved.getOriginalPrice()).isNull();
            verifyNoInteractions(provider, quotes);
        } finally { cleanup(f); }
    }
}
