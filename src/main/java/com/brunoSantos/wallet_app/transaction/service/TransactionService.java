package com.brunoSantos.wallet_app.transaction.service;

import com.brunoSantos.wallet_app.asset.domain.Asset;
import com.brunoSantos.wallet_app.asset.domain.AssetType;
import com.brunoSantos.wallet_app.asset.provider.AssetProvider;
import com.brunoSantos.wallet_app.asset.repository.AssetRepository;
import com.brunoSantos.wallet_app.integration.smarterdividends.service.SmarterAssetProvider;
import com.brunoSantos.wallet_app.position.domain.AssetPosition;
import com.brunoSantos.wallet_app.position.repository.AssetPositionRepository;
import com.brunoSantos.wallet_app.transaction.domain.Transaction;
import com.brunoSantos.wallet_app.transaction.domain.TransactionType;
import com.brunoSantos.wallet_app.transaction.dto.CreateTransactionRequest;
import com.brunoSantos.wallet_app.transaction.dto.TransactionResponse;
import com.brunoSantos.wallet_app.transaction.dto.TransactionOptions;
import com.brunoSantos.wallet_app.transaction.repository.TransactionRepository;
import com.brunoSantos.wallet_app.transaction.exception.TransactionException;
import com.brunoSantos.wallet_app.transaction.exception.TransactionConflictException;
import com.brunoSantos.wallet_app.shared.exception.TicketNotFoundException;
import com.brunoSantos.wallet_app.transaction.exception.DuplicateImportException;
import com.brunoSantos.wallet_app.wallet.domain.Wallet;
import com.brunoSantos.wallet_app.wallet.exception.WalletNotFoundException;
import com.brunoSantos.wallet_app.wallet.repository.WalletRepository;
import com.brunoSantos.wallet_app.shared.financial.FinancialPrecision;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Locale;

@Service
@RequiredArgsConstructor
public class TransactionService {

    private final TransactionRepository transactionRepository;
    private final WalletRepository walletRepository;
    private final AssetRepository assetRepository;
    private final AssetPositionRepository positionRepository;
    private final AssetProvider assetProvider;
    private final SmarterAssetProvider smarterAssetProvider;
    private final TransactionCurrencyPolicy currencyPolicy;

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("dd/MM/uuuu")
            .withResolverStyle(ResolverStyle.STRICT);
    private static final BigDecimal MAX_MANUAL_UNIT_PRICE = new BigDecimal(CreateTransactionRequest.MAX_MANUAL_UNIT_PRICE);

    @Transactional(readOnly = true)
    public Page<TransactionResponse> findHistory(Long walletId, int page, int size, String ticker,
                                                 String type, String from, String to) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new TransactionException(size < 1 || size > 100 ? "size" : "page",
                    "Página inválida ou tamanho fora do intervalo de 1 a 100");
        }
        String normalizedTicker = ticker == null ? null : ticker.trim().toUpperCase(Locale.ROOT);
        if (normalizedTicker != null && normalizedTicker.isEmpty()) {
            throw new TransactionException("ticker", "Ticker inválido");
        }
        TransactionType transactionType = parseHistoryType(type);
        LocalDate fromDate = parseHistoryDate("from", from);
        LocalDate toDate = parseHistoryDate("to", to);
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw new TransactionException("to", "Intervalo de datas invertido");
        }
        if (!walletRepository.existsById(walletId)) {
            throw new WalletNotFoundException();
        }
        var ordering = Sort.by(Sort.Order.desc("dataTransaction").nullsLast(), Sort.Order.desc("id"));
        var pageable = PageRequest.of(page, size, ordering);
        Specification<Transaction> filters = (root, query, builder) -> {
            var conditions = new ArrayList<Predicate>();
            conditions.add(builder.equal(root.get("wallet").get("id"), walletId));
            if (normalizedTicker != null) {
                conditions.add(builder.equal(root.get("asset").get("ticker"), normalizedTicker));
            }
            if (transactionType != null) {
                conditions.add(builder.equal(root.get("type"), transactionType));
            }
            if (fromDate != null) {
                conditions.add(builder.greaterThanOrEqualTo(root.get("dataTransaction"), fromDate));
            }
            if (toDate != null) {
                conditions.add(builder.lessThanOrEqualTo(root.get("dataTransaction"), toDate));
            }
            return builder.and(conditions.toArray(Predicate[]::new));
        };
        return transactionRepository.findAll(filters, pageable).map(TransactionResponse::fromEntity);
    }

    private TransactionType parseHistoryType(String value) {
        if (value == null) {
            return null;
        }
        try {
            return TransactionType.valueOf(value);
        } catch (IllegalArgumentException ex) {
            throw new TransactionException("type", "Tipo inválido: use BUY ou SELL");
        }
    }

    private LocalDate parseHistoryDate(String field, String value) {
        if (value == null) {
            return null;
        }
        try {
            var date = LocalDate.parse(value);
            if (date.getYear() < 1 || date.getYear() > 9999) throw new DateTimeParseException("Ano inválido", value, 0);
            return date;
        } catch (DateTimeParseException ex) {
            throw new TransactionException(field, "Data inválida: use yyyy-MM-dd");
        }
    }

    @Transactional
    public Transaction create(CreateTransactionRequest request) {
        validateRequest(request);
        LocalDate date = validateManualRequest(request);
        String ticker = request.ticker().trim().toUpperCase(Locale.ROOT);
        var provider = "stock_abroad".equalsIgnoreCase(request.assetType()) ? smarterAssetProvider : assetProvider;
        return createValidated(request, ticker, provider.validate(ticker), false, date);
    }

    @Transactional
    public Transaction create(CreateTransactionRequest request,
                              com.brunoSantos.wallet_app.asset.provider.AssetTickerResult tickerInfo) {
        validateRequest(request);
        LocalDate date = validateManualRequest(request);
        String ticker = request.ticker().trim().toUpperCase(Locale.ROOT);
        return createValidated(request, ticker, tickerInfo, false, date);
    }

    @Transactional
    public Transaction createImported(CreateTransactionRequest request,
                                      com.brunoSantos.wallet_app.asset.provider.AssetTickerResult tickerInfo) {
        validateRequest(request);
        return createValidated(request, request.ticker().trim().toUpperCase(Locale.ROOT), tickerInfo, true, parseDate(request.date()));
    }

    private Transaction createValidated(CreateTransactionRequest request, String ticker,
                                        com.brunoSantos.wallet_app.asset.provider.AssetTickerResult tickerInfo,
                                        boolean imported, LocalDate transactionDate) {
        if (tickerInfo == null || tickerInfo.symbol() == null
                || !tickerInfo.symbol().trim().equalsIgnoreCase(ticker)
                || !Boolean.TRUE.equals(tickerInfo.isActive())) {
            throw new TicketNotFoundException(404, "Ticker não localizado ou inativo");
        }
        if (!imported && mapAssetType(tickerInfo.assetType()) != mapAssetType(request.assetType())) {
            throw new TransactionException("assetType", "O tipo de ativo selecionado não corresponde ao ticker validado.");
        }
        BigDecimal quantity;
        try {
            quantity = FinancialPrecision.normalizeQuantity(request.quantity());
        } catch (IllegalArgumentException ex) {
            throw new TransactionException("quantity", ex.getMessage());
        }
        BigDecimal transactionPrice;
        try {
            transactionPrice = FinancialPrecision.normalizePrice(request.price());
        } catch (IllegalArgumentException ex) {
            throw new TransactionException("price", ex.getMessage());
        }
        if (quantity.signum() <= 0 || transactionPrice.signum() <= 0) {
            throw new TransactionException(quantity.signum() <= 0 ? "quantity" : "price",
                    "Quantidade e preço devem permanecer maiores que zero após o arredondamento");
        }
        var wallet = walletRepository.findByIdForUpdate(request.walletId())
                .orElseThrow(WalletNotFoundException::new);
        String importIdentity = imported ? ImportIdentity.of(wallet.getId(), ticker, request.type(),
                transactionDate, quantity, transactionPrice) : null;
        if (imported) {
            var existing = transactionRepository.findByWalletIdAndImportIdentity(wallet.getId(), importIdentity);
            if (existing.isPresent()) {
                Transaction previous = existing.get();
                boolean sameOperation = previous.getAsset().getTicker().equals(ticker)
                        && previous.getType() == request.type()
                        && transactionDate.equals(previous.getDataTransaction())
                        && previous.getQuantity().compareTo(quantity) == 0
                        && previous.getPrice().compareTo(transactionPrice) == 0;
                if (!sameOperation) {
                    throw new TransactionException("Colisão de identificador de importação; análise manual necessária");
                }
                throw new DuplicateImportException();
            }
        }
        LocalDate latestDate = transactionRepository.findLatestDate(wallet.getId(), ticker);
        if (latestDate != null && transactionDate.isBefore(latestDate)) {
            throw new TransactionConflictException("date", "Operação retroativa não permitida; última data: " + latestDate);
        }

        var asset = assetRepository.findByTicker(ticker)
                .orElseGet(() -> assetRepository.save(Asset.builder()
                        .name(tickerInfo.longName() != null ? tickerInfo.longName() : tickerInfo.name())
                        .ticker(ticker)
                        .type(mapAssetType(tickerInfo.assetType()))
                        .build()));

        if (asset.getType() != null && mapAssetType(tickerInfo.assetType()) != null && asset.getType() != mapAssetType(tickerInfo.assetType()))
            throw new TransactionConflictException("assetType", "Ticker já cadastrado com outro tipo de ativo");

        var position = positionRepository
                .findByWalletAndAsset(wallet, asset)
                .orElseGet(() -> createEmptyPosition(wallet, asset));

        var applied = currencyPolicy.apply(request, position, imported);
        transactionPrice = FinancialPrecision.normalizePrice(applied.price());
        position.setCurrency(applied.currency());
        asset.updatePrice(tickerInfo.lastPrice(), tickerInfo.currency(), LocalDateTime.now());

        if (request.type() == TransactionType.BUY) {
            position.buy(quantity, transactionPrice);
        } else {
            position.sell(quantity);
        }

        positionRepository.save(position);

        return transactionRepository.save(Transaction.builder()
                .wallet(wallet)
                .asset(asset)
                .type(request.type())
                .quantity(quantity)
                .price(transactionPrice)
                .currency(applied.currency())
                .originalCurrency(request.currency())
                .originalPrice(imported && request.currency() == null ? null : request.price())
                .exchangeRate(applied.rate())
                .date(LocalDate.now())
                .dataTransaction(transactionDate)
                .importIdentity(importIdentity)
                .build());
    }

    private LocalDate parseDate(String dateString) {
        if (dateString == null || dateString.isBlank()) {
            return LocalDate.now();
        }
        try {
            LocalDate parsed = LocalDate.parse(dateString, DATE_FORMATTER);
            if (parsed.getYear() < 1) throw new DateTimeParseException("Ano inválido", dateString, 0);
            return parsed;
        } catch (DateTimeParseException e) {
            throw new TransactionException("date", "Data inválida. Use o formato dd/MM/yyyy");
        }
    }

    private void validateRequest(CreateTransactionRequest request) {
        if (request == null || request.walletId() == null || request.walletId() <= 0) {
            throw new TransactionException("Identificador da carteira deve ser maior que zero");
        }
        if (request.ticker() == null || request.ticker().isBlank()) {
            throw new TransactionException("Ticker não pode ser vazio");
        }
        if (request.type() == null) {
            throw new TransactionException("Tipo de transação é obrigatório");
        }
        if (request.quantity() == null || request.quantity().signum() <= 0) {
            throw new TransactionException("Quantidade deve ser maior que zero");
        }
        if (request.price() == null || request.price().signum() <= 0) {
            throw new TransactionException("Preço deve ser maior que zero");
        }
    }

    private LocalDate validateManualRequest(CreateTransactionRequest request) {
        if (request.price().compareTo(MAX_MANUAL_UNIT_PRICE) > 0) {
            throw new TransactionException("price", CreateTransactionRequest.UNIT_PRICE_LIMIT_MESSAGE);
        }
        if (request.currency() == null) throw new TransactionException("currency", "Moeda é obrigatória: BRL ou USD.");
        if (request.date() == null || request.date().isBlank()) throw new TransactionException("date", "Data da operação é obrigatória.");
        if (request.price().scale() > 2) {
            throw new TransactionException("price", "Preço manual deve ter no máximo duas casas decimais.");
        }
        if (request.assetType() == null || TransactionOptions.available()
                .assetTypes().stream().noneMatch(option -> option.code().equals(request.assetType()))) {
            throw new TransactionException("assetType", "Selecione um tipo de ativo válido do catálogo.");
        }
        return parseDate(request.date());
    }

    private AssetPosition createEmptyPosition(Wallet wallet, Asset asset) {
        return AssetPosition
                .builder()
                .wallet(wallet)
                .asset(asset)
                .quantity(BigDecimal.ZERO)
                .averagePrice(BigDecimal.ZERO)
                .build();
    }

    private AssetType mapAssetType(String assetType) {
        if (assetType == null) {
            return null;
        }
        return switch (assetType.trim().toLowerCase(Locale.ROOT)) {
            case "stock" -> AssetType.STOCK;
            case "stock_abroad" -> AssetType.STOCK_ABROAD;
            case "fund", "fii" -> AssetType.FII;
            case "etf" -> AssetType.ETF;
            case "bdr" -> AssetType.BDR;
            case "fixed_income" -> AssetType.FIXED_INCOME;
            default -> null;
        };
    }
}
