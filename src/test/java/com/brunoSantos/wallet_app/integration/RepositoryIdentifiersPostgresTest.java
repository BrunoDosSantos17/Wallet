package com.brunoSantos.wallet_app.integration;

import com.brunoSantos.wallet_app.asset.domain.Asset;
import com.brunoSantos.wallet_app.asset.repository.AssetRepository;
import com.brunoSantos.wallet_app.position.domain.AssetPosition;
import com.brunoSantos.wallet_app.position.repository.AssetPositionRepository;
import com.brunoSantos.wallet_app.shared.testing.IsolatedPostgres;
import com.brunoSantos.wallet_app.transaction.domain.Transaction;
import com.brunoSantos.wallet_app.transaction.domain.TransactionType;
import com.brunoSantos.wallet_app.transaction.repository.TransactionRepository;
import com.brunoSantos.wallet_app.wallet.domain.Wallet;
import com.brunoSantos.wallet_app.wallet.repository.WalletRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariables;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = "spring.flyway.enabled=true")
@Transactional
@EnabledIfEnvironmentVariables({
        @EnabledIfEnvironmentVariable(named = "C3_TEST_DB_URL", matches = "jdbc:postgresql:.*"),
        @EnabledIfEnvironmentVariable(named = "DB_PASSWORD", matches = ".+")
})
class RepositoryIdentifiersPostgresTest {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", IsolatedPostgres::url);
        registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("C3_TEST_DB_USER", "proposaldb"));
        registry.add("spring.datasource.password", () -> System.getenv("DB_PASSWORD"));
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("brapi.token", () -> "test-token-not-used");
    }

    @Autowired AssetRepository assets;
    @Autowired AssetPositionRepository positions;
    @Autowired TransactionRepository transactions;
    @Autowired WalletRepository wallets;
    @Autowired EntityManager entityManager;

    @Test
    void asset_crud_uses_string_ticker() {
        String ticker = saveAsset().getTicker();
        flushAndClear();

        assertThat(assets.existsById(ticker)).isTrue();
        assertThat(assets.findById(ticker)).hasValueSatisfying(asset -> {
            assertThat(asset.getTicker()).isEqualTo(ticker);
            assertThat(asset.getName()).isEqualTo("R2 asset");
        });

        assets.deleteById(ticker);
        flushAndClear();
        assertThat(assets.existsById(ticker)).isFalse();
        assertThat(assets.findById(ticker)).isEmpty();
    }

    @Test
    void position_crud_uses_generated_long_id() {
        var asset = saveAsset();
        var wallet = saveWallet();
        Long id = savePosition(wallet, asset).getId();
        assertThat(id).isPositive();
        flushAndClear();

        assertThat(positions.existsById(id)).isTrue();
        assertThat(positions.findById(id)).hasValueSatisfying(position -> {
            assertThat(position.getWallet().getId()).isEqualTo(wallet.getId());
            assertThat(position.getAsset().getTicker()).isEqualTo(asset.getTicker());
            assertThat(position.getQuantity()).isEqualByComparingTo("2");
        });

        positions.deleteById(id);
        flushAndClear();
        assertThat(positions.existsById(id)).isFalse();
        assertThat(positions.findById(id)).isEmpty();
        assertThat(assets.existsById(asset.getTicker())).isTrue();
        assertThat(wallets.existsById(wallet.getId())).isTrue();
    }

    @Test
    void transaction_crud_uses_generated_long_id() {
        var asset = saveAsset();
        var wallet = saveWallet();
        Long id = saveTransaction(wallet, asset).getId();
        assertThat(id).isPositive();
        flushAndClear();

        assertThat(transactions.existsById(id)).isTrue();
        assertThat(transactions.findById(id)).hasValueSatisfying(transaction -> {
            assertThat(transaction.getWallet().getId()).isEqualTo(wallet.getId());
            assertThat(transaction.getAsset().getTicker()).isEqualTo(asset.getTicker());
            assertThat(transaction.getType()).isEqualTo(TransactionType.BUY);
            assertThat(transaction.getPrice()).isEqualByComparingTo("10");
        });

        transactions.deleteById(id);
        flushAndClear();
        assertThat(transactions.existsById(id)).isFalse();
        assertThat(transactions.findById(id)).isEmpty();
        assertThat(assets.existsById(asset.getTicker())).isTrue();
        assertThat(wallets.existsById(wallet.getId())).isTrue();
    }

    @Test
    void foreign_key_rejects_deleting_asset_referenced_by_position() {
        var asset = saveAsset();
        savePosition(saveWallet(), asset);
        flushAndClear();

        assertAssetDeletionViolatesForeignKey(asset.getTicker());
    }

    @Test
    void foreign_key_rejects_deleting_asset_referenced_by_transaction() {
        var asset = saveAsset();
        saveTransaction(saveWallet(), asset);
        flushAndClear();

        assertAssetDeletionViolatesForeignKey(asset.getTicker());
    }

    private Asset saveAsset() {
        return assets.save(Asset.builder().ticker("R2" + UUID.randomUUID()).name("R2 asset").build());
    }

    private Wallet saveWallet() {
        return wallets.save(Wallet.builder().name("R2 wallet").build());
    }

    private AssetPosition savePosition(Wallet wallet, Asset asset) {
        return positions.save(AssetPosition.builder().wallet(wallet).asset(asset)
                .quantity(new BigDecimal("2")).averagePrice(BigDecimal.TEN).build());
    }

    private Transaction saveTransaction(Wallet wallet, Asset asset) {
        return transactions.save(Transaction.builder().wallet(wallet).asset(asset)
                .type(TransactionType.BUY).quantity(new BigDecimal("2")).price(BigDecimal.TEN).build());
    }

    private void flushAndClear() {
        entityManager.flush();
        entityManager.clear();
    }

    private void assertAssetDeletionViolatesForeignKey(String ticker) {
        assertThatThrownBy(() -> {
            assets.deleteById(ticker);
            assets.flush();
        }).isInstanceOf(DataIntegrityViolationException.class)
                .rootCause().isInstanceOfSatisfying(SQLException.class,
                        sql -> assertThat(sql.getSQLState()).isEqualTo("23503"));
        // PostgreSQL aborts this test transaction; Spring rolls it back.
    }
}
