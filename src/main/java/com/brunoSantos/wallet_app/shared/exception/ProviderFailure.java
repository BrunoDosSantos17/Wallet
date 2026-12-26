package com.brunoSantos.wallet_app.shared.exception;

import org.springframework.web.client.RestClientResponseException;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.TimeoutException;

public enum ProviderFailure {
    BAD_RESPONSE, UNAVAILABLE, TIMEOUT;

    public static ProviderFailure classify(Throwable failure) {
        var result = BAD_RESPONSE;
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException || cause instanceof HttpTimeoutException
                    || cause instanceof TimeoutException) return TIMEOUT;
            if (cause instanceof ConnectException || cause instanceof UnknownHostException) result = UNAVAILABLE;
            if (cause instanceof RestClientResponseException response) {
                int status = response.getStatusCode().value();
                if (status == 408 || status == 504) return TIMEOUT;
                if (status == 429 || status == 503) result = UNAVAILABLE;
            }
        }
        return result;
    }
}
