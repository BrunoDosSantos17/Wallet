package com.brunoSantos.wallet_app.transaction.controller;

import com.brunoSantos.wallet_app.asset.provider.AssetProvider;
import com.brunoSantos.wallet_app.asset.provider.AssetTickerResult;
import com.brunoSantos.wallet_app.transaction.domain.TransactionType;
import com.brunoSantos.wallet_app.transaction.dto.CreateTransactionRequest;
import com.brunoSantos.wallet_app.transaction.dto.TransactionResponse;
import com.brunoSantos.wallet_app.transaction.service.TransactionService;
import com.brunoSantos.wallet_app.wallet.domain.Wallet;
import com.brunoSantos.wallet_app.wallet.repository.WalletRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** In-memory H2 integration, not a substitute for PostgreSQL dialect/locking tests. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:i2qa;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.jpa.show-sql=false",
        "brapi.token=synthetic-token-not-used"
})
@AutoConfigureMockMvc
class TransactionH2IntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionService service;
    @Autowired WalletRepository walletRepository;
    @MockitoBean AssetProvider assetProvider;

    @Test
    void post_buy_and_sell_round_trip_all_response_fields_and_persist_balance() throws Exception {
        long wallet = wallet();
        String ticker = ticker();
        when(assetProvider.validate(ticker)).thenReturn(info(ticker));
        LocalDate effectiveBuy = LocalDate.now().minusDays(30);
        LocalDate effectiveSell = effectiveBuy.plusDays(1);

        LocalDate beforeBuy = LocalDate.now();
        String buy = mvc.perform(post("/transactions").contentType("application/json")
                        .content(payload(wallet, ticker, "BUY", "1.500000000000", "38.75000000", effectiveBuy)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("BUY"))
                .andExpect(jsonPath("$.ticker").value(ticker))
                .andExpect(jsonPath("$.transactionDate").value(effectiveBuy.toString()))
                .andExpect(jsonPath("$.nameWallet").value("I2 QA"))
                .andExpect(jsonPath("$.nameAsset").value("Synthetic"))
                .andReturn().getResponse().getContentAsString();
        LocalDate afterBuy = LocalDate.now();
        assertResponseAndRow(buy, wallet, ticker, "BUY", effectiveBuy, beforeBuy, afterBuy,
                "1.500000000000", "38.75000000");

        LocalDate beforeSell = LocalDate.now();
        String sell = mvc.perform(post("/transactions").contentType("application/json")
                        .content(payload(wallet, ticker, "SELL", "0.500000000000", "39.25000000", effectiveSell)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("SELL"))
                .andExpect(jsonPath("$.ticker").value(ticker))
                .andExpect(jsonPath("$.transactionDate").value(effectiveSell.toString()))
                .andReturn().getResponse().getContentAsString();
        LocalDate afterSell = LocalDate.now();
        assertResponseAndRow(sell, wallet, ticker, "SELL", effectiveSell, beforeSell, afterSell,
                "0.500000000000", "39.25000000");
        assertThat(count(wallet)).isEqualTo(2);
        assertThat(balance(wallet, ticker)).isEqualByComparingTo("1");
    }

    @Test
    void rest_errors_and_failed_sale_roll_back_database_changes() throws Exception {
        long wallet = wallet();
        String ticker = ticker();
        when(assetProvider.validate(ticker)).thenReturn(info(ticker));
        LocalDate date = LocalDate.now().minusDays(20);

        mvc.perform(post("/transactions").contentType("application/json")
                        .content(payload(wallet, ticker, "BUY", "0", "10", date)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/transactions").contentType("application/json")
                        .content(payload(wallet, ticker, "BUY", "1", "0", date)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/transactions").contentType("application/json")
                        .content(payload(wallet, ticker, "BUY", "1", "10", "31/02/2026")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").exists());
        mvc.perform(post("/transactions").contentType("application/json")
                        .content(payload(Long.MAX_VALUE, ticker, "BUY", "1", "10", date)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Carteira não encontrada"));
        // Service has already created an asset and empty position when sell throws;
        // absence of both proves rollback of a real service transaction, not test-fixture rollback.
        mvc.perform(post("/transactions").contentType("application/json")
                        .content(payload(wallet, ticker, "SELL", "1", "10", date)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").exists());
        assertThat(count(wallet)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from asset where ticker=?", Integer.class, ticker)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from asset_position where wallet_id=?", Integer.class, wallet)).isZero();
    }

    @Test
    void imported_transaction_maps_same_contract_and_replay_or_retroactive_request_cannot_mutate_state() throws Exception {
        long wallet = wallet();
        String ticker = ticker();
        when(assetProvider.validate(ticker)).thenReturn(info(ticker));
        LocalDate effective = LocalDate.now().minusDays(10);
        var imported = new CreateTransactionRequest(wallet, ticker, TransactionType.BUY, "stock", null,
                new BigDecimal("2"), new BigDecimal("10"), effective.format(DateTimeFormatter.ofPattern("dd/MM/uuuu")));
        LocalDate before = LocalDate.now();
        var saved = service.createImported(imported, info(ticker));
        LocalDate after = LocalDate.now();
        var response = TransactionResponse.fromEntity(saved);
        assertThat(response.id()).isNotNull().isPositive();
        assertThat(response.type()).isEqualTo(TransactionType.BUY);
        assertThat(response.ticker()).isEqualTo(ticker);
        assertThat(response.transactionDate()).isEqualTo(effective);
        assertThat(response.date()).isBetween(before, after);
        assertThat(response.nameWallet()).isEqualTo("I2 QA");
        assertThat(response.nameAsset()).isEqualTo("Synthetic");
        assertThat(response.quantity()).isEqualByComparingTo("2");
        assertThat(response.price()).isEqualByComparingTo("10");
        assertThat(saved.getImportIdentity()).isNotBlank();
        assertThat(jdbc.queryForObject("select import_identity from \"TRANSACTION\" where id=?",
                String.class, saved.getId())).isEqualTo(saved.getImportIdentity());

        assertThatThrownBy(() -> service.createImported(imported, info(ticker)))
                .hasMessageContaining("duplicada");
        mvc.perform(post("/transactions").contentType("application/json")
                        .content(payload(wallet, ticker, "BUY", "1", "10", effective.minusDays(1))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").exists());
        assertThat(count(wallet)).isEqualTo(1);
        assertThat(balance(wallet, ticker)).isEqualByComparingTo("2");
    }

    private void assertResponseAndRow(String body, long wallet, String ticker, String type,
                                      LocalDate effective, LocalDate before, LocalDate after,
                                      String quantity, String price) throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(body);
        long id = json.get("id").asLong();
        assertThat(id).isPositive();
        assertThat(json.size()).isEqualTo(13);
        assertThat(json.get("nameWallet").asText()).isEqualTo("I2 QA");
        assertThat(json.get("nameAsset").asText()).isEqualTo("Synthetic");
        assertThat(json.get("type").asText()).isEqualTo(type);
        assertThat(json.get("ticker").asText()).isEqualTo(ticker);
        assertThat(json.get("transactionDate").asText()).isEqualTo(effective.toString());
        assertThat(LocalDate.parse(json.get("date").asText())).isBetween(before, after);
        assertThat(body).contains("\"quantity\":" + quantity, "\"price\":" + price);
        assertThat(jdbc.queryForObject("select data_transaction from \"TRANSACTION\" where id=? and wallet_id=? and asset_ticker=?",
                LocalDate.class, id, wallet, ticker)).isEqualTo(effective);
        assertThat(jdbc.queryForObject("select date from \"TRANSACTION\" where id=?", LocalDate.class, id))
                .isBetween(before, after);
    }

    private long wallet() {
        return walletRepository.saveAndFlush(Wallet.builder().name("I2 QA").build()).getId();
    }

    private int count(long wallet) {
        return jdbc.queryForObject("select count(*) from \"TRANSACTION\" where wallet_id=?", Integer.class, wallet);
    }

    private BigDecimal balance(long wallet, String ticker) {
        return jdbc.queryForObject("select quantity from asset_position where wallet_id=? and asset_ticker=?",
                BigDecimal.class, wallet, ticker);
    }

    private String ticker() {
        return "I2" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase();
    }

    private AssetTickerResult info(String ticker) {
        return new AssetTickerResult(ticker, ticker, false, "Synthetic", "Synthetic", "stock", "stock",
                "B3", "BRL", null, null, true, null);
    }

    private String payload(long wallet, String ticker, String type, String quantity, String price, LocalDate date) {
        return payload(wallet, ticker, type, quantity, price, date.format(DateTimeFormatter.ofPattern("dd/MM/uuuu")));
    }

    private String payload(long wallet, String ticker, String type, String quantity, String price, String date) {
        return "{\"walletId\":" + wallet + ",\"ticker\":\"" + ticker + "\",\"type\":\"" + type
                + "\",\"assetType\":\"stock\",\"lastPrice\":null,\"quantity\":" + quantity
                + ",\"price\":" + new BigDecimal(price).stripTrailingZeros().toPlainString() + ",\"date\":\"" + date + "\",\"currency\":\"BRL\"}";
    }
}
