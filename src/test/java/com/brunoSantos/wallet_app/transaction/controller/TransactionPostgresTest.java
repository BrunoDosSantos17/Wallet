package com.brunoSantos.wallet_app.transaction.controller;

import com.brunoSantos.wallet_app.asset.provider.AssetProvider;
import com.brunoSantos.wallet_app.asset.provider.AssetTickerResult;
import com.brunoSantos.wallet_app.shared.testing.IsolatedPostgres;
import com.brunoSantos.wallet_app.transaction.domain.TransactionType;
import com.brunoSantos.wallet_app.transaction.dto.CreateTransactionRequest;
import com.brunoSantos.wallet_app.transaction.service.TransactionService;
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
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Requires an explicitly provisioned, disposable wallet_test_* PostgreSQL database. */
@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariables({
        @EnabledIfEnvironmentVariable(named = "C3_TEST_DB_URL", matches = "jdbc:postgresql:.*"),
        @EnabledIfEnvironmentVariable(named = "DB_PASSWORD", matches = ".+")
})
class TransactionPostgresTest {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", IsolatedPostgres::url);
        registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("C3_TEST_DB_USER", "proposaldb"));
        registry.add("spring.datasource.password", () -> System.getenv("DB_PASSWORD"));
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("brapi.token", () -> "synthetic-test-token");
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionService service;
    @Autowired jakarta.persistence.EntityManager entityManager;
    @MockitoBean AssetProvider assetProvider;
    @MockitoBean com.brunoSantos.wallet_app.integration.awesomeapi.client.AwesomeApiClient quotes;

    @Test
    @Transactional
    void manual_buy_sell_persist_and_return_effective_date_separate_from_registration_date() throws Exception {
        long wallet = wallet();
        String ticker = ticker();
        when(assetProvider.validate(ticker)).thenReturn(info(ticker));

        String buy = mvc.perform(post("/transactions").contentType("application/json")
                .content(request(wallet, ticker, "BUY", "1.500000000000", "38.75000000", "30/10/2026")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("BUY"))
                .andExpect(jsonPath("$.ticker").value(ticker))
                .andExpect(jsonPath("$.transactionDate").value("2026-10-30"))
                .andExpect(jsonPath("$.date").value(LocalDate.now().toString()))
                .andReturn().getResponse().getContentAsString();
        assertThat(buy).containsPattern("\"id\":[1-9][0-9]*");
        assertThat(buy).contains("\"quantity\":1.500000000000", "\"price\":38.75000000");
        assertThat(buy).contains("\"nameWallet\":\"I2 QA\"", "\"nameAsset\":\"Synthetic\"");

        String sell = mvc.perform(post("/transactions").contentType("application/json")
                .content(request(wallet, ticker, "SELL", "0.500000000000", "39.25000000", "31/10/2026")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("SELL"))
                .andExpect(jsonPath("$.transactionDate").value("2026-10-31"))
                .andExpect(jsonPath("$.date").value(LocalDate.now().toString()))
                .andReturn().getResponse().getContentAsString();
        assertThat(sell).contains("\"quantity\":0.500000000000", "\"price\":39.25000000");
        // This legacy test joins an outer rollback-only test transaction. A JDBC
        // read cannot see Hibernate's pending position update before flush.
        // Real request commits are separately exercised in TransactionCurrencyPostgresTest.
        entityManager.flush();
        assertThat(jdbc.queryForObject("select count(*) from \"transaction\" where wallet_id=? and asset_ticker=?",
                Integer.class, wallet, ticker)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select quantity from asset_position where wallet_id=? and asset_ticker=?",
                BigDecimal.class, wallet, ticker)).isEqualByComparingTo("1");
    }

    @Test
    @Transactional
    void rejected_requests_do_not_persist_and_imports_keep_identity_and_dates() throws Exception {
        long wallet = wallet();
        String ticker = ticker();
        when(assetProvider.validate(anyString())).thenReturn(info(ticker));
        mvc.perform(post("/transactions").contentType("application/json")
                .content(request(wallet, ticker, "BUY", "0", "10", "30/10/2026")))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/transactions").contentType("application/json")
                .content(request(wallet, ticker, "BUY", "1", "10", "31/02/2026")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").exists());
        mvc.perform(post("/transactions").contentType("application/json")
                .content(request(wallet, ticker, "SELL", "1", "10", "30/10/2026")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").exists());

        var imported = new CreateTransactionRequest(wallet, ticker, TransactionType.BUY, "stock", null,
                new BigDecimal("2"), new BigDecimal("10"), "30/10/2026");
        var saved = service.createImported(imported, info(ticker));
        assertThat(saved.getId()).isNotNull();
        assertThat(saved.getImportIdentity()).isNotBlank();
        assertThat(saved.getDataTransaction()).isEqualTo(LocalDate.of(2026, 10, 30));
        assertThat(saved.getDate()).isEqualTo(LocalDate.now());
        assertThatThrownBy(() -> service.createImported(imported, info(ticker)))
                .hasMessageContaining("duplicada");
        mvc.perform(post("/transactions").contentType("application/json")
                .content(request(wallet, ticker, "BUY", "1", "10", "29/10/2026")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").exists())
                .andExpect(jsonPath("$.errors[0].field").value("date"));
        assertThat(jdbc.queryForObject("select count(*) from \"transaction\" where wallet_id=?",
                Integer.class, wallet)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select quantity from asset_position where wallet_id=? and asset_ticker=?",
                BigDecimal.class, wallet, ticker)).isEqualByComparingTo("2");
    }

    @Test
    void currency_current_confirmation_commits_exact_audit_after_challenge_without_client_conversion() throws Exception {
        long wallet=wallet();String ticker=ticker();
        when(assetProvider.validate(ticker)).thenReturn(info(ticker));
        String brl=request(wallet,ticker,"BUY","1","10.25","30/10/2026");
        try {
            mvc.perform(post("/transactions").contentType("application/json").content(brl)).andExpect(status().isCreated());
            String usd=brl.replace("\"currency\":\"BRL\"","\"currency\":\"USD\"");
            String challenge=mvc.perform(post("/transactions").contentType("application/json").content(usd))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONVERSION_REQUIRED"))
                    .andReturn().getResponse().getContentAsString();
            assertThat(jdbc.queryForObject("select count(*) from \"transaction\" where wallet_id=?",Integer.class,wallet)).isEqualTo(1);
            var context=new com.fasterxml.jackson.databind.ObjectMapper().readTree(challenge);
            String conversion=",\"conversion\":{\"mode\":\"CURRENT\",\"rate\":999,\"positionVersion\":"+
                    context.get("positionVersion")+",\"operationKey\":"+context.get("operationKey")+"}";
            when(quotes.getRawQuote("USD-BRL")).thenReturn(java.util.Map.of("USDBRL",
                    new com.brunoSantos.wallet_app.integration.awesomeapi.dto.RawCurrencyQuote("USD","BRL",new BigDecimal("5.123456789"))));
            String confirmed=usd.substring(0,usd.length()-1)+conversion+"}";
            String saved=mvc.perform(post("/transactions").contentType("application/json").content(confirmed))
                    .andExpect(status().isCreated()).andExpect(jsonPath("$.currency").value("BRL"))
                    .andExpect(jsonPath("$.originalCurrency").value("USD"))
                    .andExpect(jsonPath("$.exchangeRate").value("5.123456789"))
                    .andReturn().getResponse().getContentAsString();
            long id=new com.fasterxml.jackson.databind.ObjectMapper().readTree(saved).get("id").longValue();
            assertThat(jdbc.queryForObject("select original_price from \"transaction\" where id=?",BigDecimal.class,id)).isEqualByComparingTo("10.25");
            assertThat(jdbc.queryForObject("select exchange_rate from \"transaction\" where id=?",BigDecimal.class,id)).isEqualByComparingTo("5.123456789");
            assertThat(jdbc.queryForObject("select price from \"transaction\" where id=?",BigDecimal.class,id)).isEqualByComparingTo("52.51543209");
            mvc.perform(post("/transactions").contentType("application/json").content(confirmed)).andExpect(status().isConflict());
            assertThat(jdbc.queryForObject("select count(*) from \"transaction\" where wallet_id=?",Integer.class,wallet)).isEqualTo(2);
        } finally {
            jdbc.update("delete from \"transaction\" where wallet_id=?",wallet);
            jdbc.update("delete from asset_position where wallet_id=?",wallet);
            jdbc.update("delete from asset where ticker=?",ticker);
            jdbc.update("delete from wallet where id=?",wallet);
        }
    }

    @Test
    void market_quote_currency_is_persisted_only_for_proven_brl_and_not_inferred_from_usd_cost() throws Exception {
        long wallet=wallet();String ticker=ticker();
        var base=info(ticker);
        String order=request(wallet,ticker,"BUY","1","10.25","30/10/2026").replace("\"currency\":\"BRL\"","\"currency\":\"USD\"");
        try {
            when(assetProvider.validate(ticker)).thenReturn(new AssetTickerResult(ticker,ticker,false,
                    base.name(),base.longName(),"stock","stock",null,"USD",null,null,true,new BigDecimal("123.45")));
            mvc.perform(post("/transactions").contentType("application/json").content(order)).andExpect(status().isCreated());
            assertThat(jdbc.queryForObject("select quote_currency from asset where ticker=?",String.class,ticker)).isNull();
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder summary=
                    org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/wallet/infoBasica/"+wallet);
            mvc.perform(summary).andExpect(status().isOk()).andExpect(jsonPath("$.patrimonioTotal").value(0))
                    .andExpect(jsonPath("$.avisos[0]").value("PatrimonioParcial"));
            when(assetProvider.validate(ticker)).thenReturn(new AssetTickerResult(ticker,ticker,false,
                    base.name(),base.longName(),"stock","stock",null,"BRL",null,null,true,new BigDecimal("123.45")));
            mvc.perform(post("/transactions").contentType("application/json").content(order)).andExpect(status().isCreated());
            assertThat(jdbc.queryForObject("select current_price from asset where ticker=?",BigDecimal.class,ticker)).isEqualByComparingTo("123.45");
            assertThat(jdbc.queryForObject("select quote_currency from asset where ticker=?",String.class,ticker)).isEqualTo("BRL");
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/wallet/"+wallet))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.assetPositions[0].currency").value("USD"))
                    .andExpect(jsonPath("$.assetPositions[0].quoteCurrency").value("BRL"));
            org.mockito.Mockito.verifyNoInteractions(quotes);
        } finally {
            jdbc.update("delete from \"transaction\" where wallet_id=?",wallet);
            jdbc.update("delete from asset_position where wallet_id=?",wallet);
            jdbc.update("delete from asset where ticker=?",ticker);
            jdbc.update("delete from wallet where id=?",wallet);
        }
    }

    private long wallet() {
        return jdbc.queryForObject("insert into wallet(name) values ('I2 QA') returning id", Long.class);
    }

    private String ticker() {
        return "I2" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase();
    }

    private AssetTickerResult info(String ticker) {
        return new AssetTickerResult(ticker, ticker, false, "Synthetic", "Synthetic", "stock", "stock",
                "B3", "BRL", null, null, true, null);
    }

    private String request(long wallet, String ticker, String type, String quantity, String price, String date) {
        return "{\"walletId\":" + wallet + ",\"ticker\":\"" + ticker + "\",\"type\":\"" + type
                + "\",\"assetType\":\"stock\",\"lastPrice\":null,\"quantity\":" + quantity
                + ",\"price\":" + new BigDecimal(price).stripTrailingZeros().toPlainString() + ",\"date\":\"" + date + "\",\"currency\":\"BRL\"}";
    }
}
