package com.brunoSantos.wallet_app.transaction.controller;

import com.brunoSantos.wallet_app.shared.testing.IsolatedPostgres;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariables;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Runs only with a disposable wallet_test_* PostgreSQL database. */
@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariables({
        @EnabledIfEnvironmentVariable(named = "C3_TEST_DB_URL", matches = "jdbc:postgresql:.*"),
        @EnabledIfEnvironmentVariable(named = "DB_PASSWORD", matches = ".+")
})
class TransactionHistoryPostgresTest {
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

    @Test
    void filters_wallet_ticker_type_and_inclusive_effective_dates_with_stable_sql_pages() throws Exception {
        long selected = wallet();
        long other = wallet();
        String ticker = "H" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase();
        String second = ticker + "B";
        asset(ticker);
        asset(second);
        row(selected, ticker, "BUY", "2026-10-30", "2026-12-01");
        long first = row(selected, ticker, "SELL", "2026-10-31", "2026-12-01");
        long secondId = row(selected, ticker, "BUY", "2026-10-31", "2026-12-01");
        row(selected, second, "BUY", "2026-10-31", "2026-12-01");
        row(other, ticker, "BUY", "2026-10-31", "2026-12-01");
        String path = "/wallet/{walletId}/transactions";

        mvc.perform(get(path, selected).param("ticker", ticker.toLowerCase()).param("from", "2026-10-31")
                        .param("to", "2026-10-31").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.page.totalElements").value(2))
                .andExpect(jsonPath("$.page.size").value(1))
                .andExpect(jsonPath("$.page.number").value(0))
                .andExpect(jsonPath("$.content[0].id").value(secondId))
                .andExpect(jsonPath("$.content[0].transactionDate").value("2026-10-31"))
                .andExpect(jsonPath("$.content[0].date").value("2026-12-01"))
                .andExpect(jsonPath("$.content[0].currency").value("BRL"));
        mvc.perform(get(path, selected).param("ticker", ticker).param("from", "2026-10-31")
                        .param("to", "2026-10-31").param("size", "1").param("page", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].id").value(first));
        mvc.perform(get(path, selected).param("ticker", ticker).param("type", "SELL")
                        .param("from", "2026-10-31").param("to", "2026-10-31"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.page.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(first));
        mvc.perform(get(path, selected).param("to", "2026-10-30"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.page.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].transactionDate").value("2026-10-30"));
        mvc.perform(get(path, selected).param("from", "2026-11-01"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.page.totalElements").value(0))
                .andExpect(jsonPath("$.content.length()").value(0));
        mvc.perform(get(path, other)).andExpect(status().isOk())
                .andExpect(jsonPath("$.page.totalElements").value(1));

        var plan = jdbc.queryForList("""
                explain select t.id from "transaction" t
                join asset a on a.ticker = t.asset_ticker
                where t.wallet_id = ? and a.ticker = ? and t.type = ?
                  and t.data_transaction >= ? and t.data_transaction <= ?
                order by t.data_transaction desc, t.id desc limit 20 offset 0
                """, String.class, selected, ticker, "BUY",
                LocalDate.parse("2026-10-30"), LocalDate.parse("2026-10-31"));
        assertThat(plan).isNotEmpty();
        System.out.println("I3 PostgreSQL EXPLAIN: " + plan);
    }

    @Test
    void legacy_history_keeps_registration_date_without_inventing_effective_date_or_currency() throws Exception {
        long selected = wallet();
        String ticker = "L" + UUID.randomUUID();
        jdbc.update("insert into asset(ticker) values (?)", ticker);
        jdbc.update("""
                insert into "transaction" (wallet_id, asset_ticker, type, quantity, price, date)
                values (?, ?, 'BUY', 1, 38.75, '2024-02-29')
                """, selected, ticker);

        mvc.perform(get("/wallet/{walletId}/transactions", selected)).andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].date").value("2024-02-29"))
                .andExpect(jsonPath("$.content[0].transactionDate").value(nullValue()))
                .andExpect(jsonPath("$.content[0].nameAsset").value(nullValue()))
                .andExpect(jsonPath("$.content[0].currency").value(nullValue()))
                .andExpect(jsonPath("$.content[0].originalCurrency").value(nullValue()))
                .andExpect(jsonPath("$.content[0].originalPrice").value(nullValue()))
                .andExpect(jsonPath("$.content[0].exchangeRate").value(nullValue()));
    }

    @Test
    void rejects_invalid_parameters_and_distinguishes_empty_wallet_from_missing_wallet() throws Exception {
        long existing = wallet();
        String path = "/wallet/{walletId}/transactions";
        mvc.perform(get(path, existing)).andExpect(status().isOk())
                .andExpect(jsonPath("$.page.size").value(20))
                .andExpect(jsonPath("$.page.totalElements").value(0))
                .andExpect(jsonPath("$.content.length()").value(0));
        for (String[] invalid : new String[][]{
                {"page", "-1"}, {"size", "0"}, {"size", "101"}, {"page", "2147483647"},
                {"ticker", "  "}, {"type", "DIVIDEND"}, {"type", ""}, {"type", "buy"},
                {"from", "2026-02-30"}, {"to", "31/10/2026"}, {"from", ""},
                {"from", "2026-11-01"}, {"size", "abc"}}) {
            var request = get(path, existing).param(invalid[0], invalid[1]);
            if ("2026-11-01".equals(invalid[1])) request.param("to", "2026-10-31");
            mvc.perform(request).andExpect(status().isBadRequest());
        }
        mvc.perform(get(path, Long.MAX_VALUE)).andExpect(status().isNotFound());
        mvc.perform(get(path, existing).param("page", "1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.page.totalElements").value(0));
        mvc.perform(get(path, existing).param("size", "100")).andExpect(status().isOk())
                .andExpect(jsonPath("$.page.size").value(100));
    }

    @Test
    void keeps_error_envelope_and_validates_history_before_looking_up_the_wallet() throws Exception {
        String path = "/wallet/{walletId}/transactions";
        long missing = Long.MAX_VALUE;
        mvc.perform(get(path, missing).param("page", "-1").param("ticker", " ").param("type", "buy"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Página inválida ou tamanho fora do intervalo de 1 a 100"));
        mvc.perform(get(path, missing).param("ticker", " ").param("type", "buy").param("from", "2026-02-30"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Ticker inválido"));
        mvc.perform(get(path, missing).param("type", "buy").param("from", "2026-02-30"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Tipo inválido: use BUY ou SELL"));
        mvc.perform(get(path, missing).param("from", "2026-02-30"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Data inválida: use yyyy-MM-dd"));
        mvc.perform(get(path, missing).param("from", "2026-11-01").param("to", "2026-10-31"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Intervalo de datas invertido"));
        mvc.perform(get(path, missing))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Carteira não encontrada"));
    }

    @Test
    void sql_pagination_counts_all_rows_but_returns_only_requested_slice_and_keeps_currency_fields() throws Exception {
        long selected = wallet();
        long other = wallet();
        String ticker = "Q" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase();
        asset(ticker);
        // All effective dates tie; registration date must not influence ordering or filtering.
        long[] ids = new long[105];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = row(selected, ticker, "BUY", "2026-01-15",
                    i % 2 == 0 ? "2026-12-01" : "2026-01-01");
        }
        row(other, ticker, "BUY", "2026-01-15", "2026-12-01");
        String path = "/wallet/{walletId}/transactions";
        mvc.perform(get(path, selected).param("from", "2026-01-15").param("to", "2026-01-15")
                        .param("size", "100"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.page.totalElements").value(105))
                .andExpect(jsonPath("$.page.number").value(0))
                .andExpect(jsonPath("$.content.length()").value(100))
                .andExpect(jsonPath("$.content[0].id").value(ids[104]))
                .andExpect(jsonPath("$.content[99].id").value(ids[5]))
                .andExpect(jsonPath("$.content[0].date").value("2026-12-01"))
                .andExpect(jsonPath("$.content[0].transactionDate").value("2026-01-15"))
                .andExpect(jsonPath("$.content[0].currency").value("BRL"))
                .andExpect(jsonPath("$.content[0].originalCurrency").value("BRL"));
        mvc.perform(get(path, selected).param("size", "100").param("page", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.page.totalElements").value(105))
                .andExpect(jsonPath("$.content.length()").value(5))
                .andExpect(jsonPath("$.content[0].id").value(ids[4]))
                .andExpect(jsonPath("$.content[4].id").value(ids[0]));
        mvc.perform(get(path, selected).param("size", "1").param("page", "104"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.page.totalElements").value(105))
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(ids[0]));
        mvc.perform(get(path, selected).param("size", "100").param("page", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.page.totalElements").value(105))
                .andExpect(jsonPath("$.content.length()").value(0));
    }

    private long wallet() {
        return jdbc.queryForObject("insert into wallet (name) values (?) returning id", Long.class, "I3 QA " + UUID.randomUUID());
    }

    private void asset(String ticker) {
        jdbc.update("insert into asset (ticker, name, type) values (?, 'Synthetic', 'STOCK')", ticker);
    }

    private long row(long wallet, String ticker, String type, String effective, String registered) {
        return jdbc.queryForObject("""
                insert into "transaction" (wallet_id, asset_ticker, type, quantity, price,
                    currency, original_currency, original_price, date, data_transaction)
                values (?, ?, ?, 1, 38.75, 'BRL', 'BRL', 38.75, ?::date, ?::date) returning id
                """, Long.class, wallet, ticker, type, registered, effective);
    }
}
