package com.brunoSantos.wallet_app.asset.service;

import com.brunoSantos.wallet_app.shared.testing.IsolatedPostgres;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariables;
import java.sql.DriverManager;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariables({
    @EnabledIfEnvironmentVariable(named="C3_TEST_DB_URL",matches="jdbc:postgresql:.*"),
    @EnabledIfEnvironmentVariable(named="DB_PASSWORD",matches=".+")
})
class AssetQuoteMigrationPostgresTest {
    @Test void v7_preserves_raw_legacy_price_without_inventing_its_currency() throws Exception {
        String url=IsolatedPostgres.url(), user=System.getenv().getOrDefault("C3_TEST_DB_USER","proposaldb"), password=System.getenv("DB_PASSWORD");
        String schema="quote_test_"+UUID.randomUUID().toString().replace("-","");
        try {
            Flyway.configure().dataSource(url,user,password).schemas(schema).defaultSchema(schema).target("6").load().migrate();
            try(var c=DriverManager.getConnection(url,user,password);var sql=c.createStatement()) {
                sql.execute("set search_path to \""+schema+"\"");
                sql.execute("insert into asset(ticker,type,current_price) values('UNKNOWN','STOCK',123.45)");
            }
            var flyway=Flyway.configure().dataSource(url,user,password).schemas(schema).defaultSchema(schema).target("7").load();
            assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);flyway.validate();
            try(var c=DriverManager.getConnection(url,user,password);var sql=c.createStatement()) {
                sql.execute("set search_path to \""+schema+"\"");
                try(var rows=sql.executeQuery("select current_price,quote_currency from asset where ticker='UNKNOWN'")) {
                    assertThat(rows.next()).isTrue();assertThat(rows.getBigDecimal(1)).isEqualByComparingTo("123.45");
                    assertThat(rows.getString(2)).isNull();
                }
            }
        } finally {
            try(var c=DriverManager.getConnection(url,user,password);var sql=c.createStatement()) {
                sql.execute("drop schema if exists \""+schema+"\" cascade");
            }
        }
    }
}
