package com.brunoSantos.wallet_app.wallet.exception;

public class WalletExistsException extends RuntimeException{
    public WalletExistsException() {}

    public WalletExistsException(Throwable cause) {
        super(cause);
    }
}
