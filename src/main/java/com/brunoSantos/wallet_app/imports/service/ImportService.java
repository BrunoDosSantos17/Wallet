package com.brunoSantos.wallet_app.imports.service;

import com.brunoSantos.wallet_app.imports.dto.ImportErrorDetail;
import com.brunoSantos.wallet_app.imports.dto.ImportResponse;
import com.brunoSantos.wallet_app.imports.exceptions.InvalidTickerResponse;
import com.brunoSantos.wallet_app.imports.requests.GroupResult;
import com.brunoSantos.wallet_app.imports.requests.ImportRow;
import com.brunoSantos.wallet_app.transaction.domain.TransactionType;
import com.brunoSantos.wallet_app.transaction.dto.CreateTransactionRequest;
import com.brunoSantos.wallet_app.transaction.service.TransactionService;
import com.brunoSantos.wallet_app.transaction.exception.DuplicateImportException;
import com.brunoSantos.wallet_app.transaction.exception.TransactionException;
import com.brunoSantos.wallet_app.position.exception.InsufficientBalanceException;
import com.brunoSantos.wallet_app.position.exception.InvalidValueException;
import com.brunoSantos.wallet_app.shared.exception.TicketNotFoundException;
import com.brunoSantos.wallet_app.shared.financial.FinancialPrecision;
import com.brunoSantos.wallet_app.asset.provider.AssetProvider;
import com.brunoSantos.wallet_app.asset.provider.AssetTickerResult;
import com.brunoSantos.wallet_app.wallet.exception.WalletNotFoundException;
import com.brunoSantos.wallet_app.wallet.repository.WalletRepository;
import com.brunoSantos.wallet_app.shared.exception.ImportException;
import com.brunoSantos.wallet_app.shared.exception.ProviderFailure;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.Cell;
import org.slf4j.event.Level;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;

@Service
@RequiredArgsConstructor
@Slf4j
public class ImportService {

    private final WalletRepository walletRepository;
    private final TransactionService transactionService;
    private final AssetProvider assetProvider;
    private final Executor importExecutor;
    private final Semaphore uploadPermits = new Semaphore(2);

    public ImportResponse importTransactions(Long walletId, MultipartFile file) throws IOException {
        UUID importId = UUID.randomUUID();
        if (!uploadPermits.tryAcquire()) {
            log.warn("import_rejected importId={} category=UPLOAD_SATURATED", importId);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Importações ocupadas; tente novamente");
        }
        try {
            return importWithinLimits(walletId, file, importId);
        } catch (ImportException ex) {
            log.warn("import_rejected importId={} category=INVALID_FILE", importId);
            throw ex;
        } finally {
            uploadPermits.release();
        }
    }

    private ImportResponse importWithinLimits(Long walletId, MultipartFile file, UUID importId) throws IOException {
        walletRepository.findById(walletId)
                .orElseThrow(WalletNotFoundException::new);

        var workbook = ImportWorkbookParser.parse(file);
        List<ImportErrorDetail> errors = new ArrayList<>(workbook.errors());
        List<ImportErrorDetail> ignoredRows = workbook.ignoredRows();
        Map<String, List<ImportRow>> rowsByTicker = new LinkedHashMap<>();
        int totalRows = workbook.totalRows();
        for (ImportRow row : workbook.rows()) {
            rowsByTicker.computeIfAbsent(tickerKey(row), ignored -> new ArrayList<>()).add(row);
        }

        List<CompletableFuture<GroupResult>> tasks = new ArrayList<>();
        int executorRejectedRows = 0;
        for (var rows : rowsByTicker.values()) {
            try {
                tasks.add(CompletableFuture.supplyAsync(() -> importTickerRows(rows, walletId, importId), importExecutor));
            } catch (RejectedExecutionException ex) {
                if (tasks.isEmpty()) {
                    log.warn("import_rejected importId={} category=EXECUTOR_SATURATED", importId);
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Executor de importação ocupado; tente novamente");
                }
                executorRejectedRows += rows.size();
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
        log.atLevel(errors.isEmpty() ? Level.INFO : Level.WARN).log(
                "import_completed importId={} totalRows={} successCount={} errorCount={} ignoredCount={} duplicateCount={} executorRejectedRows={}",
                importId, totalRows, successCount, errors.size(), ignoredRows.size(), duplicateCount, executorRejectedRows);
        return new ImportResponse(totalRows, successCount, errors.size(), errors,
                ignoredRows.size(), duplicateCount, ignoredRows);
    }

    private String tickerKey(ImportRow row) {
        return row.ticker().trim().toUpperCase(Locale.ROOT);
    }

    private GroupResult importTickerRows(List<ImportRow> rows, Long walletId, UUID importId) {
        int firstRow = rows.getFirst().rowNumber();
        rows.sort(Comparator.comparing(ImportRow::date).thenComparingInt(ImportRow::rowNumber));
        int successCount = 0;
        int duplicateCount = 0;
        List<ImportErrorDetail> errors = new ArrayList<>();
        Map<String, AssetTickerResult> validatedTickers = new HashMap<>();
        Map<ProviderFailure, Integer> providerFailures = new EnumMap<>(ProviderFailure.class);

        for (ImportRow row : rows) {
            try {
                validateAndImport(row, walletId, validatedTickers);
                successCount++;
            } catch (DuplicateImportException e) {
                duplicateCount++;
                errors.add(importError(row, e));
            } catch (Exception e) {
                if (e instanceof RestClientException || e instanceof TicketNotFoundException
                        || e instanceof InvalidTickerResponse) {
                    providerFailures.merge(ProviderFailure.classify(e), 1, Integer::sum);
                }
                errors.add(importError(row, e));
            }
        }

        providerFailures.forEach((category, count) -> log.warn(
                "import_ticker_failed importId={} firstRow={} category={} failedRows={}", importId, firstRow, category, count));
        return new GroupResult(successCount, duplicateCount, errors);
    }

    private ImportErrorDetail importError(ImportRow row, Exception error) {
        // Keep the row contract even after a provider or persistence failure. Never echo
        // the client's URL, response body, SQL or arbitrary spreadsheet content.
        String ticker = row.ticker().matches("[A-Za-z0-9._-]{1,32}") ? row.ticker() : "Ativo";
        String message = switch (error) {
            case TicketNotFoundException ignored -> "Ticker não localizado: " + ticker;
            case RestClientException ignored -> "Falha na consulta ao provedor.";
            case TransactionException business -> business.getMessage();
            case InsufficientBalanceException balance -> balance.getMessage();
            case InvalidValueException invalid -> invalid.getMessage();
            case ImportException invalid -> invalid.getMessage();
            default -> "Não foi possível confirmar a operação. Confira a carteira.";
        };
        return new ImportErrorDetail(row.rowNumber(), ticker + ": " + message);
    }

    private void validateAndImport(ImportRow row, Long walletId, Map<String, AssetTickerResult> validatedTickers) {
        BigDecimal quantity = row.quantity();
        BigDecimal price = row.price();
        validatePositive(quantity, "Quantidade deve ser maior que zero");
        validatePositive(price, "Preço deve ser maior que zero");

        // Reject inputs that cannot produce a valid persisted identity before retrying.
        try {
            BigDecimal normalizedQuantity = FinancialPrecision.normalizeQuantity(quantity);
            BigDecimal normalizedPrice = FinancialPrecision.normalizePrice(price);
            validatePositive(normalizedQuantity, "Quantidade deve permanecer maior que zero após arredondamento");
            validatePositive(normalizedPrice, "Preço deve permanecer maior que zero após arredondamento");
        } catch (IllegalArgumentException ex) {
            throw new ImportException("Quantidade ou preço excede o limite de precisão permitido.");
        }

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
        String key = tickerKey(row);
        AssetTickerResult tickerResult = validatedTickers.get(key);
        if (tickerResult == null) {
            tickerResult = assetProvider.validate(row.ticker());
            if (tickerResult == null || !key.equalsIgnoreCase(tickerResult.symbol())
                    || !Boolean.TRUE.equals(tickerResult.isActive())) {
                throw new InvalidTickerResponse();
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
                row.date().format(ImportWorkbookParser.DATE_FORMATTER),
                row.currency(),
                null
        );

        transactionService.createImported(request, tickerResult);
    }

    public TransactionType mapTransactionType(String tipo) {
        return ImportWorkbookParser.mapTransactionType(tipo);
    }

    /**
     * Faz o parse da data considerando que o Excel pode armazenar
     * a célula como data "nativa" (numérica) ou como texto dd/MM/yyyy.
     */
    public LocalDate parseDate(String dateStr, Cell cell) {
        return ImportWorkbookParser.parseDate(dateStr, cell);
    }

    public String getCellStringValue(Cell cell) {
        return ImportWorkbookParser.getCellStringValue(cell);
    }

    public BigDecimal getCellNumericValue(Cell cell) {
        return ImportWorkbookParser.getCellNumericValue(cell);
    }

    public void validateNotEmpty(String value, String message) {
        ImportWorkbookParser.validateNotEmpty(value, message);
    }

    public void validatePositive(BigDecimal value, String message) {
        if (value == null || value.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ImportException(message);
        }
    }
}
