package tr.cabro.servicio.database;

import org.junit.jupiter.api.Test;
import tr.cabro.servicio.model.enums.DatabaseMode;
import tr.cabro.servicio.settings.AppConfig;

import static org.assertj.core.api.Assertions.assertThat;

class SqlDialectTest {

    @Test
    void moddenLehceyeEslenir() {
        assertThat(SqlDialect.of(DatabaseMode.LOCAL)).isEqualTo(SqlDialect.SQLITE);
        assertThat(SqlDialect.of(DatabaseMode.REMOTE)).isEqualTo(SqlDialect.POSTGRESQL);
        assertThat(SqlDialect.SQLITE.migrationDir()).isEqualTo("db/migration");
        assertThat(SqlDialect.POSTGRESQL.migrationDir()).isEqualTo("db/migration-postgresql");
    }

    @Test
    void jdbcAdresiOlusturulur() {
        AppConfig.Database db = new AppConfig.Database();
        db.setHost("192.168.1.10");
        db.setPort(55432);
        db.setDatabase("servicio db");
        db.setSslMode("require");
        assertThat(RemoteDatabase.jdbcUrl(db)).isEqualTo(
                "jdbc:postgresql://192.168.1.10:55432/servicio%20db?stringtype=unspecified&ApplicationName=Servicio&sslmode=require");

        db.setSslMode("gecersiz");
        assertThat(RemoteDatabase.jdbcUrl(db)).endsWith("sslmode=prefer");
    }
}
