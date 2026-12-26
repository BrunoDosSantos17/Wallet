package com.brunoSantos.wallet_app.imports.service;

import com.brunoSantos.wallet_app.imports.dto.ImportErrorDetail;
import com.brunoSantos.wallet_app.imports.requests.ImportRow;
import com.brunoSantos.wallet_app.shared.exception.ImportException;
import com.brunoSantos.wallet_app.transaction.domain.TransactionCurrency;
import com.brunoSantos.wallet_app.transaction.domain.TransactionType;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ImportWorkbookParserTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void parses_reordered_movement_columns_and_distinguishes_ignored_invalid_and_blank_rows(boolean xlsx)
            throws IOException {
        var file = workbookFile(xlsx, sheet -> {
            writeRow(sheet, 0, "Produto", "Preço  unitário", "Movimentação", "Quantidade", "Data", "Entrada/Saída");
            var buy = writeRow(sheet, 1, "petr4 - Petrobras", "25,50", "Transferência - Liquidação",
                    "1.234,56", "29/02/2024", "Crédito");
            var sell = writeRow(sheet, 2, "VALE3", "10", "Transferência - Liquidação",
                    "2", "01/03/2024", "Débito");
            var brl = sheet.getWorkbook().createCellStyle();
            brl.setDataFormat(sheet.getWorkbook().createDataFormat().getFormat("\"R$\" #,##0.00"));
            buy.getCell(1).setCellStyle(brl);
            sell.getCell(1).setCellStyle(brl);
            writeRow(sheet, 4, "   ");
            writeRow(sheet, 5, "", "", "Dividendo");
            writeRow(sheet, 6, "VALE3", "15", "Transferência - Liquidação", "1", "01/03/2024", "Débito");
        });

        var parsed = ImportWorkbookParser.parse(file);

        assertThat(parsed.totalRows()).isEqualTo(4);
        assertThat(parsed.rows()).containsExactly(
                new ImportRow(2, LocalDate.of(2024, 2, 29), "PETR4", new BigDecimal("1234.56"),
                        new BigDecimal("25.50"), TransactionType.BUY, TransactionCurrency.BRL),
                new ImportRow(3, LocalDate.of(2024, 3, 1), "VALE3", new BigDecimal("2"),
                        new BigDecimal("10"), TransactionType.SELL, TransactionCurrency.BRL));
        assertThat(parsed.ignoredRows()).containsExactly(new ImportErrorDetail(6, "Movimentação fora do escopo"));
        assertThat(parsed.errors()).containsExactly(new ImportErrorDetail(7, "Preço unitário sem formato de moeda BRL"));
    }

    @Test
    void rejects_duplicate_normalized_movement_header_before_reading_rows() throws IOException {
        var file = workbookFile(true, sheet -> {
            writeRow(sheet, 0, "Entrada/Saída", "Data", "Movimentação", "Produto", "Quantidade", "Preço unitário",
                    " PRECO  UNITARIO ");
            writeRow(sheet, 1, "Crédito");
        });

        assertThatThrownBy(() -> ImportWorkbookParser.parse(file))
                .isInstanceOf(ImportException.class)
                .hasMessage("Cabeçalho de Movimentação ausente ou duplicado: preco unitario");
    }

    @Test
    void keeps_legacy_ticker_spelling_and_unknown_currency_and_reports_invalid_calendar_date() throws IOException {
        var file = workbookFile(true, sheet -> {
            writeRow(sheet, 0, "Data", "Tipo", "", "", "", "Ticker", "Quantidade", "Preço");
            writeRow(sheet, 1, "29/02/2024", "compra", "", "", "", " petr4 ", "1", "38.12");
            writeRow(sheet, 2, "29/02/2023", "Venda", "", "", "", "PETR4", "1", "40");
        });

        var parsed = ImportWorkbookParser.parse(file);

        assertThat(parsed.totalRows()).isEqualTo(2);
        assertThat(parsed.rows()).containsExactly(new ImportRow(2, LocalDate.of(2024, 2, 29), "petr4",
                BigDecimal.ONE, new BigDecimal("38.12"), TransactionType.BUY, null));
        assertThat(parsed.ignoredRows()).isEmpty();
        assertThat(parsed.errors()).containsExactly(new ImportErrorDetail(3, "Data inválida. Use o formato dd/MM/yyyy"));
    }

    private MockMultipartFile workbookFile(boolean xlsx, Consumer<Sheet> populate) throws IOException {
        try (Workbook workbook = xlsx ? new XSSFWorkbook() : new HSSFWorkbook();
             var output = new ByteArrayOutputStream()) {
            populate.accept(workbook.createSheet());
            workbook.write(output);
            return new MockMultipartFile("file", xlsx ? "sample.xlsx" : "sample.xls",
                    "application/octet-stream", output.toByteArray());
        }
    }

    private Row writeRow(Sheet sheet, int index, String... values) {
        Row row = sheet.createRow(index);
        for (int column = 0; column < values.length; column++) {
            row.createCell(column).setCellValue(values[column]);
        }
        return row;
    }
}
