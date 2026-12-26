package com.brunoSantos.wallet_app.imports.controller;

import com.brunoSantos.wallet_app.imports.dto.ImportErrorDetail;
import com.brunoSantos.wallet_app.imports.dto.ImportResponse;
import com.brunoSantos.wallet_app.imports.service.ImportService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.json.JsonCompareMode.STRICT;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(ImportController.class)
class ImportControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean ImportService imports;

    @Test
    void binds_wallet_and_file_and_keeps_partial_results_as_row_diagnostics() throws Exception {
        var file = new MockMultipartFile("file", "orders.xls", "application/vnd.ms-excel", new byte[]{1});
        when(imports.importTransactions(7L, file)).thenReturn(new ImportResponse(3, 1, 1,
                List.of(new ImportErrorDetail(3, "Duplicada")), 1, 1,
                List.of(new ImportErrorDetail(4, "Movimento ignorado"))));

        mvc.perform(multipart("/wallet/7/import").file(file)).andExpect(status().isOk())
                .andExpect(content().json("""
                        {"totalRows":3,"successCount":1,"errorCount":1,"ignoredCount":1,"duplicateCount":1,
                         "errors":[{"rowNumber":3,"message":"Duplicada"}],
                         "ignoredRows":[{"rowNumber":4,"message":"Movimento ignorado"}]}
                        """, STRICT));
        verify(imports).importTransactions(7L, file);
    }

    @Test
    void invalid_wallet_or_wrong_file_part_never_reaches_import() throws Exception {
        for (String id : List.of("0", "-1", "abc")) {
            mvc.perform(multipart("/wallet/{walletId}/import", id).file("file", new byte[]{1}))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.errors[0].field").value("walletId"));
        }
        mvc.perform(multipart("/wallet/7/import").file("other", new byte[]{1}))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("file"));
        verifyNoInteractions(imports);
    }
}
