package com.brunoSantos.wallet_app.transaction.dto;

import com.brunoSantos.wallet_app.asset.domain.Asset;
import com.brunoSantos.wallet_app.transaction.domain.Transaction;
import com.brunoSantos.wallet_app.transaction.domain.TransactionType;
import com.brunoSantos.wallet_app.wallet.domain.Wallet;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class TransactionResponseTest {

    @Test
    void should_map_imported_sell_with_distinct_registration_and_effective_dates() {
        var transaction = Transaction.builder()
                .id(42L)
                .wallet(Wallet.builder().name("Principal").build())
                .asset(Asset.builder().ticker("PETR4").name("Petrobras").build())
                .type(TransactionType.SELL)
                .quantity(new BigDecimal("1.500000000000"))
                .price(new BigDecimal("38.75000000"))
                .date(LocalDate.of(2026, 11, 14))
                .dataTransaction(LocalDate.of(2026, 10, 30))
                .importIdentity("existing-import-identity")
                .build();

        var response = TransactionResponse.fromEntity(transaction);

        assertThat(response.id()).isEqualTo(42L);
        assertThat(response.type()).isEqualTo(TransactionType.SELL);
        assertThat(response.ticker()).isEqualTo("PETR4");
        assertThat(response.transactionDate()).isEqualTo(LocalDate.of(2026, 10, 30));
        assertThat(response.date()).isEqualTo(LocalDate.of(2026, 11, 14));
        assertThat(response.nameWallet()).isEqualTo("Principal");
        assertThat(response.nameAsset()).isEqualTo("Petrobras");
        assertThat(response.quantity()).isEqualByComparingTo("1.5");
        assertThat(response.price()).isEqualByComparingTo("38.75");
    }
}
