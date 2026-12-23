package com.brunoSantos.wallet_app.integration;

import com.brunoSantos.wallet_app.WalletApplication;
import com.brunoSantos.wallet_app.integration.awesomeapi.client.AwesomeApiClient;
import com.brunoSantos.wallet_app.integration.awesomeapi.dto.AwesomeApiQuote;
import com.brunoSantos.wallet_app.integration.awesomeapi.dto.RawCurrencyQuote;
import com.brunoSantos.wallet_app.integration.brapi.client.BrapiClient;
import com.brunoSantos.wallet_app.integration.brapi.dto.BrapiQuote;
import com.brunoSantos.wallet_app.integration.brapi.dto.BrapiTickerResponse;
import com.brunoSantos.wallet_app.integration.brapi.dto.BrapiTickerResult;
import com.brunoSantos.wallet_app.integration.smarterdividends.client.SmarterDividendsClient;
import com.brunoSantos.wallet_app.shared.testing.IsolatedPostgres;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static java.util.Map.entry;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Test classpath only. T4-FE uses the same database guards and external clients as T4-BE. */
@TestConfiguration(proxyBeanMethods = false)
public class WalletFlowServer {

    public static void main(String[] args) {
        if (!"true".equals(System.getenv("T4_SERVE")) || args.length != 0) {
            throw new IllegalStateException("Defina T4_SERVE=true e não passe argumentos ao servidor de teste");
        }
        int port = Integer.parseInt(System.getenv().getOrDefault("T4_PORT", "8080"));
        if (port < 0 || port > 65535 || !IsolatedPostgres.url().matches(".*/wallet_test_t4_[a-z0-9_]+")) {
            throw new IllegalStateException("Use uma porta válida e um banco descartável wallet_test_t4_<sufixo>");
        }
        var settings = TestPropertyValues.of(properties(port));
        var app = new SpringApplication(WalletApplication.class, WalletFlowServer.class);
        app.addInitializers(context -> settings.applyTo(context));
        app.run();
    }

    static Map<String, String> properties(int port) {
        String url = IsolatedPostgres.url();
        String user = System.getenv().getOrDefault("C3_TEST_DB_USER", "wallet_test");
        String password = System.getenv("DB_PASSWORD");
        if (!url.matches("jdbc:postgresql://(127\\.0\\.0\\.1|localhost)(:[0-9]+)?/wallet_test.*")
                || user.isBlank() || password == null || password.isBlank()) {
            throw new IllegalStateException("T4 exige PostgreSQL local com credenciais descartáveis");
        }
        // Flyway and Hikari both support URL overrides independent of spring.datasource.url.
        return Map.ofEntries(
                entry("server.address", "127.0.0.1"), entry("server.port", Integer.toString(port)),
                entry("spring.datasource.url", url), entry("spring.datasource.hikari.jdbc-url", url),
                entry("spring.datasource.username", user), entry("spring.datasource.password", password),
                entry("spring.datasource.driver-class-name", "org.postgresql.Driver"),
                entry("spring.flyway.url", url), entry("spring.flyway.user", user),
                entry("spring.flyway.password", password), entry("spring.flyway.enabled", "true"),
                entry("spring.flyway.clean-disabled", "true"), entry("spring.flyway.baseline-on-migrate", "false"),
                entry("spring.jpa.hibernate.ddl-auto", "validate"), entry("spring.jpa.show-sql", "false"),
                entry("wallet.assets.price-update-initial-delay", "86400000"),
                entry("wallet.assets.price-update-delay", "86400000"), entry("brapi.token", "synthetic-unused"));
    }

    @Bean
    @Primary
    BrapiClient syntheticBrapi() {
        var client = mock(BrapiClient.class);
        when(client.getTickerInfo(anyString(), eq(1), anyString())).thenAnswer(call -> {
            String ticker = call.getArgument(0);
            var quote = new BrapiQuote(new BigDecimal("25.00"), null, null, null);
            var stock = new BrapiTickerResult(ticker, ticker, false, ticker, ticker, "stock", "stock",
                    "B3", "BRL", null, null, true, quote);
            return new BrapiTickerResponse(List.of(stock), null, 0);
        });
        return client;
    }

    @Bean
    @Primary
    AwesomeApiClient syntheticCurrency() {
        var client = mock(AwesomeApiClient.class);
        var rate = new BigDecimal("5.00");
        var quote = new AwesomeApiQuote("USD", "BRL", "USD/BRL T4", rate, rate, BigDecimal.ZERO,
                BigDecimal.ZERO, rate, rate, "1704153600", "2024-01-02 00:00:00");
        when(client.getLatestQuote("USD-BRL")).thenReturn(Map.of("USDBRL", quote));
        when(client.getRawQuote("USD-BRL")).thenReturn(Map.of("USDBRL", new RawCurrencyQuote("USD", "BRL", rate)));
        return client;
    }

    @Bean
    @Primary
    SmarterDividendsClient unavailableSmarterDividends() {
        return mock(SmarterDividendsClient.class);
    }
}
