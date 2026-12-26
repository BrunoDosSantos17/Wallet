package com.brunoSantos.wallet_app.integration.awesomeapi.service;

import com.brunoSantos.wallet_app.integration.awesomeapi.client.AwesomeApiClient;
import com.brunoSantos.wallet_app.integration.awesomeapi.dto.AwesomeApiQuote;
import com.brunoSantos.wallet_app.shared.exception.InvalidParameterException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.Locale;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class AwesomeApiService {

    private static final Pattern CURRENCY_PAIR_PATTERN = Pattern.compile("^[A-Za-z]{3}-[A-Za-z]{3}$");

    private final AwesomeApiClient awesomeApiClient;

    public AwesomeApiQuote getLatestQuote(String currencyPair) {
        if (currencyPair == null || !CURRENCY_PAIR_PATTERN.matcher(currencyPair).matches()) {
            throw new InvalidParameterException("pair",
                    "Par inválido. Informe o formato XXX-YYY, por exemplo USD-BRL.");
        }

        var normalizedPair = currencyPair.toUpperCase(Locale.ROOT);
        var quotes = awesomeApiClient.getLatestQuote(normalizedPair);

        if (quotes != null && quotes.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Nenhuma cotação encontrada para o par " + normalizedPair);
        }

        var quote = quotes == null ? null : quotes.get(normalizedPair.replace("-", ""));
        if (quote == null || !normalizedPair.equals(quote.code() + "-" + quote.codeIn())
                || quote.bid() == null || quote.bid().signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Resposta de cotação inválida");
        }
        return quote;
    }
}
