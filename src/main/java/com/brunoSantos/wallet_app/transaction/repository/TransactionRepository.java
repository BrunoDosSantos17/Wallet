package com.brunoSantos.wallet_app.transaction.repository;

import com.brunoSantos.wallet_app.transaction.domain.Transaction;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.LocalDate;
import java.util.Optional;
import java.util.List;

public interface TransactionRepository  extends JpaRepository<Transaction, Long>, JpaSpecificationExecutor<Transaction> {
    @Override
    @EntityGraph(attributePaths = {"wallet", "asset"})
    Page<Transaction> findAll(Specification<Transaction> specification, Pageable pageable);

    Optional<Transaction> findByWalletIdAndImportIdentity(Long walletId, String importIdentity);

    @Query("select max(t.dataTransaction) from Transaction t where t.wallet.id = :walletId and t.asset.ticker = :ticker")
    LocalDate findLatestDate(@Param("walletId") Long walletId, @Param("ticker") String ticker);

    List<Transaction> findByWalletIdAndAssetTickerOrderByDataTransactionAscIdAsc(Long walletId, String ticker);
}
