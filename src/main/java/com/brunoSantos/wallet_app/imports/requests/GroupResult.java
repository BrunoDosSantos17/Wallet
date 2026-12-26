package com.brunoSantos.wallet_app.imports.requests;

import com.brunoSantos.wallet_app.imports.dto.ImportErrorDetail;

import java.util.List;

public record GroupResult(int successCount, int duplicateCount, List<ImportErrorDetail> errors) {}
