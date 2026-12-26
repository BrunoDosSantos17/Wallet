package com.brunoSantos.wallet_app.transaction.controller;

import com.brunoSantos.wallet_app.asset.domain.AssetType;
import com.brunoSantos.wallet_app.asset.provider.AssetProvider;
import com.brunoSantos.wallet_app.asset.provider.AssetTickerResult;
import com.brunoSantos.wallet_app.shared.testing.IsolatedPostgres;
import com.brunoSantos.wallet_app.transaction.domain.TransactionCurrency;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Independent destination regression: normal Spring routes + real PostgreSQL commits. */
@SpringBootTest(properties = {
        "spring.datasource.driver-class-name=org.postgresql.Driver",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.flyway.enabled=true",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.PostgreSQLDialect",
        "spring.jpa.show-sql=false", "brapi.token=synthetic-unused-token"
})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariables({
        @EnabledIfEnvironmentVariable(named = "C3_TEST_DB_URL", matches = "jdbc:postgresql:.*"),
        @EnabledIfEnvironmentVariable(named = "DB_PASSWORD", matches = ".+")
})
class WalletCurrencyIntegrationQaPostgresTest {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", IsolatedPostgres::url);
        registry.add("spring.datasource.username", () -> System.getenv("C3_TEST_DB_USER"));
        registry.add("spring.datasource.password", () -> System.getenv("DB_PASSWORD"));
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired WalletRepository wallets;
    @MockitoBean AssetProvider provider;
    private final com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();

    @Test void normal_destination_route_exposes_the_entire_backend_catalog() throws Exception {
        var response = mvc.perform(get("/transactions/options")).andExpect(status().isOk()).andReturn().getResponse();
        var catalog = json.readTree(response.getContentAsString());
        assertThat(catalog.get("assetTypes").findValuesAsText("code")).containsExactly(
                Arrays.stream(AssetType.values()).map(t -> t.name().toLowerCase(Locale.ROOT)).toArray(String[]::new));
        assertThat(catalog.get("currencies").findValuesAsText("code")).containsExactly(
                Arrays.stream(TransactionCurrency.values()).map(Enum::name).toArray(String[]::new));
        assertThat(jdbc.queryForObject("select count(*) from flyway_schema_history where success and version in ('6','7')", Integer.class)).isEqualTo(2);
        try (var connection = jdbc.getDataSource().getConnection()) {
            assertThat(connection.getMetaData().getDatabaseProductName()).isEqualTo("PostgreSQL");
        }
    }

    @Test void rejected_rest_inputs_leave_a_committed_i2_usd_order_and_brl_quote_unchanged() throws Exception {
        long wallet = wallets.saveAndFlush(Wallet.builder().name("QA destination " + UUID.randomUUID()).build()).getId();
        String ticker = "QA" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase(Locale.ROOT);
        when(provider.validate(ticker)).thenReturn(new AssetTickerResult(ticker, ticker, false,
                "QA asset", "QA asset", "stock", "stock", "Synthetic", "BRL", null, null, true, new BigDecimal("123.45")));
        String body = "{\"walletId\":" + wallet + ",\"ticker\":\"" + ticker + "\",\"type\":\"BUY\",\"assetType\":\"stock\","
                + "\"lastPrice\":999999,\"quantity\":0.125,\"price\":38.75,\"date\":\"01/01/2026\",\"currency\":\"USD\"}";
        try {
            LocalDate start = LocalDate.now();
            var saved = json.readTree(mvc.perform(post("/transactions").contentType("application/json").content(body))
                    .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
            assertThat(saved.hasNonNull("id")).isTrue();
            for (String field : new String[]{"nameWallet", "nameAsset", "quantity", "price", "date", "id", "type", "ticker", "transactionDate"})
                assertThat(saved.hasNonNull(field)).as("I2 field %s", field).isTrue();
            assertThat(LocalDate.parse(saved.get("date").asText())).isBetween(start, LocalDate.now());
            assertThat(saved.get("transactionDate").asText()).isEqualTo("2026-01-01");
            assertThat(saved.get("currency").asText()).isEqualTo("USD");
            assertThat(saved.get("originalPrice").decimalValue()).isEqualByComparingTo("38.75");
            for (String invalid : new String[]{body.replace("38.75", "38.751"), body.replace("01/01/2026", "31/02/2026"),
                    body.replace("\"USD\"", "\"EUR\""), body.replace("0.125", "-0.125"), body.replace("\"currency\":\"USD\"", "\"currency\":null")}) {
                mvc.perform(post("/transactions").contentType("application/json").content(invalid)).andExpect(status().isBadRequest());
            }
            assertThat(jdbc.queryForObject("select count(*) from \"transaction\" where wallet_id=?", Integer.class, wallet)).isEqualTo(1);
            assertThat(jdbc.queryForObject("select quantity from asset_position where wallet_id=?", BigDecimal.class, wallet)).isEqualByComparingTo("0.125");
            assertThat(jdbc.queryForObject("select currency from asset_position where wallet_id=?", String.class, wallet)).isEqualTo("USD");
            assertThat(jdbc.queryForObject("select current_price from asset where ticker=?", BigDecimal.class, ticker)).isEqualByComparingTo("123.45");
            assertThat(jdbc.queryForObject("select quote_currency from asset where ticker=?", String.class, ticker)).isEqualTo("BRL");
        } finally {
            jdbc.update("delete from \"transaction\" where wallet_id=?", wallet);
            jdbc.update("delete from asset_position where wallet_id=?", wallet);
            jdbc.update("delete from asset where ticker=?", ticker);
            jdbc.update("delete from wallet where id=?", wallet);
        }
    }
}
