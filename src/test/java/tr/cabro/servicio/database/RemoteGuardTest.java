package tr.cabro.servicio.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Uzak mod korumaları: yabancı veritabanı reddi, yeni şema kilidi, iki lehçede şema sürümü okuma. */
class RemoteGuardTest {

    @TempDir
    Path tempDir;

    @Test
    void sqliteSemaSurumuOkunur() {
        String url = "jdbc:sqlite:" + tempDir.resolve("v.db");
        Flyway.configure().dataSource(url, null, null).locations("classpath:db/migration")
                .baselineOnMigrate(true).load().migrate();
        try (HikariDataSource ds = new HikariDataSource(cfg(url))) {
            assertThat(DatabaseManager.appliedSchemaVersion(ds)).isEqualTo(30);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SERVICIO_PG_URL", matches = ".+")
    void bosVeritabaniKabulEdilir() throws Exception {
        try (PostgresTestDb db = new PostgresTestDb(); Connection c = db.connect()) {
            assertThatCode(() -> DatabaseManager.checkRemoteIsServicio(c)).doesNotThrowAnyException();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SERVICIO_PG_URL", matches = ".+")
    void baskaUygulamaninVeritabaniReddedilir() throws Exception {
        try (PostgresTestDb db = new PostgresTestDb(); Connection c = db.connect()) {
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE baska_uygulama_tablosu (id INT)");
            }
            assertThatThrownBy(() -> DatabaseManager.checkRemoteIsServicio(c))
                    .isInstanceOf(RemoteDatabaseRejectedException.class)
                    .hasMessage("Bu veritabanı boş değil ve Servicio'ya ait değil.")
                    .extracting(e -> ((RemoteDatabaseRejectedException) e).getReason())
                    .isEqualTo(RemoteDatabaseRejectedException.Reason.NOT_SERVICIO);

            // Üretimdeki Flyway ayarıyla (baselineOnMigrate kapalı) migration da başlamamalı
            assertThatThrownBy(db::migrate).hasMessageContaining("non-empty");
            try (Statement st = c.createStatement(); var rs = st.executeQuery(
                    "SELECT COUNT(*) FROM information_schema.tables WHERE table_name = 'work_orders'")) {
                rs.next();
                assertThat(rs.getInt(1)).isZero();
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SERVICIO_PG_URL", matches = ".+")
    void servicioVeritabaniKabulEdilir() throws Exception {
        try (PostgresTestDb db = new PostgresTestDb()) {
            db.migrate();
            try (Connection c = db.connect()) {
                assertThatCode(() -> DatabaseManager.checkRemoteIsServicio(c)).doesNotThrowAnyException();
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SERVICIO_PG_URL", matches = ".+")
    void sunucuSemasiDahaYeniyseReddedilir() throws Exception {
        try (PostgresTestDb db = new PostgresTestDb()) {
            db.migrate();
            try (HikariDataSource ds = new HikariDataSource(cfg(db.url));
                 Connection c = ds.getConnection(); Statement st = c.createStatement()) {
                assertThat(DatabaseManager.appliedSchemaVersion(ds)).isEqualTo(30);
                assertThatCode(() -> DatabaseManager.checkRemoteSchemaNotNewer(ds, "30")).doesNotThrowAnyException();

                // Daha yeni bir istemcinin uyguladığı migration'ı taklit et
                st.execute("INSERT INTO flyway_schema_history (installed_rank, version, description, type, script, "
                        + "checksum, installed_by, execution_time, success) "
                        + "VALUES (99, '31', 'gelecek', 'SQL', 'V31__gelecek.sql', 1, 'test', 1, TRUE)");
                assertThat(DatabaseManager.appliedSchemaVersion(ds)).isEqualTo(31);
                assertThatThrownBy(() -> DatabaseManager.checkRemoteSchemaNotNewer(ds, "30"))
                        .isInstanceOf(RemoteDatabaseRejectedException.class)
                        .hasMessageContaining("daha yeni bir Servicio sürümüyle güncellenmiş")
                        .extracting(e -> ((RemoteDatabaseRejectedException) e).getReason())
                        .isEqualTo(RemoteDatabaseRejectedException.Reason.SCHEMA_TOO_NEW);
            }
        }
    }

    @Test
    void ulasilamayanSunucuAyirtEdilebilirHataVerir() {
        var db = new tr.cabro.servicio.settings.AppConfig.Database();
        db.setHost("127.0.0.1");
        db.setPort(1); // dinleyen yok
        db.setUser("x");
        HikariConfig c = RemoteDatabase.hikariConfig(db);
        c.setInitializationFailTimeout(1);
        c.setConnectionTimeout(1000); // Hikari alt sınırı
        assertThatThrownBy(() -> new HikariDataSource(c)).isInstanceOf(RuntimeException.class);
    }

    private static HikariConfig cfg(String url) {
        HikariConfig c = new HikariConfig();
        c.setJdbcUrl(url);
        c.setMaximumPoolSize(2);
        return c;
    }
}
