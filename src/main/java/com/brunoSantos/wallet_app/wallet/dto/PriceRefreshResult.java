package com.brunoSantos.wallet_app.wallet.dto;

import com.brunoSantos.wallet_app.wallet.refresh.enums.RefreshStatus;

public record PriceRefreshResult(WalletPriceRefreshResponse response, RefreshStatus status) {}
