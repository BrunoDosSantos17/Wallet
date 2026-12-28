package com.brunoSantos.wallet_app.transaction.service;

import com.brunoSantos.wallet_app.shared.testing.IsolatedPostgres;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariables;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariables({
        @EnabledIfEnvironmentVariable(named = "C3_TEST_DB_URL", matches = "jdbc:postgresql:.*"),
        @EnabledIfEnvironmentVariable(named = "DB_PASSWORD", matches = ".+")
})
class FlywaySchemaPostgresTest {
    @Test
    void creates_schema_once_and_validates_checksum() throws Exception {
        String url = IsolatedPostgres.url(), user = System.getenv().getOrDefault("C3_TEST_DB_USER", "proposaldb"), password = System.getenv("DB_PASSWORD");
        String schema = "flyway_test_" + UUID.randomUUID().toString().replace("-", "");
        var flyway = Flyway.configure().dataSource(url, user, password).schemas(schema).defaultSchema(schema).load();
        try {
            assertThat(flyway.migrate().migrationsExecuted).isEqualTo(8);
            assertThat(flyway.migrate().migrationsExecuted).isZero();
            flyway.validate();
            try (var c = DriverManager.getConnection(url, user, password); var sql = c.createStatement()) {
                sql.execute("SET search_path TO \"" + schema + "\"");
                sql.execute("insert into wallet(id,name) values (1,'test')");
                sql.execute("insert into asset(ticker) values ('T1')");
                sql.execute("insert into asset_position(id,wallet_id,asset_ticker,version) values (1,1,'T1',0)");
                assertThatThrownBy(() -> sql.execute("insert into asset_position(id,wallet_id,asset_ticker,version) values (2,1,'T1',0)"))
                        .hasMessageContaining("uk_asset_position_wallet_asset");
                try (var rows = sql.executeQuery("select numeric_precision,numeric_scale from information_schema.columns where table_schema=current_schema() and table_name='asset_position' and column_name='quantity'")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getInt(1)).isEqualTo(38);
                    assertThat(rows.getInt(2)).isEqualTo(12);
                }
                sql.execute("insert into dividendo_recebido(id_asset_position,valor_dividendo,tipo_provento,data_pagamento,identificador_origem) values (1,0.12345678,'JCP','2024-01-01','evento-1')");
                assertThatThrownBy(() -> sql.execute("insert into dividendo_recebido(id_asset_position,valor_dividendo,tipo_provento,data_pagamento,identificador_origem) values (1,1,'JCP','2024-01-01','evento-1')"))
                        .hasMessageContaining("uk_dividendo_position_origem");
                sql.execute("insert into \"transaction\"(wallet_id,import_identity) values (1,'abc')");
                assertThatThrownBy(() -> sql.execute("insert into \"transaction\"(wallet_id,import_identity) values (1,'abc')"))
                        .hasMessageContaining("uk_transaction_wallet_import_identity");
                sql.execute("update flyway_schema_history set checksum = checksum + 1 where version = '1'");
            }
            assertThatThrownBy(flyway::validate).hasMessageContaining("checksum mismatch");
        } finally { drop(url, user, password, schema); }
    }
    @Test
    void upgrades_v4_without_losing_existing_data() throws Exception {
        String url = IsolatedPostgres.url(), user = System.getenv().getOrDefault("C3_TEST_DB_USER", "proposaldb"), password = System.getenv("DB_PASSWORD");
        String schema = "flyway_upgrade_" + UUID.randomUUID().toString().replace("-", "");
        try {
            Flyway.configure().dataSource(url,user,password).schemas(schema).defaultSchema(schema).target("4").load().migrate();
            try (var c = DriverManager.getConnection(url,user,password); var sql=c.createStatement()) {
                sql.execute("set search_path to \"" + schema + "\"");
                sql.execute("insert into wallet(id,name) values (1,'test')");
                sql.execute("insert into asset(ticker) values ('T1')");
                sql.execute("insert into asset_position(id,wallet_id,asset_ticker,version) values (1,1,'T1',0)");
                sql.execute("insert into dividendo_recebido(id_asset_position,valor_dividendo,tipo_provento,data_pagamento) values (1,1,'JCP',current_date)");
            }
            assertThat(Flyway.configure().dataSource(url,user,password).schemas(schema).defaultSchema(schema).target("7").load().migrate().migrationsExecuted).isEqualTo(3);
            try (var c = DriverManager.getConnection(url,user,password); var sql=c.createStatement()) {
                sql.execute("set search_path to \"" + schema + "\"");
                try (var rows=sql.executeQuery("select count(*) from dividendo_recebido")) { assertThat(rows.next()).isTrue(); assertThat(rows.getInt(1)).isEqualTo(1); }
                assertThatThrownBy(() -> sql.execute("delete from asset_position where id=1")).isInstanceOf(java.sql.SQLException.class);
            }
        } finally { drop(url, user, password, schema); }
    }
    @Test
    void v8_preserves_valid_legacy_spellings_and_indexes_the_normalized_key() throws Exception {
        checkV8(false);
    }

    @Test
    void v8_rejects_colliding_legacy_names_without_changes_to_rows_or_schema() throws Exception {
        checkV8(true);
    }

    private void checkV8(boolean hasCollision) throws Exception {
        String url = IsolatedPostgres.url(), user = System.getenv().getOrDefault("C3_TEST_DB_USER", "proposaldb"),
                password = System.getenv("DB_PASSWORD");
        String schema = "wallet_name_test_" + UUID.randomUUID().toString().replace("-", "");
        try {
            Flyway.configure().dataSource(url, user, password).schemas(schema).defaultSchema(schema)
                    .target("7").load().migrate();
            var flyway = Flyway.configure().dataSource(url, user, password).schemas(schema).defaultSchema(schema).load();
            try (var connection = DriverManager.getConnection(url, user, password);
                 var sql = connection.createStatement()) {
                sql.execute("set search_path to \"" + schema + "\"");
                sql.execute("insert into wallet(name) values (U&'\\00A0 Café\\2003'), ('Cafe'), (U&'\\00A0Σ')");
                if (hasCollision) sql.execute("insert into wallet(name) values (U&'ς\\202F')");
                var original = walletRows(sql);
                if (hasCollision) {
                    assertThatThrownBy(flyway::migrate).hasMessageContaining("uk_wallet_name_normalized")
                            .rootCause().isInstanceOfSatisfying(SQLException.class,
                                    error -> assertThat(error.getSQLState()).isEqualTo("23505"));
                    assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("7");
                } else {
                    assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
                    flyway.validate();
                    for (String duplicate : List.of("CAFÉ", "ς")) {
                        assertThatThrownBy(() -> sql.execute("insert into wallet(name) values (U&'\\0009" + duplicate + "')"))
                                .isInstanceOfSatisfying(SQLException.class, error -> {
                                    assertThat(error.getSQLState()).isEqualTo("23505");
                                    assertThat(error.getMessage()).contains("uk_wallet_name_normalized");
                                });
                    }
                }
                assertThat(walletRows(sql)).isEqualTo(original);
                try (var rows = sql.executeQuery("select count(*) from pg_indexes where schemaname = current_schema()"
                        + " and indexname = 'uk_wallet_name_normalized'")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getInt(1)).isEqualTo(hasCollision ? 0 : 1);
                }
                try (var rows = sql.executeQuery("select count(*) from flyway_schema_history where version = '8'")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getInt(1)).isEqualTo(hasCollision ? 0 : 1);
                }
                try (var rows = sql.executeQuery("""
                        select count(*) from pg_collation c
                        join pg_namespace n on n.oid = c.collnamespace
                        where n.nspname = current_schema() and c.collname = 'wallet_name_case_insensitive'
                            and c.collprovider = 'i' and not c.collisdeterministic
                        """)) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getInt(1)).isEqualTo(hasCollision ? 0 : 1);
                }
            }
        } finally { drop(url, user, password, schema); }
    }

    private List<String> walletRows(Statement sql) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (var result = sql.executeQuery("select id, name from wallet order by id")) {
            while (result.next()) rows.add(result.getLong("id") + ":" + result.getString("name"));
        }
        return rows;
    }

    private void drop(String url, String user, String password, String schema) throws Exception {
        try (var c=DriverManager.getConnection(url,user,password); var sql=c.createStatement()) { sql.execute("drop schema if exists \"" + schema + "\" cascade"); }
    }
}
