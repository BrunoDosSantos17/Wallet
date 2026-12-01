package com.brunoSantos.wallet_app.transaction.repository;

import com.brunoSantos.wallet_app.transaction.domain.Transaction;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.LocalDate;
import java.util.Optional;
import java.util.List;

public interface TransactionRepository  extends JpaRepository<Transaction, Long> {
    @EntityGraph(attributePaths = {"wallet", "asset"})
    @Query(value = """
            select t from Transaction t where t.wallet.id = :walletId
            order by t.dataTransaction desc nulls last, t.id desc
            """, countQuery = "select count(t) from Transaction t where t.wallet.id = :walletId")
    Page<Transaction> findHistory(@Param("walletId") Long walletId, Pageable pageable);

    Optional<Transaction> findByWalletIdAndImportIdentity(Long walletId, String importIdentity);

    @Query("select max(t.dataTransaction) from Transaction t where t.wallet.id = :walletId and t.asset.ticker = :ticker")
    LocalDate findLatestDate(@Param("walletId") Long walletId, @Param("ticker") String ticker);

    List<Transaction> findByWalletIdAndAssetTickerOrderByDataTransactionAscIdAsc(Long walletId, String ticker);
}
