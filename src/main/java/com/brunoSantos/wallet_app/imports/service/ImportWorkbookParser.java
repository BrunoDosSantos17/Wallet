package com.brunoSantos.wallet_app.imports.service;

import com.brunoSantos.wallet_app.imports.dto.ImportErrorDetail;
import com.brunoSantos.wallet_app.imports.requests.ImportColumns;
import com.brunoSantos.wallet_app.imports.requests.ImportRow;
import com.brunoSantos.wallet_app.shared.exception.ImportException;
import com.brunoSantos.wallet_app.transaction.domain.TransactionCurrency;
import com.brunoSantos.wallet_app.transaction.domain.TransactionType;
import org.apache.poi.ss.usermodel.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.*;
import java.util.regex.Pattern;

final class ImportWorkbookParser {
    static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("dd/MM/uuuu")
            .withResolverStyle(ResolverStyle.STRICT);
    private static final Pattern LISTED_PRODUCT = Pattern.compile("^([A-Z]{4}[0-9]+)(?:\\s+-\\s+.+)?$");
    private static final String SETTLEMENT = "transferencia - liquidacao";
    private static final int DATA_INDEX = 0;
    private static final int TYPE_INDEX = 1;
    private static final int TICKER_INDEX = 5;
    private static final int QUANTITY_INDEX = 6;
    private static final int PRICE_INDEX = 7;

    private ImportWorkbookParser() {}

    static ParsedWorkbook parse(MultipartFile file) throws IOException {
        List<ImportRow> rows = new ArrayList<>();
        List<ImportErrorDetail> errors = new ArrayList<>();
        List<ImportErrorDetail> ignoredRows = new ArrayList<>();
        int totalRows = 0;

        var path = ImportWorkbookValidator.prepare(file);
        try (Workbook workbook = openWorkbook(path.toFile())) {
            ImportWorkbookValidator.validateWorkbook(workbook);
            Sheet sheet = workbook.getSheetAt(0);
            ImportColumns columns = resolveColumns(sheet.getRow(0));

            for (int rowIndex = 1; rowIndex <= sheet.getLastRowNum(); rowIndex++) {
                Row row = sheet.getRow(rowIndex);
                if (isRowEmpty(row)) {
                    continue;
                }

                totalRows++;
                int rowNumber = rowIndex + 1;
                try {
                    rejectFormulas(row);
                    ImportRow importRow = columns.isMovement()
                            ? extractMovement(rowNumber, row, columns, ignoredRows)
                            : extractLegacyRow(rowNumber, row, columns);
                    if (importRow != null) {
                        rows.add(importRow);
                    }
                } catch (ImportException e) {
                    errors.add(new ImportErrorDetail(rowNumber, e.getMessage()));
                } catch (RuntimeException e) {
                    errors.add(new ImportErrorDetail(rowNumber, "Não foi possível ler os dados da linha."));
                }
            }
        } finally {
            Files.deleteIfExists(path);
        }
        if (totalRows == 0) throw new ImportException("Planilha sem operações");
        return new ParsedWorkbook(totalRows, rows, errors, ignoredRows);
    }

    record ParsedWorkbook(int totalRows, List<ImportRow> rows, List<ImportErrorDetail> errors,
                          List<ImportErrorDetail> ignoredRows) {}

    private static Workbook openWorkbook(File file) {
        try {
            return WorkbookFactory.create(file, null, true);
        } catch (Exception ex) {
            throw new ImportException("Arquivo XLS/XLSX inválido ou corrompido");
        }
    }

    private static ImportColumns resolveColumns(Row header) {
        if (header == null) throw new ImportException("Cabeçalho obrigatório");
        rejectFormulas(header);
        Map<String, Integer> columns = new HashMap<>();
        for (Cell cell : header) {
            columns.merge(normalizeLabel(getCellStringValue(cell)), cell.getColumnIndex(), (first, second) -> -1);
        }
        if (columns.containsKey("entrada/saida") || columns.containsKey("movimentacao")) {
            return new ImportColumns(requiredColumn(columns, "entrada/saida"), requiredColumn(columns, "data"),
                    requiredColumn(columns, "movimentacao"), requiredColumn(columns, "produto"),
                    requiredColumn(columns, "quantidade"), requiredColumn(columns, "preco unitario"));
        }
        validateHeaderCell(header, DATA_INDEX, Set.of("data", "data do negocio"));
        validateHeaderCell(header, TYPE_INDEX, Set.of("tipo", "tipo de movimentacao"));
        validateHeaderCell(header, TICKER_INDEX, Set.of("ticker", "codigo de negociacao"));
        validateHeaderCell(header, QUANTITY_INDEX, Set.of("quantidade"));
        validateHeaderCell(header, PRICE_INDEX, Set.of("preco"));
        return new ImportColumns(-1, DATA_INDEX, TYPE_INDEX, TICKER_INDEX, QUANTITY_INDEX, PRICE_INDEX);
    }

    private static int requiredColumn(Map<String, Integer> columns, String label) {
        Integer column = columns.get(label);
        if (column == null || column < 0) {
            throw new ImportException("Cabeçalho de Movimentação ausente ou duplicado: " + label);
        }
        return column;
    }

    private static void validateHeaderCell(Row row, int index, Set<String> accepted) {
        String label = normalizeLabel(getCellStringValue(row.getCell(index)));
        if (!accepted.contains(label)) throw new ImportException("Cabeçalho inválido na coluna " + (index + 1));
    }

    private static String normalizeLabel(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private static void rejectFormulas(Row row) {
        for (var cell : row) {
            if (cell.getCellType() == CellType.FORMULA) {
                throw new ImportException("Fórmulas não são permitidas");
            }
        }
    }

    private static boolean isRowEmpty(Row row) {
        if (row == null) {
            return true;
        }
        for (int c = row.getFirstCellNum(); c < row.getLastCellNum(); c++) {
            Cell cell = row.getCell(c);
            if (cell != null && cell.getCellType() != CellType.BLANK
                    && (cell.getCellType() != CellType.STRING || !cell.getStringCellValue().isBlank())) {
                return false;
            }
        }
        return true;
    }

    private static ImportRow extractLegacyRow(int rowNumber, Row row, ImportColumns columns) {
        String ticker = getCellStringValue(row.getCell(columns.product()));
        BigDecimal quantity = getCellNumericValue(row.getCell(columns.quantity()));
        BigDecimal price = getCellNumericValue(row.getCell(columns.price()));
        validateNotEmpty(ticker, "Ticker não pode ser vazio");
        LocalDate date = readDate(row.getCell(columns.date()));
        TransactionType type = mapTransactionType(getCellStringValue(row.getCell(columns.type())));
        return new ImportRow(rowNumber, date, ticker, quantity, price, type, null);
    }

    private static ImportRow extractMovement(int rowNumber, Row row, ImportColumns columns,
                                             List<ImportErrorDetail> ignoredRows) {
        String movement = getCellStringValue(row.getCell(columns.type()));
        if (!SETTLEMENT.equals(normalizeLabel(movement))) {
            ignoredRows.add(new ImportErrorDetail(rowNumber, "Movimentação fora do escopo"));
            return null;
        }
        String product = getCellStringValue(row.getCell(columns.product()));
        var ticker = LISTED_PRODUCT.matcher(product.toUpperCase(Locale.ROOT));
        if (!ticker.matches()) {
            throw new ImportException("Ticker de bolsa não identificado em Produto");
        }
        TransactionType type = switch (normalizeLabel(getCellStringValue(row.getCell(columns.direction())))) {
            case "credito" -> TransactionType.BUY;
            case "debito" -> TransactionType.SELL;
            default -> throw new ImportException("Entrada/Saída inválida");
        };
        LocalDate date = readDate(row.getCell(columns.date()));
        BigDecimal quantity = getCellNumericValue(row.getCell(columns.quantity()));
        Cell priceCell = row.getCell(columns.price());
        BigDecimal price = getCellNumericValue(priceCell);
        String format = priceCell.getCellStyle().getDataFormatString();
        if (format == null || !format.contains("R$")) {
            throw new ImportException("Preço unitário sem formato de moeda BRL");
        }
        return new ImportRow(rowNumber, date, ticker.group(1), quantity, price, type, TransactionCurrency.BRL);
    }

    private static LocalDate readDate(Cell cell) {
        return parseDate(getCellStringValue(cell), cell);
    }

    static TransactionType mapTransactionType(String tipo) {
        if ("Compra".equalsIgnoreCase(tipo)) {
            return TransactionType.BUY;
        } else if ("Venda".equalsIgnoreCase(tipo)) {
            return TransactionType.SELL;
        }
        throw new ImportException("Tipo de movimentação inválido: use Compra ou Venda");
    }

    static LocalDate parseDate(String dateStr, Cell cell) {
        if (cell != null && cell.getCellType() == CellType.NUMERIC
                && DateUtil.isCellDateFormatted(cell)) {
            return cell.getLocalDateTimeCellValue().toLocalDate();
        }

        validateNotEmpty(dateStr, "Data não pode ser vazia");
        try {
            return LocalDate.parse(dateStr.trim(), DATE_FORMATTER);
        } catch (DateTimeParseException e) {
            throw new ImportException("Data inválida. Use o formato dd/MM/yyyy");
        }
    }

    static String getCellStringValue(Cell cell) {
        if (cell == null) {
            return "";
        }
        return switch (cell.getCellType()) {
            case STRING -> cell.getStringCellValue().trim();
            case NUMERIC -> {
                if (DateUtil.isCellDateFormatted(cell)) {
                    yield cell.getLocalDateTimeCellValue().toLocalDate().format(DATE_FORMATTER);
                }
                yield BigDecimal.valueOf(cell.getNumericCellValue()).toPlainString();
            }
            case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
            case FORMULA -> throw new ImportException("Fórmulas não são permitidas");
            default -> "";
        };
    }

    static BigDecimal getCellNumericValue(Cell cell) {
        if (cell == null) {
            throw new ImportException("Valor numérico não pode ser vazio");
        }
        if (cell.getCellType() == CellType.NUMERIC) {
            return BigDecimal.valueOf(cell.getNumericCellValue());
        }
        String raw = getCellStringValue(cell);
        if (raw.isEmpty()) {
            throw new ImportException("Valor numérico não pode ser vazio");
        }
        try {
            if (raw.contains(",") && raw.contains(".")) {
                if (!raw.matches("[+-]?\\d{1,3}(?:\\.\\d{3})+,\\d+")) throw new NumberFormatException();
                raw = raw.replace(".", "");
            }
            return new BigDecimal(raw.replace(",", "."));
        } catch (NumberFormatException e) {
            throw new ImportException("Valor numérico inválido");
        }
    }

    static void validateNotEmpty(String value, String message) {
        if (value == null || value.trim().isEmpty()) {
            throw new ImportException(message);
        }
    }
}
