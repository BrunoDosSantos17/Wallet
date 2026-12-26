package com.brunoSantos.wallet_app.transaction.controller;

import com.brunoSantos.wallet_app.asset.provider.AssetProvider;
import com.brunoSantos.wallet_app.asset.provider.AssetTickerResult;
import com.brunoSantos.wallet_app.integration.awesomeapi.client.AwesomeApiClient;
import com.brunoSantos.wallet_app.integration.awesomeapi.dto.RawCurrencyQuote;
import com.brunoSantos.wallet_app.transaction.domain.TransactionType;
import com.brunoSantos.wallet_app.transaction.dto.CreateTransactionRequest;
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
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** H2 proves basic HTTP/JPA behavior only, not PostgreSQL migration or lock semantics. */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:currency;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
    "spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect", "spring.jpa.show-sql=false",
    "brapi.token=synthetic-unused"
})
@AutoConfigureMockMvc
class TransactionCurrencyIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired WalletRepository wallets;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionService service;
    @MockitoBean AssetProvider provider;
    @MockitoBean AwesomeApiClient quotes;
    private final com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();

    record Fixture(long wallet, String ticker) {}
    private Fixture fixture() {
        var f = new Fixture(wallets.saveAndFlush(Wallet.builder().name("Currency test").build()).getId(),
                "T" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase());
        when(provider.validate(f.ticker())).thenReturn(info(f.ticker()));
        return f;
    }
    private AssetTickerResult info(String ticker) {
        return new AssetTickerResult(ticker, ticker, false, "Synthetic", "Synthetic", "stock", "stock", "B3", "BRL", null, null, true, null);
    }
    private String body(Fixture f, String currency, String extra) {
        return "{\"walletId\":"+ f.wallet()+",\"ticker\":\""+ f.ticker()+"\",\"type\":\"BUY\",\"assetType\":\"stock\",\"quantity\":0.5,\"price\":10.25,\"date\":\"01/01/2026\",\"currency\":\""+currency+"\""+extra+"}";
    }
    private String postBody(String body, int status) throws Exception {
        return mvc.perform(post("/transactions").contentType("application/json").content(body))
                .andExpect(status().is(status)).andReturn().getResponse().getContentAsString();
    }
    private String confirm(String challenge, String mode, String rate) throws Exception {
        var c = json.readTree(challenge);
        return ",\"conversion\":{\"mode\":\""+mode+"\",\"positionVersion\":"+c.get("positionVersion")+",\"operationKey\":\""+c.get("operationKey").asText()+"\""+(rate==null?"":",\"rate\":"+rate)+"}";
    }
    private int count(Fixture f) { return jdbc.queryForObject("select count(*) from \"TRANSACTION\" where wallet_id=?", Integer.class, f.wallet()); }
    private void rate(String value) {
        when(quotes.getRawQuote("USD-BRL")).thenReturn(Map.of("USDBRL", new RawCurrencyQuote("USD", "BRL", new BigDecimal(value))));
    }

    @Test void catalog_and_preview_come_from_backend_without_precision_loss() throws Exception {
        mvc.perform(get("/transactions/options")).andExpect(status().isOk())
                .andExpect(jsonPath("$.assetTypes.length()").value(6)).andExpect(jsonPath("$.currencies[1].code").value("USD"));
        rate("5.123456789123456789");
        mvc.perform(get("/transactions/exchange-rate")).andExpect(status().isOk())
                .andExpect(jsonPath("$.rate").value("5.123456789123456789"));
    }

    @Test void original_brl_and_usd_are_persisted_without_conversion_and_dto_has_currency() throws Exception {
        for (String currency : new String[]{"BRL","USD"}) {
            var f=fixture(); var response=json.readTree(postBody(body(f,currency,""),201));
            assertThat(response.get("currency").asText()).isEqualTo(currency);
            assertThat(response.get("originalCurrency").asText()).isEqualTo(currency);
            assertThat(response.get("originalPrice").decimalValue()).isEqualByComparingTo("10.25");
            assertThat(response.get("exchangeRate").isNull()).isTrue();
            assertThat(jdbc.queryForObject("select currency from asset_position where wallet_id=?",String.class,f.wallet())).isEqualTo(currency);
            assertThat(jdbc.queryForObject("select price from \"TRANSACTION\" where wallet_id=?",BigDecimal.class,f.wallet())).isEqualByComparingTo("10.25");
            mvc.perform(get("/wallet/"+f.wallet())).andExpect(status().isOk()).andExpect(jsonPath("$.assetPositions[0].currency").value(currency));
        }
    }

    @Test void challenge_does_not_write_and_manual_confirmation_preserves_audit_and_rejects_replay() throws Exception {
        var f=fixture(); postBody(body(f,"BRL",""),201);
        String challenge=postBody(body(f,"USD",""),409);
        assertThat(json.readTree(challenge).get("status").intValue()).isEqualTo(409);
        assertThat(json.readTree(challenge).get("errors").isArray()).isTrue();
        assertThat(json.readTree(challenge).get("errors").size()).isZero();
        assertThat(json.readTree(challenge).get("code").asText()).isEqualTo("CONVERSION_REQUIRED");
        assertThat(count(f)).isEqualTo(1);
        String conversion=confirm(challenge,"MANUAL","5.12");
        var saved=json.readTree(postBody(body(f,"USD",conversion),201));
        assertThat(saved.get("price").decimalValue()).isEqualByComparingTo("52.48");
        assertThat(saved.get("currency").asText()).isEqualTo("BRL");
        assertThat(saved.get("originalCurrency").asText()).isEqualTo("USD");
        assertThat(saved.get("originalPrice").decimalValue()).isEqualByComparingTo("10.25");
        assertThat(jdbc.queryForObject("select exchange_rate from \"TRANSACTION\" where id=?",BigDecimal.class,saved.get("id").longValue())).isEqualByComparingTo("5.12");
        assertThat(jdbc.queryForObject("select average_price from asset_position where wallet_id=?",BigDecimal.class,f.wallet())).isEqualByComparingTo("31.365");
        postBody(body(f,"USD",conversion),409);
        assertThat(count(f)).isEqualTo(2);
        verifyNoInteractions(quotes);
    }

    @Test void current_confirmation_requeries_and_uses_new_rate_not_client_rate() throws Exception {
        var f=fixture(); postBody(body(f,"BRL",""),201);
        var challenge=postBody(body(f,"USD",""),409);
        rate("5.123456789");
        mvc.perform(get("/transactions/exchange-rate")).andExpect(status().isOk());
        rate("5.223456789");
        var saved=json.readTree(postBody(body(f,"USD",confirm(challenge,"CURRENT","999")),201));
        assertThat(saved.get("exchangeRate").asText()).isEqualTo("5.223456789");
        assertThat(saved.get("price").decimalValue()).isEqualByComparingTo("53.54043209");
        assertThat(jdbc.queryForObject("select exchange_rate from \"TRANSACTION\" where id=?",BigDecimal.class,saved.get("id").longValue())).isEqualByComparingTo("5.223456789");
        verify(quotes,times(2)).getRawQuote("USD-BRL");
    }

    @Test void failed_quote_invalid_manual_and_changed_context_never_mutate_position() throws Exception {
        var f=fixture(); postBody(body(f,"BRL",""),201);
        String challenge=postBody(body(f,"USD",""),409);
        when(quotes.getRawQuote("USD-BRL")).thenThrow(new IllegalStateException("internal"))
                .thenThrow(new org.springframework.web.client.RestClientException("provider unavailable"));
        assertThat(postBody(body(f,"USD",confirm(challenge,"CURRENT",null)),500)).doesNotContain("internal");
        assertThat(postBody(body(f,"USD",confirm(challenge,"CURRENT",null)),502)).doesNotContain("provider unavailable");
        for (String value:new String[]{"0","-1","1.234"}) postBody(body(f,"USD",confirm(challenge,"MANUAL",value)),400);
        postBody(body(f,"USD",confirm(challenge,"MANUAL","5")).replace("10.25","10.26"),409);
        assertThat(count(f)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select average_price from asset_position where wallet_id=?",BigDecimal.class,f.wallet())).isEqualByComparingTo("10.25");
        postBody(body(f,"BRL",""),201); // concurrent operation makes the old consent obsolete
        postBody(body(f,"USD",confirm(challenge,"MANUAL","5")),409);
        assertThat(count(f)).isEqualTo(2);
    }

    @Test void unknown_legacy_reverse_and_import_into_known_position_are_rejected_safely() throws Exception {
        var legacy=fixture();
        service.createImported(new CreateTransactionRequest(legacy.wallet(),legacy.ticker(),TransactionType.BUY,"stock",null,
                BigDecimal.ONE,new BigDecimal("1.12345678"),"01/01/2026"),info(legacy.ticker()));
        assertThat(postBody(body(legacy,"BRL",""),409)).contains("desconhecida");
        assertThat(jdbc.queryForObject("select price from \"TRANSACTION\" where wallet_id=?",BigDecimal.class,legacy.wallet())).isEqualByComparingTo("1.12345678");
        assertThat(jdbc.queryForObject("select currency from asset_position where wallet_id=?",String.class,legacy.wallet())).isNull();
        var usd=fixture(); postBody(body(usd,"USD",""),201);
        assertThat(postBody(body(usd,"BRL",""),409)).contains("não é suportada");
        assertThatThrownBy(()->service.createImported(new CreateTransactionRequest(usd.wallet(),usd.ticker(),TransactionType.BUY,"stock",null,
                BigDecimal.ONE,BigDecimal.TEN,"01/01/2026"),info(usd.ticker()))).hasMessageContaining("sem moeda");
        assertThat(count(usd)).isEqualTo(1);
    }

    @Test void invalid_manual_price_currency_type_and_date_never_write() throws Exception {
        var f=fixture(); String valid=body(f,"BRL","");
        for(String invalid:new String[]{valid.replace("10.25","10.251"),valid.replace("BRL","EUR"),
                valid.replace(",\"currency\":\"BRL\"",""),valid.replace("stock","invalid"),valid.replace("stock","fii"),
                valid.replace("01/01/2026","31/02/2026"),valid.replace("01/01/2026","01/01/0000"),valid.replace("0.5","-1")}) postBody(invalid,400);
        assertThat(count(f)).isZero();
    }

    @Test void zero_balance_can_start_a_new_currency_without_converting_old_history() throws Exception {
        var f=fixture();postBody(body(f,"USD",""),201);
        postBody(body(f,"USD","").replace("BUY","SELL"),201);
        postBody(body(f,"BRL",""),201);
        assertThat(jdbc.queryForObject("select currency from asset_position where wallet_id=?",String.class,f.wallet())).isEqualTo("BRL");
        assertThat(jdbc.queryForObject("select average_price from asset_position where wallet_id=?",BigDecimal.class,f.wallet())).isEqualByComparingTo("10.25");
        verifyNoInteractions(quotes);
    }

    @Test void known_usd_provider_quote_must_not_be_persisted_as_brl_market_value() throws Exception {
        var f=fixture();
        when(provider.validate(f.ticker())).thenReturn(new AssetTickerResult(f.ticker(),f.ticker(),false,
                "Synthetic","Synthetic","stock","stock","Synthetic","USD",null,null,true,new BigDecimal("123.45")));
        postBody(body(f,"USD",""),201);
        BigDecimal marketQuote=jdbc.queryForObject("select current_price from asset where ticker=?",BigDecimal.class,f.ticker());
        assertThat(marketQuote == null || marketQuote.signum() == 0)
                .as("known USD quote must not enter the BRL market-value pipeline without authorized conversion; persisted=%s",marketQuote)
                .isTrue();
    }

    @Test void market_quote_currency_is_independent_of_order_currency_and_partial_summary_never_adds_foreign_prices() throws Exception {
        for(String currency:new String[]{null,"USD","EUR","BRL"}) {
            var f=fixture();
            when(provider.validate(f.ticker())).thenReturn(new AssetTickerResult(f.ticker(),f.ticker(),false,
                    "Synthetic","Synthetic","stock","stock",null,currency,null,null,true,new BigDecimal("123.45")));
            var response=json.readTree(postBody(body(f,"USD",""),201));
            assertThat(response.get("currency").asText()).isEqualTo("USD");
            assertThat(response.get("originalPrice").decimalValue()).isEqualByComparingTo("10.25");
            assertThat(response.get("exchangeRate").isNull()).isTrue();
            String persisted=jdbc.queryForObject("select quote_currency from asset where ticker=?",String.class,f.ticker());
            var wallet=json.readTree(mvc.perform(get("/wallet/"+f.wallet())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            var position=wallet.get("assetPositions").get(0);
            var summary=json.readTree(mvc.perform(get("/wallet/infoBasica/"+f.wallet())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            if("BRL".equals(currency)) {
                assertThat(persisted).isEqualTo("BRL");
                assertThat(position.get("quoteCurrency").asText()).isEqualTo("BRL");
                assertThat(position.get("currentPrice").decimalValue()).isEqualByComparingTo("123.45");
                assertThat(summary.get("patrimonioTotal").decimalValue()).isEqualByComparingTo("61.73");
                assertThat(summary.get("avisos").toString()).doesNotContain("PatrimonioParcial");
            } else {
                assertThat(persisted).isNull();
                assertThat(position.get("currentPrice").isNull()).isTrue();
                assertThat(position.get("marketValue").isNull()).isTrue();
                assertThat(position.get("lastPriceUpdate").isNull()).isTrue();
                assertThat(summary.get("patrimonioTotal").decimalValue()).isEqualByComparingTo("0");
                assertThat(summary.get("avisos").toString()).contains("PatrimonioParcial");
            }
        }
        verifyNoInteractions(quotes);
    }

    @Test void transaction_and_refresh_keep_only_last_verified_brl_quote_without_relabeling_usd_or_unknown_legacy() throws Exception {
        var f=fixture();
        when(provider.validate(f.ticker())).thenReturn(new AssetTickerResult(f.ticker(),f.ticker(),false,
                "Synthetic","Synthetic","stock","stock",null,"BRL",null,null,true,new BigDecimal("100")));
        postBody(body(f,"BRL",""),201);
        var time=jdbc.queryForObject("select last_update from asset where ticker=?",java.time.LocalDateTime.class,f.ticker());
        when(provider.validate(f.ticker())).thenReturn(new AssetTickerResult(f.ticker(),f.ticker(),false,
                "Synthetic","Synthetic","stock","stock",null,"USD",null,null,true,new BigDecimal("999")));
        String challenge=postBody(body(f,"USD",""),409);
        var converted=json.readTree(postBody(body(f,"USD",confirm(challenge,"MANUAL","5.12")),201));
        assertThat(converted.get("currency").asText()).isEqualTo("BRL");
        assertThat(converted.get("originalCurrency").asText()).isEqualTo("USD");
        assertThat(converted.get("price").decimalValue()).isEqualByComparingTo("52.48");
        // Consent converts the operation only, never the USD market quote.
        mvc.perform(get("/wallet/infoBasica/"+f.wallet()+"/atualizar")).andExpect(status().isOk())
                .andExpect(jsonPath("$.patrimonioTotal").value(100));
        assertThat(jdbc.queryForObject("select current_price from asset where ticker=?",BigDecimal.class,f.ticker())).isEqualByComparingTo("100");
        assertThat(jdbc.queryForObject("select last_update from asset where ticker=?",java.time.LocalDateTime.class,f.ticker())).isEqualTo(time);
        assertThat(jdbc.queryForObject("select quote_currency from asset where ticker=?",String.class,f.ticker())).isEqualTo("BRL");
        // Simulate an already persisted, unproven legacy value. Reads must not backfill BRL.
        jdbc.update("update asset set quote_currency=null,current_price=999 where ticker=?",f.ticker());
        mvc.perform(get("/wallet/"+f.wallet())).andExpect(status().isOk()).andExpect(jsonPath("$.assetPositions[0].currentPrice").isEmpty());
        mvc.perform(get("/wallet/infoBasica/"+f.wallet())).andExpect(status().isOk())
                .andExpect(jsonPath("$.patrimonioTotal").value(0)).andExpect(jsonPath("$.avisos[0]").value("PatrimonioParcial"));
        when(provider.validate(f.ticker())).thenReturn(new AssetTickerResult(f.ticker(),f.ticker(),false,
                "Synthetic","Synthetic","stock","stock",null,"BRL",null,null,true,new BigDecimal("200")));
        mvc.perform(get("/wallet/infoBasica/"+f.wallet()+"/atualizar")).andExpect(status().isOk())
                .andExpect(jsonPath("$.patrimonioTotal").value(200)).andExpect(jsonPath("$.avisos").isEmpty());
        assertThat(jdbc.queryForObject("select quote_currency from asset where ticker=?",String.class,f.ticker())).isEqualTo("BRL");
        verify(provider,never()).getPrice(any());
        verifyNoInteractions(quotes);
    }

    @Test void summary_and_position_distinguish_verified_zero_from_missing_or_unproven_prices_and_ignore_closed_positions() throws Exception {
        var f=fixture(); postBody(body(f,"USD",""),201);
        Object[][] cases={{"BRL",BigDecimal.ZERO,true},{null,BigDecimal.ZERO,false},{"USD",BigDecimal.ZERO,false},
                {"BRL",null,false},{"BRL",BigDecimal.ONE.negate(),false}};
        for(Object[] scenario:cases) {
            boolean provenZero=(boolean)scenario[2];
            jdbc.update("update asset set quote_currency=?,current_price=?,last_update=? where ticker=?",
                    scenario[0],scenario[1],java.time.LocalDateTime.of(2026,1,1,12,0),f.ticker());
            jdbc.update("update asset_position set quantity=0.5 where wallet_id=?",f.wallet());
            var wallet=json.readTree(mvc.perform(get("/wallet/"+f.wallet())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            var position=wallet.get("assetPositions").get(0);
            assertThat(position.get("currency").asText()).isEqualTo("USD");
            assertThat(position.get("averagePrice").decimalValue()).isEqualByComparingTo("10.25");
            assertThat(position.get("totalCost").decimalValue()).isEqualByComparingTo("5.13");
            if(provenZero) {
                assertThat(position.get("currentPrice").decimalValue()).isEqualByComparingTo("0");
                assertThat(position.get("marketValue").decimalValue()).isEqualByComparingTo("0");
                assertThat(position.get("quoteCurrency").asText()).isEqualTo("BRL");
                assertThat(position.get("lastPriceUpdate").isNull()).isFalse();
            } else {
                for(String field:new String[]{"currentPrice","marketValue","quoteCurrency","lastPriceUpdate"})
                    assertThat(position.get(field).isNull()).as(field).isTrue();
            }
            mvc.perform(get("/wallet/infoBasica/"+f.wallet())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.patrimonioTotal").value(0)).andExpect(jsonPath("$.ativosCarteira").value(1))
                    .andExpect(jsonPath("$.avisos.length()").value(provenZero?0:1));
            jdbc.update("update asset_position set quantity=0 where wallet_id=?",f.wallet());
            mvc.perform(get("/wallet/infoBasica/"+f.wallet())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.patrimonioTotal").value(0)).andExpect(jsonPath("$.ativosCarteira").value(0))
                    .andExpect(jsonPath("$.distribuicao").isEmpty()).andExpect(jsonPath("$.avisos").isEmpty());
        }
        verifyNoInteractions(quotes);
    }

    @Test void converted_underflow_and_overflow_roll_back_and_allow_retry_with_same_consent() throws Exception {
        var f=fixture(); postBody(body(f,"BRL",""),201);
        var challenge=postBody(body(f,"USD",""),409);
        for (String invalidRate : new String[]{"0.00000000000000000001", "1000000000000000000000000000000"}) {
            rate(invalidRate);
            postBody(body(f,"USD",confirm(challenge,"CURRENT",null)),400);
            assertThat(count(f)).isEqualTo(1);
            assertThat(jdbc.queryForObject("select quantity from asset_position where wallet_id=?",BigDecimal.class,f.wallet())).isEqualByComparingTo("0.5");
            assertThat(jdbc.queryForObject("select average_price from asset_position where wallet_id=?",BigDecimal.class,f.wallet())).isEqualByComparingTo("10.25");
        }
        rate("5.12");
        postBody(body(f,"USD",confirm(challenge,"CURRENT",null)),201);
        assertThat(count(f)).isEqualTo(2);
    }

    @Test void insufficient_sell_after_conversion_keeps_audit_and_position_unchanged() throws Exception {
        var f=fixture(); postBody(body(f,"BRL",""),201);
        String sell=body(f,"USD","").replace("BUY","SELL").replace("0.5","0.75");
        var challenge=postBody(sell,409);
        String consent=confirm(challenge,"MANUAL","5.12");
        assertThat(postBody(body(f,"USD",consent).replace("BUY","SELL").replace("0.5","0.75"),409))
                .doesNotContain("CONVERSION_REQUIRED");
        assertThat(count(f)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select quantity from asset_position where wallet_id=?",BigDecimal.class,f.wallet())).isEqualByComparingTo("0.5");
        assertThat(jdbc.queryForObject("select average_price from asset_position where wallet_id=?",BigDecimal.class,f.wallet())).isEqualByComparingTo("10.25");
        verifyNoInteractions(quotes);
    }

    @Test void two_concurrent_confirmations_cannot_apply_the_same_version_twice() throws Exception {
        var f=fixture();postBody(body(f,"BRL",""),201);
        var c=json.readTree(postBody(body(f,"USD",""),409));
        var consent=new com.brunoSantos.wallet_app.transaction.dto.ConversionRequest(
                com.brunoSantos.wallet_app.transaction.dto.ConversionRequest.Mode.MANUAL,new BigDecimal("5.12"),
                c.get("positionVersion").longValue(),c.get("operationKey").asText());
        var request=new CreateTransactionRequest(f.wallet(),f.ticker(),TransactionType.BUY,"stock",null,
                new BigDecimal("0.5"),new BigDecimal("10.25"),"01/01/2026",
                com.brunoSantos.wallet_app.transaction.domain.TransactionCurrency.USD,consent);
        var start=new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.Callable<Boolean> attempt=()->{
            start.await();
            try {service.create(request);return true;}
            catch(org.springframework.web.server.ResponseStatusException ex) {
                assertThat(ex.getStatusCode().value()).isEqualTo(409);return false;
            }
        };
        try(var executor=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var one=executor.submit(attempt);var two=executor.submit(attempt);start.countDown();
            assertThat(java.util.List.of(one.get(10,java.util.concurrent.TimeUnit.SECONDS),two.get(10,java.util.concurrent.TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true,false);
        }
        assertThat(count(f)).isEqualTo(2);
    }
}
