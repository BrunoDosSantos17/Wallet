package com.brunoSantos.wallet_app.imports.dto;

import java.util.List;

public record ImportResponse(
    int totalRows,
    int successCount,
    int errorCount,
    List<ImportErrorDetail> errors,
    int ignoredCount,
    int duplicateCount,
    List<ImportErrorDetail> ignoredRows
) {
    public ImportResponse(int totalRows, int successCount, int errorCount, List<ImportErrorDetail> errors) {
        this(totalRows, successCount, errorCount, errors, 0, 0, List.of());
    }
}
