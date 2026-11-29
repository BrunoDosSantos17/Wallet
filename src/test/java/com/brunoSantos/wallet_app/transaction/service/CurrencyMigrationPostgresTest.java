package com.brunoSantos.wallet_app.transaction.service;

import com.brunoSantos.wallet_app.shared.testing.IsolatedPostgres;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariables;
import java.sql.DriverManager;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

/** Requires an explicitly supplied disposable wallet_test database; never default datasource. */
@EnabledIfEnvironmentVariables({
    @EnabledIfEnvironmentVariable(named="C3_TEST_DB_URL",matches="jdbc:postgresql:.*"),
    @EnabledIfEnvironmentVariable(named="DB_PASSWORD",matches=".+")
})
class CurrencyMigrationPostgresTest {
    @Test void upgrades_v5_preserves_unknown_legacy_and_exact_rate_and_rejects_invalid_currency() throws Exception {
        String url=IsolatedPostgres.url(), user=System.getenv().getOrDefault("C3_TEST_DB_USER","proposaldb"), password=System.getenv("DB_PASSWORD");
        String schema="currency_test_"+UUID.randomUUID().toString().replace("-","");
        try {
            Flyway.configure().dataSource(url,user,password).schemas(schema).defaultSchema(schema).target("5").load().migrate();
            try(var c=DriverManager.getConnection(url,user,password);var sql=c.createStatement()) {
                sql.execute("set search_path to \""+schema+"\"");
                sql.execute("insert into wallet(id,name) values(1,'test')");
                sql.execute("insert into asset(ticker) values('TEST')");
                sql.execute("insert into asset_position(id,wallet_id,asset_ticker,version,quantity,average_price) values(1,1,'TEST',0,1,1.12345678)");
                sql.execute("insert into \"transaction\"(wallet_id,asset_ticker,quantity,price) values(1,'TEST',1,1.12345678)");
            }
            var flyway=Flyway.configure().dataSource(url,user,password).schemas(schema).defaultSchema(schema).target("6").load();
            assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1); flyway.validate();
            try(var c=DriverManager.getConnection(url,user,password);var sql=c.createStatement()) {
                sql.execute("set search_path to \""+schema+"\"");
                try(var rows=sql.executeQuery("select currency,original_currency,original_price,exchange_rate,price from \"transaction\"")) {
                    assertThat(rows.next()).isTrue();
                    for(int i=1;i<=4;i++) assertThat(rows.getObject(i)).isNull();
                    assertThat(rows.getBigDecimal(5)).isEqualByComparingTo("1.12345678");
                }
                sql.execute("update \"transaction\" set currency='BRL',original_currency='USD',original_price=10.25,exchange_rate=5.123456789123456789,price=52.51543209");
                try(var rows=sql.executeQuery("select exchange_rate from \"transaction\"")) {
                    assertThat(rows.next()).isTrue();assertThat(rows.getBigDecimal(1)).isEqualByComparingTo("5.123456789123456789");
                }
                assertThatThrownBy(()->sql.execute("update asset_position set currency='EUR'")).isInstanceOf(java.sql.SQLException.class);
                assertThatThrownBy(()->sql.execute("update \"transaction\" set exchange_rate=0")).isInstanceOf(java.sql.SQLException.class);
            }
        } finally {
            try(var c=DriverManager.getConnection(url,user,password);var sql=c.createStatement()) {
                sql.execute("drop schema if exists \""+schema+"\" cascade");
            }
        }
    }
}
