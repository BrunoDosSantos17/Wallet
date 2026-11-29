package com.brunoSantos.wallet_app.transaction.service;

import com.brunoSantos.wallet_app.integration.awesomeapi.client.AwesomeApiClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.math.BigDecimal;

@Service
@RequiredArgsConstructor
public class TransactionExchangeRateService {
    private final AwesomeApiClient client;

    public BigDecimal currentRate() {
        try {
            var quotes = client.getRawQuote("USD-BRL");
            var quote = quotes == null ? null : quotes.get("USDBRL");
            if (quote == null || !"USD".equals(quote.code()) || !"BRL".equals(quote.codeIn())
                    || quote.bid() == null || quote.bid().signum() <= 0) {
                throw new IllegalStateException("Cotação inválida");
            }
            return quote.bid();
        } catch (RuntimeException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Cotação USD/BRL indisponível. Nenhuma operação foi registrada.", ex);
        }
    }
}
