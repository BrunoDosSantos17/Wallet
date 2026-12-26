package com.brunoSantos.wallet_app.shared.exception;

import com.brunoSantos.wallet_app.position.exception.InsufficientBalanceException;
import com.brunoSantos.wallet_app.position.exception.InvalidValueException;
import com.brunoSantos.wallet_app.shared.dto.ErrorResponse;
import com.brunoSantos.wallet_app.shared.dto.ErrorResponse.FieldError;
import com.brunoSantos.wallet_app.transaction.exception.ConversionRequiredException;
import com.brunoSantos.wallet_app.transaction.exception.TransactionConflictException;
import com.brunoSantos.wallet_app.transaction.exception.TransactionException;
import com.brunoSantos.wallet_app.wallet.exception.WalletExistsException;
import com.brunoSantos.wallet_app.wallet.exception.WalletNotFoundException;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.RestClientException;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import tools.jackson.core.JacksonException;

import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import static org.springframework.http.HttpStatus.*;

@Hidden // The documented errors are specific to each operation, not every advice method.
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
                                                              HttpStatusCode status, WebRequest request) {
        // Preserve framework statuses and headers (notably Allow on 405), never its raw detail.
        ErrorResponse error = switch (ex) {
            case MethodArgumentNotValidException invalid -> new ErrorResponse(400, "VALIDATION_ERROR",
                    "Confira os campos informados.", invalid.getFieldErrors().stream()
                    .map(field -> new FieldError(field.getField(), field.getDefaultMessage())).toList());
            case HandlerMethodValidationException invalid when !invalid.isForReturnValue() ->
                    new ErrorResponse(400, "VALIDATION_ERROR", "Confira os parâmetros informados.",
                            invalid.getParameterValidationResults().stream()
                                    .map(result -> new FieldError(result.getMethodParameter().getParameterName(),
                                            "Valor inválido para o parâmetro.")).toList());
            case MethodArgumentTypeMismatchException mismatch ->
                    validation(mismatch.getName(), "Formato inválido para o parâmetro.");
            case MissingServletRequestParameterException missing ->
                    validation(missing.getParameterName(), "Parâmetro obrigatório.");
            case MissingServletRequestPartException missing ->
                    validation(missing.getRequestPartName(), "Arquivo obrigatório.");
            case MaxUploadSizeExceededException ignored -> fieldError(413, "UPLOAD_TOO_LARGE", "file",
                    "Limite: arquivo 10 MiB; requisição multipart 11 MiB");
            case HttpMessageNotReadableException unreadable -> invalidJson(unreadable);
            case InvalidParameterException invalid -> validation(invalid.getField(), invalid.getReason());
            default -> httpError(status.value());
        };
        return super.handleExceptionInternal(ex, error, headers, status, request);
    }

    private ErrorResponse invalidJson(HttpMessageNotReadableException ex) {
        String field = "body";
        if (ex.getCause() instanceof JacksonException json) {
            String path = json.getPath().stream().map(JacksonException.Reference::getPropertyName)
                    .filter(Objects::nonNull).collect(Collectors.joining("."));
            if (path.matches("[a-zA-Z]+(\\.[a-zA-Z]+)*")) field = path;
        }
        return fieldError(400, "INVALID_JSON", field, "JSON ausente, malformado ou com valor incompatível.");
    }

    private ErrorResponse httpError(int status) {
        var message = switch (status) {
            case 400 -> "Requisição inválida.";
            case 404 -> "Recurso não encontrado.";
            case 405 -> "Método não permitido.";
            case 406 -> "Formato de resposta indisponível.";
            case 409 -> "Operação em conflito. Recarregue os dados e confira a operação.";
            case 415 -> "Formato de conteúdo não suportado.";
            case 502 -> "Resposta inválida do provedor.";
            case 503 -> "Serviço indisponível. Tente novamente mais tarde.";
            case 504 -> "Tempo de resposta do provedor esgotado.";
            default -> "Não foi possível concluir a solicitação.";
        };
        var known = HttpStatus.resolve(status);
        return new ErrorResponse(status, known == null ? "HTTP_ERROR" : known.name(), message, List.of());
    }

    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<ErrorResponse> handleMultipart(MultipartException ex) {
        return ResponseEntity.badRequest().body(validation("file", "Envie um arquivo multipart válido."));
    }

    @ExceptionHandler(RestClientException.class)
    public ResponseEntity<ErrorResponse> handleProvider(RestClientException ex) {
        HttpStatus status = switch (ProviderFailure.classify(ex)) {
            case TIMEOUT -> GATEWAY_TIMEOUT;
            case UNAVAILABLE -> SERVICE_UNAVAILABLE;
            case BAD_RESPONSE -> BAD_GATEWAY;
        };
        return ResponseEntity.status(status).body(httpError(status.value()));
    }

    @ExceptionHandler(ConversionRequiredException.class)
    public ResponseEntity<ErrorResponse.ConversionRequired> handleConversionRequired(ConversionRequiredException ex) {
        return ResponseEntity.status(CONFLICT).body(new ErrorResponse.ConversionRequired(
                409, "CONVERSION_REQUIRED", ex.getMessage(), List.of(), ex.getPositionVersion(), ex.getOperationKey()));
    }

    @ExceptionHandler(WalletExistsException.class)
    public ResponseEntity<ErrorResponse> handleWalletExists() {
        return ResponseEntity.status(CONFLICT).body(fieldError(409, "WALLET_EXISTS", "name", "Carteira já existe"));
    }

    @ExceptionHandler(WalletNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleWalletNotExists() {
        return error(NOT_FOUND, "WALLET_NOT_FOUND", "Carteira não encontrada");
    }

    @ExceptionHandler(TransactionException.class)
    public ResponseEntity<ErrorResponse> handleTransactionException(TransactionException ex) {
        boolean conflict = ex instanceof TransactionConflictException;
        HttpStatus status = conflict ? CONFLICT : BAD_REQUEST;
        return ResponseEntity.status(status).body(fieldError(status.value(),
                conflict ? "TRANSACTION_CONFLICT" : "INVALID_TRANSACTION", ex.getField(), ex.getMessage()));
    }

    @ExceptionHandler(InsufficientBalanceException.class)
    public ResponseEntity<ErrorResponse> handleInsufficientBalance() {
        return error(CONFLICT, "INSUFFICIENT_BALANCE", "Saldo insuficiente para a venda.");
    }

    @ExceptionHandler(InvalidValueException.class)
    public ResponseEntity<ErrorResponse> handleInvalidValue(InvalidValueException ex) {
        return error(BAD_REQUEST, "INVALID_VALUE", ex.getMessage());
    }

    @ExceptionHandler(ImportException.class)
    public ResponseEntity<ErrorResponse> handleImportException(ImportException ex) {
        return ResponseEntity.badRequest().body(fieldError(400, "INVALID_FILE", "file", ex.getMessage()));
    }

    @ExceptionHandler(TicketNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleTicketNotFound() {
        return error(NOT_FOUND, "TICKER_NOT_FOUND", "Ticker não localizado ou inativo.");
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<ErrorResponse> handleOptimisticLockingFailure(OptimisticLockingFailureException ex) {
        return error(CONFLICT, "POSITION_CHANGED", "A posição foi alterada por outra operação. Recarregue e tente novamente.");
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ErrorResponse> handleDataIntegrityViolation(DataIntegrityViolationException ex) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && "23505".equals(sql.getSQLState())) {
                return error(CONFLICT, "DUPLICATE_RECORD", "Já existe uma posição para esta carteira e ativo.");
            }
        }
        return error(INTERNAL_SERVER_ERROR, "DATA_INTEGRITY_ERROR", "Falha de integridade dos dados.");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception ex) {
        logger.error("Falha interna ao processar requisição: " + ex.getClass().getName());
        return ResponseEntity.internalServerError().body(httpError(500));
    }

    private ResponseEntity<ErrorResponse> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(new ErrorResponse(status.value(), code, message, List.of()));
    }

    private ErrorResponse validation(String field, String message) {
        return fieldError(400, "VALIDATION_ERROR", field, message);
    }

    private ErrorResponse fieldError(int status, String code, String field, String message) {
        return new ErrorResponse(status, code, message, field == null ? List.of() : List.of(new FieldError(field, message)));
    }
}
