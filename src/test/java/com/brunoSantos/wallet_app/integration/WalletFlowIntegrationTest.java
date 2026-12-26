package com.brunoSantos.wallet_app.integration;

import com.brunoSantos.wallet_app.imports.dto.ImportResponse;
import com.brunoSantos.wallet_app.integration.awesomeapi.dto.AwesomeApiQuote;
import com.brunoSantos.wallet_app.shared.dto.ErrorResponse;
import com.brunoSantos.wallet_app.transaction.domain.TransactionCurrency;
import com.brunoSantos.wallet_app.transaction.domain.TransactionType;
import com.brunoSantos.wallet_app.transaction.dto.TransactionResponse;
import com.brunoSantos.wallet_app.wallet.dto.WalletBasicInfoResponse;
import com.brunoSantos.wallet_app.wallet.dto.WalletResponse;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(WalletFlowServer.class)
@EnabledIfEnvironmentVariable(named = "C3_TEST_DB_URL", matches = "jdbc:postgresql:.*")
@EnabledIfEnvironmentVariable(named = "DB_PASSWORD", matches = ".+")
@DirtiesContext
class WalletFlowIntegrationTest {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        WalletFlowServer.properties(0).forEach((name, value) -> registry.add(name, () -> value));
    }

    @Autowired JdbcTemplate jdbc;
    private RestClient api;
    private final List<Long> created = new ArrayList<>();
    private final String suffix = Long.toUnsignedString(UUID.randomUUID().getLeastSignificantBits());
    private final String tickerA = "ALFA" + suffix;
    private final String tickerB = "BETA" + suffix;
    private final String maxTicker = "T".repeat(255 - suffix.length()) + suffix;

    @BeforeEach
    void connect(@LocalServerPort int port) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(60));
        api = RestClient.builder().baseUrl("http://127.0.0.1:" + port).requestFactory(factory).build();
    }

    @AfterEach
    void cleanup() {
        for (Long id : created) {
            api.delete().uri("/wallet/{id}", id).retrieve().toBodilessEntity();
        }
        if (!created.isEmpty()) {
            // V5 removes dependent positions and history, not the synthetic assets.
            jdbc.update("delete from asset where ticker in (?, ?, ?)", tickerA, tickerB, maxTicker);
        }
    }

    @Test
    void manual_and_imported_trades_commit_individually_without_changing_another_wallet() throws IOException {
        assertThat(jdbc.queryForObject("select count(*) from asset where ticker in (?, ?)",
                Integer.class, tickerA, tickerB)).isZero();
        var a = create("A");
        var b = create("B");
        assertThat(a.id()).isNotEqualTo(b.id());

        // Separate tickers: market quotes (including lastPriceUpdate) are shared across wallets.
        var otherBuy = trade(b, tickerB, "BUY", 3, 8);
        var other = read(b);
        assertBalance(other, tickerB, 3, 8, 24, 75);
        assertThat(other.history.content).singleElement().satisfies(row -> {
            assertThat(row.id()).isEqualTo(otherBuy.id());
            assertThat(row.quantity()).isEqualByComparingTo("3");
            assertThat(row.price()).isEqualByComparingTo("8");
        });
        var empty = read(a);
        assertThat(empty.history.content).isEmpty();
        assertThat(empty.wallet.assetPositions()).isEmpty();
        assertThat(empty.summary.patrimonioTotal()).isZero();

        var buy = trade(a, tickerA, "BUY", 2, 10);
        var before = read(a);
        assertBalance(before, tickerA, 2, 10, 20, 50);
        assertThat(before.history.content).singleElement().satisfies(row -> {
            assertThat(row.id()).isEqualTo(buy.id());
            assertThat(row.transactionDate()).isEqualTo(LocalDate.of(2024, 1, 2));
            assertThat(row.quantity()).isEqualByComparingTo("2");
            assertThat(row.price()).isEqualByComparingTo("10");
        });
        assertThat(read(b)).isEqualTo(other);

        var failure = assertThrows(HttpClientErrorException.Conflict.class, () -> trade(a, tickerA, "SELL", 3, 10));
        assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(failure.getResponseBodyAs(ErrorResponse.class))
                .isEqualTo(new ErrorResponse(409, "INSUFFICIENT_BALANCE", "Saldo insuficiente para a venda.", List.of()));
        assertThat(failure.getResponseBodyAsString()).doesNotContain("2", "3");
        assertThat(read(a)).isEqualTo(before);
        assertThat(read(b)).isEqualTo(other);

        var file = movements();
        var result = upload(a, file);
        assertThat(result.totalRows()).isEqualTo(2);
        assertThat(result.successCount()).isOne();
        assertThat(result.errorCount()).isOne();
        assertThat(result.duplicateCount()).isZero();
        assertThat(result.ignoredCount()).isZero();
        assertThat(result.errors()).singleElement().satisfies(error -> {
            assertThat(error.rowNumber()).isEqualTo(3);
            assertThat(error.message()).startsWith(tickerA + ": Saldo insuficiente. Você possui 4")
                    .contains("e tentou vender 5");
        });
        var after = read(a);
        assertBalance(after, tickerA, 4, 12, 48, 100);
        assertThat(after.history.content).hasSize(2);
        var imported = after.history.content.getFirst();
        assertThat(imported.transactionDate()).isEqualTo(LocalDate.of(2024, 1, 3));
        assertThat(imported.quantity()).isEqualByComparingTo("2");
        assertThat(imported.price()).isEqualByComparingTo("14");
        assertThat(after.history.content.getLast()).isEqualTo(before.history.content.getFirst());
        assertThat(read(b)).isEqualTo(other);

        var replay = upload(a, file);
        assertThat(replay.successCount()).isZero();
        assertThat(replay.duplicateCount()).isOne();
        assertThat(replay.errorCount()).isEqualTo(2);
        assertThat(read(a)).isEqualTo(after);
        assertThat(read(b)).isEqualTo(other);
    }

    @Test
    void generated_openapi_describes_real_routes_without_blanket_advice_responses() {
        JsonNode spec = api.get().uri("/v3/api-docs").retrieve().body(JsonNode.class);
        var paths = spec.path("paths");
        assertThat(paths.propertyNames()).contains("/wallet", "/wallet/all", "/wallet/{id}", "/wallet/{walletId}/transactions",
                        "/wallet/{walletId}/import", "/currencies/{pair}", "/transactions/exchange-rate")
                .doesNotContain("/wallets", "/transactions/{id}", "/assets");
        var wallet = paths.path("/wallet").path("post").path("responses");
        assertThat(wallet.propertyNames()).containsExactlyInAnyOrder("201", "400", "409", "415");
        assertThat(wallet.path("201").path("headers").has("Location")).isTrue();
        assertThat(wallet.path("201").toString()).contains("#/components/schemas/WalletResponse");
        assertThat(wallet.path("400").toString()).contains("#/components/schemas/ErrorResponse");
        assertThat(paths.path("/wallet").path("get").path("responses").propertyNames()).containsExactly("200");
        var trade = paths.path("/transactions").path("post").path("responses");
        assertThat(trade.propertyNames()).containsExactlyInAnyOrder("201", "400", "404", "409", "415", "502", "503", "504");
        assertThat(trade.path("201").toString()).contains("#/components/schemas/TransactionResponse").doesNotContain("Location");
        assertThat(trade.path("409").toString()).contains("CONVERSION_REQUIRED", "#/components/schemas/ConversionRequired");
        var schemas = spec.path("components").path("schemas");
        assertThat(schemas.path("ErrorResponse").path("properties").propertyNames())
                .containsExactlyInAnyOrder("status", "code", "message", "errors");
        assertThat(schemas.path("ConversionRequired").path("properties").propertyNames())
                .containsExactlyInAnyOrder("status", "code", "message", "errors", "operationKey", "positionVersion");
        var refresh = paths.path("/wallet/{id}/price-refresh").path("post").path("responses");
        assertThat(refresh.propertyNames()).containsExactlyInAnyOrder("200", "400", "404", "502", "504");
        for (String code : List.of("200", "502", "504")) {
            assertThat(refresh.path(code).toString()).contains("#/components/schemas/WalletPriceRefreshResponse");
        }
        var upload = paths.path("/wallet/{walletId}/import").path("post");
        var multipart = upload.path("requestBody").path("content").path("multipart/form-data").path("schema");
        assertThat(multipart.path("required").path(0).asString()).isEqualTo("file");
        assertThat(multipart.path("properties").path("file").path("format").asString()).isEqualTo("binary");
        assertThat(upload.path("responses").propertyNames()).containsExactlyInAnyOrder("200", "400", "404", "413", "415", "503");
        assertThat(upload.path("responses").path("200").toString()).contains("#/components/schemas/ImportResponse");
        assertThat(paths.path("/transactions").has("get")).isFalse();
        var history = paths.path("/wallet/{walletId}/transactions").path("get").path("responses");
        assertThat(history.propertyNames()).containsExactlyInAnyOrder("200", "400", "404");
        assertThat(history.path("200").toString()).contains("#/components/schemas/PagedModelTransactionResponse");
        var command = paths.path("/wallet/scheduler/asset-price/{acao}").path("post").path("responses");
        assertThat(command.propertyNames()).containsExactlyInAnyOrder("200", "400");
        assertThat(command.path("200").path("content").path("text/plain").path("schema").path("type").asString())
                .isEqualTo("string");
        var quote = paths.path("/currencies/{pair}").path("get").path("responses");
        assertThat(quote.propertyNames()).containsExactlyInAnyOrder("200", "400", "404", "502", "503", "504");
        assertThat(quote.path("200").toString()).contains("#/components/schemas/AwesomeApiQuote");
    }

    @Test
    void generated_response_schemas_accept_explicit_nulls_without_relaxing_input_enums() {
        var spec = api.get().uri("/v3/api-docs").retrieve().body(JsonNode.class);
        assertThat(spec.path("openapi").asString()).startsWith("3.1.");
        var schemas = spec.path("components").path("schemas");
        var position = schemas.path("AssetPositionResponse").path("properties");
        var trade = schemas.path("TransactionResponse").path("properties");
        var quote = schemas.path("AwesomeApiQuote").path("properties");
        assertNullable(position, "number", "currentPrice", "marketValue");
        assertNullable(position, "string", "assetName", "assetType", "lastPriceUpdate", "quoteCurrency", "currency");
        assertNullable(trade, "number", "originalPrice");
        assertNullable(trade, "string", "nameAsset", "transactionDate", "exchangeRate", "currency", "originalCurrency");
        assertNullable(quote, "number", "high", "low", "varBid", "pctChange", "ask");
        assertNullable(quote, "string", "name", "timestamp", "create_date");
        assertThat(quote.path("bid").path("type").asString()).isEqualTo("number");
        assertThat(trade.path("date").path("format").asString()).isEqualTo("date");
        assertThat(nonNullBranch(trade.path("transactionDate")).path("format").asString()).isEqualTo("date");
        var request = schemas.path("CreateTransactionRequest").path("properties");
        assertThat(request.path("currency").path("type").asString()).isEqualTo("string");
        assertThat(request.path("currency").path("enum").toString()).isEqualTo("[\"BRL\",\"USD\"]");
        for (var field : List.of(position.path("currency"), trade.path("currency"), trade.path("originalCurrency"))) {
            assertThat(nonNullBranch(field).path("enum")).isEqualTo(request.path("currency").path("enum"));
        }
        assertThat(nonNullBranch(position.path("assetType")).path("enum").toString()).contains("\"STOCK\"", "\"FII\"");
    }

    private void assertNullable(JsonNode properties, String type, String... fields) {
        for (String field : fields) {
            assertThat(properties.has(field)).as("Expected response property %s", field).isTrue();
            var schema = properties.path(field);
            assertThat(schema.propertyNames()).as(field).containsExactly("anyOf");
            assertThat(schema.path("anyOf").values()).as(field)
                    .extracting(branch -> branch.path("type").asString()).containsExactlyInAnyOrder(type, "null");
        }
    }

    private JsonNode nonNullBranch(JsonNode schema) {
        return schema.path("anyOf").valueStream()
                .filter(branch -> !"null".equals(branch.path("type").asString())).findFirst().orElseThrow();
    }

    @Test
    void documented_local_timestamp_matches_wallet_json_with_and_without_a_quote() {
        var spec = api.get().uri("/v3/api-docs").retrieve().body(JsonNode.class);
        var schema = spec.at("/components/schemas/AssetPositionResponse/properties/lastPriceUpdate");
        var local = nonNullBranch(schema);
        assertThat(local.has("format")).isFalse();
        assertThat(local.path("description").asString()).contains("local", "sem fuso");
        var pattern = Pattern.compile(local.path("pattern").asString());
        assertThat(local.path("example").asString()).matches(pattern);
        String seconds = "2026-11-14T10:15:00";
        assertThat(seconds + ".123456789").matches(pattern);
        for (String suffix : List.of("Z", "-03:00", ".123Z", ".1234567890")) {
            assertThat(pattern.matcher(seconds + suffix).find()).as(suffix).isFalse();
        }

        var wallet = create("Local");
        trade(wallet, tickerA, "BUY", 1, 10);
        for (String timestamp : List.of(seconds, seconds + ".123456")) {
            jdbc.update("update asset set last_update = ?::timestamp where ticker = ?", timestamp, tickerA);
            var position = api.get().uri("/wallet/{id}", wallet.id()).retrieve().body(JsonNode.class)
                    .at("/assetPositions/0");
            assertThat(position.path("currentPrice").decimalValue()).isEqualByComparingTo("25");
            assertThat(position.path("lastPriceUpdate").asString()).isEqualTo(timestamp).matches(pattern);
            System.out.printf("lastPriceUpdate: {\"schema\":%s,\"position\":%s}%n", schema, position);
        }
        jdbc.update("update asset set current_price = null, quote_currency = null where ticker = ?", tickerA);
        var unquoted = api.get().uri("/wallet/{id}", wallet.id()).retrieve().body(JsonNode.class)
                .at("/assetPositions/0");
        assertThat(unquoted.path("currentPrice").isNull()).isTrue();
        assertThat(unquoted.path("lastPriceUpdate").isNull()).isTrue();
        assertThat(schema.path("anyOf").values()).anyMatch(branch -> "null".equals(branch.path("type").asString()));
        System.out.printf("lastPriceUpdate: {\"schema\":%s,\"position\":%s}%n", schema, unquoted);
    }

    @Test
    void generated_constraints_match_http_validation_and_preserve_state_on_rejection() {
        var spec = api.get().uri("/v3/api-docs").retrieve().body(JsonNode.class);
        var schemas = spec.path("components").path("schemas");
        var create = schemas.path("CreateWalletRequest").path("properties");
        var update = schemas.path("UpdateWalletRequest").path("properties");
        var transaction = schemas.path("CreateTransactionRequest").path("properties");
        var key = schemas.path("ConversionRequest").path("properties").path("operationKey");
        var pathTicker = spec.path("paths").path("/teste/assets/{ticker}/update-price")
                .path("post").path("parameters").path(0).path("schema");
        for (var field : List.of(create.path("name"), update.path("name"), transaction.path("ticker"))) {
            assertThat(field.path("maxLength").asInt()).isEqualTo(255);
        }
        for (var field : List.of(create.path("name"), update.path("name"), transaction.path("ticker"),
                transaction.path("assetType"), key, pathTicker)) {
            assertThat(field.path("minLength").asInt(-1)).as(field.toString()).isOne();
            var pattern = Pattern.compile(field.path("pattern").asString());
            assertThat(pattern.matcher(" \t\n\u2003").find()).isFalse();
            assertThat(pattern.matcher(" A ").find()).isTrue();
        }
        for (var field : List.of(update.path("id"), transaction.path("walletId"), transaction.path("quantity"),
                transaction.path("price"))) {
            assertThat(field.path("exclusiveMinimum").isNumber()).as(field.toString()).isTrue();
            assertThat(field.path("exclusiveMinimum").decimalValue()).isZero();
        }
        assertThat(transaction.path("price").path("maximum").asInt()).isEqualTo(1_000_000);

        var wallet = createNamed("W".repeat(255 - suffix.length()) + suffix);
        var before = read(wallet);
        for (String invalid : List.of("", " \t\n\u2003", "X".repeat(256))) {
            assertInvalid("name", () -> api.post().uri("/wallet").body(Map.of("name", invalid))
                    .retrieve().toBodilessEntity());
            assertInvalid("name", () -> api.put().uri("/wallet").body(Map.of("id", wallet.id(), "name", invalid))
                    .retrieve().toBodilessEntity());
            assertInvalid("ticker", () -> trade(wallet, invalid, "BUY", 1, 1));
        }
        assertInvalid("id", () -> api.put().uri("/wallet").body(Map.of("id", 0, "name", "A"))
                .retrieve().toBodilessEntity());
        var request = new HashMap<String, Object>(Map.of("walletId", 0, "ticker", tickerA, "type", "BUY",
                "assetType", "stock", "currency", "BRL", "quantity", 1, "price", 1, "date", "02/01/2024"));
        Executable submit = () -> api.post().uri("/transactions").body(request).retrieve().toBodilessEntity();
        assertInvalid("walletId", submit);
        request.put("walletId", wallet.id());
        request.put("assetType", " ");
        assertInvalid("assetType", submit);
        request.put("assetType", "stock");
        request.put("conversion", Map.of("mode", "CURRENT", "positionVersion", 0, "operationKey", " "));
        assertInvalid("conversion.operationKey", submit);
        assertInvalid("quantity", () -> trade(wallet, tickerA, "BUY", 0, 1));
        assertInvalid("price", () -> trade(wallet, tickerA, "BUY", 1, 0));
        assertThat(read(wallet)).isEqualTo(before);

        var renamed = api.put().uri("/wallet").body(Map.of("id", wallet.id(), "name", "A"))
                .retrieve().body(WalletResponse.class);
        assertThat(renamed.name()).isEqualTo("A");
        trade(renamed, maxTicker, "BUY", 1, 1);
        assertBalance(read(renamed), maxTicker, 1, 1, 1, 25);
    }

    private void assertInvalid(String field, Executable request) {
        var invalid = assertThrows(HttpClientErrorException.BadRequest.class, request);
        var error = invalid.getResponseBodyAs(ErrorResponse.class);
        assertThat(error.code()).isEqualTo("VALIDATION_ERROR");
        assertThat(error.errors()).extracting(ErrorResponse.FieldError::field).containsExactly(field);
    }

    @Test
    void duplicate_missing_and_invalid_wallet_requests_have_safe_http_errors() {
        var wallet = create("R1");
        var duplicate = assertThrows(HttpClientErrorException.Conflict.class,
                () -> api.post().uri("/wallet").body(Map.of("name", wallet.name())).retrieve().toBodilessEntity());
        assertThat(duplicate.getResponseBodyAs(ErrorResponse.class).code()).isEqualTo("WALLET_EXISTS");
        var missing = assertThrows(HttpClientErrorException.NotFound.class,
                () -> api.get().uri("/wallet/infoBasica/{id}", Long.MAX_VALUE).retrieve().toBodilessEntity());
        assertThat(missing.getResponseBodyAs(ErrorResponse.class).status()).isEqualTo(404);
        var invalid = assertThrows(HttpClientErrorException.BadRequest.class,
                () -> api.put().uri("/wallet").body(Map.of("name", " ")).retrieve().toBodilessEntity());
        assertThat(invalid.getResponseBodyAs(ErrorResponse.class).errors())
                .extracting(ErrorResponse.FieldError::field).containsExactlyInAnyOrder("id", "name");
        assertThat(read(wallet).wallet().name()).isEqualTo(wallet.name());
    }

    @Test
    void numeric_ordinals_and_fractional_ids_are_rejected_before_selecting_a_wallet_or_trade() {
        var wallet = create("Binding");
        var invalidId = assertThrows(HttpClientErrorException.BadRequest.class, () ->
                api.put().uri("/wallet").body(Map.of("name", "Outro nome", "id", wallet.id() + 0.5))
                        .retrieve().toBodilessEntity());
        assertThat(invalidId.getResponseBodyAs(ErrorResponse.class).errors())
                .extracting(ErrorResponse.FieldError::field).containsExactly("id");

        var invalidFields = Map.of(
                "walletId", Map.of("walletId", wallet.id() + 0.5),
                "type", Map.of("type", 0),
                "currency", Map.of("currency", 1),
                "conversion.mode", Map.of("conversion", Map.of("mode", 0)),
                "conversion.positionVersion", Map.of("conversion", Map.of("positionVersion", 1.5)));
        invalidFields.forEach((field, data) -> {
            var invalid = assertThrows(HttpClientErrorException.BadRequest.class, () ->
                    api.post().uri("/transactions").body(data).retrieve().toBodilessEntity());
            var error = invalid.getResponseBodyAs(ErrorResponse.class);
            assertThat(error.code()).as(field).isEqualTo("INVALID_JSON");
            assertThat(error.errors()).extracting(ErrorResponse.FieldError::field).containsExactly(field);
        });
        var unchanged = read(wallet);
        assertThat(unchanged.history.content).isEmpty();
        assertThat(unchanged.wallet).isEqualTo(wallet);
    }

    @Test
    void portfolio_and_conversion_preview_use_the_controlled_usd_quote() {
        record Preview(String rate) {}
        var quote = api.get().uri("/currencies/USD-BRL").retrieve().body(AwesomeApiQuote.class);
        assertThat(quote.bid()).isEqualByComparingTo("5.00");
        assertThat(api.get().uri("/transactions/exchange-rate").retrieve().body(Preview.class))
                .isEqualTo(new Preview("5.00"));
    }

    private WalletResponse create(String label) {
        return createNamed("T4 " + label + " " + suffix);
    }

    private WalletResponse createNamed(String name) {
        var response = api.post().uri("/wallet").body(Map.of("name", name)).retrieve().toEntity(WalletResponse.class);
        var wallet = response.getBody();
        created.add(wallet.id());
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getHeaders().getLocation()).hasToString("/wallet/" + wallet.id());
        assertThat(wallet.name()).isEqualTo(name);
        assertThat(wallet.assetPositions()).isEmpty();
        return wallet;
    }

    private TransactionResponse trade(WalletResponse wallet, String ticker, String type, int quantity, int price) {
        var response = api.post().uri("/transactions").body(Map.of(
                "walletId", wallet.id(), "ticker", ticker, "type", type, "assetType", "stock",
                "currency", "BRL", "quantity", quantity, "price", price, "date", "02/01/2024"))
                .retrieve().toEntity(TransactionResponse.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getHeaders().getLocation()).isNull();
        return response.getBody();
    }

    private record Page(int number, int size, long totalElements, int totalPages) {}
    private record History(List<TransactionResponse> content, Page page) {}
    private record State(WalletResponse wallet, WalletBasicInfoResponse summary, History history) {}

    private State read(WalletResponse expected) {
        long id = expected.id();
        var wallet = api.get().uri("/wallet/{id}", id).retrieve().body(WalletResponse.class);
        var summary = api.get().uri("/wallet/infoBasica/{id}", id).retrieve().body(WalletBasicInfoResponse.class);
        var history = api.get().uri("/wallet/{id}/transactions", id).retrieve().body(History.class);
        assertThat(wallet.id()).isEqualTo(id);
        assertThat(wallet.name()).isEqualTo(expected.name());
        assertThat(history.page).isEqualTo(new Page(0, 20, history.content.size(), history.content.isEmpty() ? 0 : 1));

        // Independent connection after the HTTP response, with no wrapping test transaction.
        var ids = jdbc.queryForList("""
                select id from "transaction" where wallet_id = ? order by data_transaction desc, id desc
                """, Long.class, id);
        assertThat(history.content).extracting(TransactionResponse::id).containsExactlyElementsOf(ids);
        assertThat(jdbc.queryForObject("select count(*) from asset_position where wallet_id = ?", Integer.class, id))
                .isEqualTo(wallet.assetPositions().size());
        for (var position : wallet.assetPositions()) {
            assertThat(jdbc.queryForObject("""
                    select count(*) from asset_position where wallet_id = ? and asset_ticker = ?
                    and quantity = ? and average_price = ? and currency = ?
                    """, Integer.class, id, position.ticker(), position.quantity(), position.averagePrice(),
                    position.currency().name())).isOne();
        }
        return new State(wallet, summary, history);
    }

    private void assertBalance(State state, String ticker, int quantity, int average, int cost, int market) {
        assertThat(state.wallet.assetPositions()).singleElement().satisfies(position -> {
            assertThat(position.ticker()).isEqualTo(ticker);
            assertThat(position.quantity()).isEqualByComparingTo(Integer.toString(quantity));
            assertThat(position.averagePrice()).isEqualByComparingTo(Integer.toString(average));
            assertThat(position.totalCost()).isEqualByComparingTo(Integer.toString(cost));
            assertThat(position.currency()).isEqualTo(TransactionCurrency.BRL);
            assertThat(position.currentPrice()).isEqualByComparingTo("25");
            assertThat(position.quoteCurrency()).isEqualTo("BRL");
            assertThat(position.lastPriceUpdate()).isNotNull();
            assertThat(position.marketValue()).isEqualByComparingTo(Integer.toString(market));
        });
        assertThat(state.summary.patrimonioTotal()).isEqualByComparingTo(Integer.toString(market));
        assertThat(state.summary.ativosCarteira()).isOne();
        assertThat(state.summary.avisos()).isEmpty();
        assertThat(state.summary.distribuicao()).singleElement().satisfies(stock -> {
            assertThat(stock.nomeAtivo()).isEqualTo("STOCK");
            assertThat(stock.quantidade()).isEqualTo(Integer.toString(quantity));
            assertThat(stock.valor()).isEqualTo(Integer.toString(market));
        });
        assertThat(state.history.content).allSatisfy(row -> {
            assertThat(row.nameWallet()).isEqualTo(state.wallet.name());
            assertThat(row.ticker()).isEqualTo(ticker);
            assertThat(row.type()).isEqualTo(TransactionType.BUY);
            assertThat(row.currency()).isEqualTo(TransactionCurrency.BRL);
        });
    }

    private ImportResponse upload(WalletResponse wallet, byte[] bytes) {
        var multipart = new LinkedMultiValueMap<String, Object>();
        multipart.add("file", new ByteArrayResource(bytes) {
            @Override public String getFilename() { return "movimentos.xlsx"; }
        });
        var response = api.post().uri("/wallet/{id}/import", wallet.id())
                .contentType(MediaType.MULTIPART_FORM_DATA).body(multipart).retrieve().toEntity(ImportResponse.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }

    private byte[] movements() throws IOException {
        try (var workbook = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet("Movimentação");
            var header = sheet.createRow(0);
            String[] columns = {"Entrada/Saída", "Data", "Movimentação", "Produto", "Quantidade", "Preço unitário"};
            for (int i = 0; i < columns.length; i++) header.createCell(i).setCellValue(columns[i]);
            var brl = workbook.createCellStyle();
            brl.setDataFormat(workbook.createDataFormat().getFormat("\"R$\" #,##0.00"));
            for (int i = 1; i <= 2; i++) {
                var row = sheet.createRow(i);
                row.createCell(0).setCellValue(i == 1 ? "Crédito" : "Débito");
                row.createCell(1).setCellValue(i == 1 ? "03/01/2024" : "04/01/2024");
                row.createCell(2).setCellValue("Transferência - Liquidação");
                row.createCell(3).setCellValue(tickerA);
                row.createCell(4).setCellValue(i == 1 ? 2 : 5);
                var price = row.createCell(5);
                price.setCellValue(14);
                price.setCellStyle(brl);
            }
            workbook.write(out);
            return out.toByteArray();
        }
    }
}
