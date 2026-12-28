package com.brunoSantos.wallet_app.shared.config;

import com.brunoSantos.wallet_app.wallet.domain.WalletName;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springdoc.core.customizers.PropertyCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.math.BigDecimal;
import java.util.Set;

@Configuration
public class OpenApiConfiguration {

    // JSON Schema searches for a match. Exclude the whitespace recognized by String.isBlank().
    public static final String NON_BLANK = "[^\\u0009-\\u000D\\u001C-\\u0020\\u1680\\u2000-\\u2006"
            + "\\u2008-\\u200A\\u2028\\u2029\\u205F\\u3000]";

    @Bean
    public PropertyCustomizer requestConstraints() {
        return (schema, type) -> {
            if (type.getCtxAnnotations() == null) return schema;
            for (var annotation : type.getCtxAnnotations()) {
                if (annotation instanceof NotBlank) {
                    schema.setPattern(NON_BLANK);
                } else if (annotation instanceof Positive) {
                    schema.setExclusiveMinimumValue(BigDecimal.ZERO);
                }
            }
            return schema;
        };
    }

    // Swagger applies @Size(min = 0) after property customization, overwriting @NotBlank.
    @Bean
    public OpenApiCustomizer nonBlankMinimumLength() {
        return api -> {
            for (Schema<?> model : api.getComponents().getSchemas().values()) {
                if (model.getProperties() == null) continue;
                for (var field : model.getProperties().values()) {
                    if (NON_BLANK.equals(field.getPattern()) && Integer.valueOf(0).equals(field.getMinLength())) {
                        field.setMinLength(1);
                    }
                }
            }
        };
    }

    @Bean
    public OpenApiCustomizer walletNameInputPattern() {
        return api -> {
            var schemas = api.getComponents().getSchemas();
            for (String type : Set.of("CreateWalletRequest", "UpdateWalletRequest")) {
                Schema<?> request = schemas.get(type);
                if (request != null && request.getProperties() != null) {
                    var name = request.getProperties().get("name");
                    // The Bean Validation pattern only checks for NUL after DTO normalization.
                    if (name != null) name.setPattern(WalletName.INPUT_PATTERN);
                }
            }
        };
    }

    @Bean
    public OpenApiCustomizer nullableResponseFields() {
        return api -> {
            var schemas = api.getComponents().getSchemas();
            var position = schemas.get("AssetPositionResponse");
            if (position != null) {
                // LocalDateTime has no offset, unlike OpenAPI's RFC 3339 date-time.
                position.getProperties().computeIfPresent("lastPriceUpdate", (name, original) -> new Schema<>()
                        .types(Set.of("string"))
                        .description("Data e hora local da cotação, sem fuso ou deslocamento UTC.")
                        .example("2026-11-14T10:15:30.123456")
                        .pattern("^\\d{4}-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12]\\d|3[01])"
                                + "T(?:[01]\\d|2[0-3]):[0-5]\\d:[0-5]\\d(?:\\.\\d{1,9})?$"));
            }
            allowNull(position, "assetName", "assetType", "currency",
                    "currentPrice", "marketValue", "lastPriceUpdate", "quoteCurrency");
            allowNull(schemas.get("TransactionResponse"), "nameAsset", "transactionDate",
                    "currency", "originalCurrency", "originalPrice", "exchangeRate");
            allowNull(schemas.get("AwesomeApiQuote"), "name", "high", "low", "varBid", "pctChange",
                    "ask", "timestamp", "create_date");
        };
    }

    private static void allowNull(Schema<?> model, String... fields) {
        if (model == null) return;
        for (String field : fields) {
            // In OpenAPI 3.1, a sibling enum would still exclude null from a union of types.
            model.getProperties().computeIfPresent(field, (name, original) -> new Schema<>()
                    .addAnyOfItem(original).addAnyOfItem(new Schema<>().types(Set.of("null"))));
        }
    }

    @Bean
    public OpenAPI walletOpenApi() {
        return new OpenAPI().info(new Info()
                .title("Wallet API")
                .description("Carteiras, operações e cotações. Erros comuns: status, code, message e errors por campo. "
                        + "Importação parcial mantém HTTP 200; sincronização S1 mantém summary e failedTickers em 502/504.")
                .version("1.0.0"));
    }

    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface ApiErrors {
        int[] value();
    }

    @Bean
    public OperationCustomizer walletErrors() {
        return (operation, method) -> {
            var errors = method.getMethodAnnotation(ApiErrors.class);
            if (errors != null) {
                for (int status : errors.value()) {
                    var schema = new Schema<>().$ref("#/components/schemas/ErrorResponse");
                    operation.getResponses().putIfAbsent(String.valueOf(status), new ApiResponse()
                            .description(HttpStatus.valueOf(status).getReasonPhrase())
                            .content(new Content().addMediaType("application/json", new MediaType().schema(schema))));
                }
            }
            return operation;
        };
    }
}
