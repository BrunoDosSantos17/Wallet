package com.brunoSantos.wallet_app.imports.service;

import com.brunoSantos.wallet_app.imports.dto.ImportErrorDetail;
import com.brunoSantos.wallet_app.imports.dto.ImportResponse;
import com.brunoSantos.wallet_app.transaction.domain.TransactionCurrency;
import com.brunoSantos.wallet_app.transaction.domain.TransactionType;
import com.brunoSantos.wallet_app.transaction.dto.CreateTransactionRequest;
import com.brunoSantos.wallet_app.transaction.service.TransactionService;
import com.brunoSantos.wallet_app.transaction.exception.DuplicateImportException;
import com.brunoSantos.wallet_app.shared.financial.FinancialPrecision;
import com.brunoSantos.wallet_app.asset.provider.AssetProvider;
import com.brunoSantos.wallet_app.asset.provider.AssetTickerResult;
import com.brunoSantos.wallet_app.wallet.exception.WalletNotFoundException;
import com.brunoSantos.wallet_app.wallet.repository.WalletRepository;
import com.brunoSantos.wallet_app.shared.exception.ImportException;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ss.usermodel.*;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class ImportService {

    private final WalletRepository walletRepository;
    private final TransactionService transactionService;
    private final AssetProvider assetProvider;
    private final Executor importExecutor;
    private final Semaphore uploadPermits = new Semaphore(2);

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("dd/MM/uuuu")
            .withResolverStyle(ResolverStyle.STRICT);
    private static final Pattern LISTED_PRODUCT = Pattern.compile("^([A-Z]{4}[0-9]+)(?:\\s+-\\s+.+)?$");
    private static final String SETTLEMENT = "transferencia - liquidacao";
    private static final int DATA_INDEX = 0;
    private static final int TYPE_INDEX = 1;
    private static final int TICKER_INDEX = 5;
    private static final int QUANTITY_INDEX = 6;
    private static final int PRICE_INDEX = 7;

    public ImportResponse importTransactions(Long walletId, MultipartFile file) throws IOException {
        if (!uploadPermits.tryAcquire()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Importações ocupadas; tente novamente");
        }
        try {
            return importWithinLimits(walletId, file);
        } finally {
            uploadPermits.release();
        }
    }

    private ImportResponse importWithinLimits(Long walletId, MultipartFile file) throws IOException {
        walletRepository.findById(walletId)
                .orElseThrow(WalletNotFoundException::new);

        List<ImportErrorDetail> errors = new ArrayList<>();
        List<ImportErrorDetail> ignoredRows = new ArrayList<>();
        Map<String, List<ImportRow>> rowsByTicker = new LinkedHashMap<>();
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

                try {
                    rejectFormulas(row);
                    int rowNumber = rowIndex + 1;
                    ImportRow importRow = columns.isMovement()
                            ? extractMovement(rowNumber, row, columns, ignoredRows)
                            : extractLegacyRow(rowNumber, row, columns);
                    if (importRow == null) {
                        continue;
                    }
                    String tickerKey = importRow.ticker().trim().toUpperCase(Locale.ROOT);
                    rowsByTicker.computeIfAbsent(tickerKey, ignored -> new ArrayList<>()).add(importRow);
                } catch (Exception e) {
                    errors.add(new ImportErrorDetail(rowIndex + 1, e.getMessage()));
                }
            }
        } finally {
            Files.deleteIfExists(path);
        }
        if (totalRows == 0) throw new ImportException("Planilha sem operações");

        List<CompletableFuture<GroupResult>> tasks = new ArrayList<>();
        for (var rows : rowsByTicker.values()) {
            try {
                tasks.add(CompletableFuture.supplyAsync(() -> importTickerRows(rows, walletId), importExecutor));
            } catch (RejectedExecutionException ex) {
                if (tasks.isEmpty()) {
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Executor de importação ocupado; tente novamente");
                }
                for (var row : rows) {
                    errors.add(new ImportErrorDetail(row.rowNumber(), "Executor ocupado; linha não processada"));
                }
            }
        }

        int successCount = 0;
        int duplicateCount = 0;
        for (CompletableFuture<GroupResult> task : tasks) {
            GroupResult result = task.join();
            successCount += result.successCount();
            duplicateCount += result.duplicateCount();
            errors.addAll(result.errors());
        }

        errors.sort(Comparator.comparingInt(ImportErrorDetail::rowNumber));
        return new ImportResponse(totalRows, successCount, errors.size(), errors,
                ignoredRows.size(), duplicateCount, ignoredRows);
    }

    private Workbook openWorkbook(java.io.File file) {
        try {
            return WorkbookFactory.create(file, null, true);
        } catch (Exception ex) {
            throw new ImportException("Arquivo XLS/XLSX inválido ou corrompido");
        }
    }

    private ImportColumns resolveColumns(Row header) {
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

    private int requiredColumn(Map<String, Integer> columns, String label) {
        Integer column = columns.get(label);
        if (column == null || column < 0) {
            throw new ImportException("Cabeçalho de Movimentação ausente ou duplicado: " + label);
        }
        return column;
    }

    private void validateHeaderCell(Row row, int index, Set<String> accepted) {
        String label = normalizeLabel(getCellStringValue(row.getCell(index)));
        if (!accepted.contains(label)) throw new ImportException("Cabeçalho inválido na coluna " + (index + 1));
    }

    private String normalizeLabel(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private void rejectFormulas(Row row) {
        for (var cell : row) {
            if (cell.getCellType() == CellType.FORMULA) {
                throw new ImportException("Fórmulas não são permitidas");
            }
        }
    }

    private boolean isRowEmpty(Row row) {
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

    private ImportRow extractLegacyRow(int rowNumber, Row row, ImportColumns columns) {
        String ticker = getCellStringValue(row.getCell(columns.product()));
        BigDecimal quantity = getCellNumericValue(row.getCell(columns.quantity()));
        BigDecimal price = getCellNumericValue(row.getCell(columns.price()));
        validateNotEmpty(ticker, "Ticker não pode ser vazio");
        LocalDate date = readDate(row.getCell(columns.date()));
        TransactionType type = mapTransactionType(getCellStringValue(row.getCell(columns.type())));
        return new ImportRow(rowNumber, date, ticker, quantity, price, type, null);
    }

    private ImportRow extractMovement(int rowNumber, Row row, ImportColumns columns,
                                      List<ImportErrorDetail> ignoredRows) {
        String movement = getCellStringValue(row.getCell(columns.type()));
        if (!SETTLEMENT.equals(normalizeLabel(movement))) {
            ignoredRows.add(new ImportErrorDetail(rowNumber, "Movimentação fora do escopo: " + movement));
            return null;
        }
        String product = getCellStringValue(row.getCell(columns.product()));
        var ticker = LISTED_PRODUCT.matcher(product.toUpperCase(Locale.ROOT));
        if (!ticker.matches()) {
            throw new ImportException("Ticker de bolsa não identificado em Produto: " + product);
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

    private LocalDate readDate(Cell cell) {
        return parseDate(getCellStringValue(cell), cell);
    }

    private GroupResult importTickerRows(List<ImportRow> rows, Long walletId) {
        rows.sort(Comparator.comparing(ImportRow::date).thenComparingInt(ImportRow::rowNumber));
        int successCount = 0;
        int duplicateCount = 0;
        List<ImportErrorDetail> errors = new ArrayList<>();
        Map<String, AssetTickerResult> validatedTickers = new HashMap<>();

        for (ImportRow row : rows) {
            try {
                validateAndImport(row, walletId, validatedTickers);
                successCount++;
            } catch (DuplicateImportException e) {
                duplicateCount++;
                errors.add(importError(row, e));
            } catch (Exception e) {
                errors.add(importError(row, e));
            }
        }

        return new GroupResult(successCount, duplicateCount, errors);
    }

    private ImportErrorDetail importError(ImportRow row, Exception error) {
        return new ImportErrorDetail(row.rowNumber(), row.ticker() + ": " + error.getMessage());
    }

    private void validateAndImport(ImportRow row, Long walletId, Map<String, AssetTickerResult> validatedTickers) {
        BigDecimal quantity = row.quantity();
        BigDecimal price = row.price();
        validatePositive(quantity, "Quantidade deve ser maior que zero");
        validatePositive(price, "Preço deve ser maior que zero");

        // Reject inputs that cannot produce a valid persisted identity before retrying.
        BigDecimal normalizedQuantity = FinancialPrecision.normalizeQuantity(quantity);
        BigDecimal normalizedPrice = FinancialPrecision.normalizePrice(price);
        validatePositive(normalizedQuantity, "Quantidade deve permanecer maior que zero após arredondamento");
        validatePositive(normalizedPrice, "Preço deve permanecer maior que zero após arredondamento");

        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                importAttempt(walletId, row, validatedTickers);
                return;
            } catch (DuplicateImportException ex) {
                throw ex;
            } catch (Exception ex) {
                if (attempt == 2) throw ex;
            }
        }
    }

    private void importAttempt(Long walletId, ImportRow row, Map<String, AssetTickerResult> validatedTickers) {
        String key = row.ticker().trim().toUpperCase(Locale.ROOT);
        AssetTickerResult tickerResult = validatedTickers.get(key);
        if (tickerResult == null) {
            tickerResult = assetProvider.validate(row.ticker());
            if (tickerResult == null || !key.equalsIgnoreCase(tickerResult.symbol())
                    || !Boolean.TRUE.equals(tickerResult.isActive())) {
                throw new ImportException("Ticker não localizado ou inativo: " + key);
            }
            validatedTickers.put(key, tickerResult);
        }

        CreateTransactionRequest request = new CreateTransactionRequest(
                walletId,
                key,
                row.type(),
                tickerResult.assetType(),
                null,
                row.quantity(),
                row.price(),
                row.date().format(DATE_FORMATTER),
                row.currency(),
                null
        );

        transactionService.createImported(request, tickerResult);
    }

    private record ImportColumns(int direction, int date, int type, int product, int quantity, int price) {
        boolean isMovement() {
            return direction >= 0;
        }
    }

    private record ImportRow(int rowNumber, LocalDate date, String ticker, BigDecimal quantity,
                             BigDecimal price, TransactionType type, TransactionCurrency currency) {}

    private record GroupResult(int successCount, int duplicateCount, List<ImportErrorDetail> errors) {}

    public TransactionType mapTransactionType(String tipo) {
        if ("Compra".equalsIgnoreCase(tipo)) {
            return TransactionType.BUY;
        } else if ("Venda".equalsIgnoreCase(tipo)) {
            return TransactionType.SELL;
        }
        throw new IllegalArgumentException("Tipo de movimentação inválido: " + tipo);
    }

    /**
     * Faz o parse da data considerando que o Excel pode armazenar
     * a célula como data "nativa" (numérica) ou como texto dd/MM/yyyy.
     */
    public LocalDate parseDate(String dateStr, Cell cell) {
        if (cell != null && cell.getCellType() == CellType.NUMERIC
                && DateUtil.isCellDateFormatted(cell)) {
            return cell.getLocalDateTimeCellValue().toLocalDate();
        }

        validateNotEmpty(dateStr, "Data não pode ser vazia");
        try {
            return LocalDate.parse(dateStr.trim(), DATE_FORMATTER);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Data inválida: " + dateStr + ". Use o formato dd/MM/yyyy");
        }
    }

    public String getCellStringValue(Cell cell) {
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

    public BigDecimal getCellNumericValue(Cell cell) {
        if (cell == null) {
            throw new IllegalArgumentException("Valor numérico não pode ser vazio");
        }
        if (cell.getCellType() == CellType.NUMERIC) {
            return BigDecimal.valueOf(cell.getNumericCellValue());
        }
        String raw = getCellStringValue(cell);
        if (raw.isEmpty()) {
            throw new IllegalArgumentException("Valor numérico não pode ser vazio");
        }
        try {
            if (raw.contains(",") && raw.contains(".")) {
                if (!raw.matches("[+-]?\\d{1,3}(?:\\.\\d{3})+,\\d+")) throw new NumberFormatException();
                raw = raw.replace(".", "");
            }
            return new BigDecimal(raw.replace(",", "."));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Valor numérico inválido: " + raw);
        }
    }

    public void validateNotEmpty(String value, String message) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(message);
        }
    }

    public void validatePositive(BigDecimal value, String message) {
        if (value == null || value.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException(message);
        }
    }
}
