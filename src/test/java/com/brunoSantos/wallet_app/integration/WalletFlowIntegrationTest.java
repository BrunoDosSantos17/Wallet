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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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
            jdbc.update("delete from asset where ticker in (?, ?)", tickerA, tickerB);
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
        assertThat(failure.getResponseBodyAs(ErrorResponse.class).message())
                .startsWith("Saldo insuficiente. Você possui 2").contains("e tentou vender 3");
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
    void portfolio_and_conversion_preview_use_the_controlled_usd_quote() {
        record Preview(String rate) {}
        var quote = api.get().uri("/currencies/USD-BRL").retrieve().body(AwesomeApiQuote.class);
        assertThat(quote.bid()).isEqualByComparingTo("5.00");
        assertThat(api.get().uri("/transactions/exchange-rate").retrieve().body(Preview.class))
                .isEqualTo(new Preview("5.00"));
    }

    private WalletResponse create(String label) {
        String name = "T4 " + label + " " + suffix;
        var wallet = api.post().uri("/wallet").body(Map.of("name", name)).retrieve().body(WalletResponse.class);
        created.add(wallet.id());
        assertThat(wallet.name()).isEqualTo(name);
        assertThat(wallet.assetPositions()).isEmpty();
        return wallet;
    }

    private TransactionResponse trade(WalletResponse wallet, String ticker, String type, int quantity, int price) {
        return api.post().uri("/transactions").body(Map.of(
                "walletId", wallet.id(), "ticker", ticker, "type", type, "assetType", "stock",
                "currency", "BRL", "quantity", quantity, "price", price, "date", "02/01/2024"))
                .retrieve().body(TransactionResponse.class);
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
