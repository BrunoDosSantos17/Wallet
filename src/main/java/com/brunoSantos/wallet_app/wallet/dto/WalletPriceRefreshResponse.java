package com.brunoSantos.wallet_app.wallet.dto;

import java.util.List;

public record WalletPriceRefreshResponse(WalletBasicInfoResponse summary, List<String> failedTickers) {}
