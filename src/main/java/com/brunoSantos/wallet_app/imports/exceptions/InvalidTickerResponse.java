package com.brunoSantos.wallet_app.imports.exceptions;

import com.brunoSantos.wallet_app.shared.exception.ImportException;

public final class InvalidTickerResponse extends ImportException {
    public InvalidTickerResponse() {
        super("Ticker não localizado ou inativo");
    }
}
