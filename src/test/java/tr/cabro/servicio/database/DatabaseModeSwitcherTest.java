package tr.cabro.servicio.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tr.cabro.servicio.database.DatabaseModeSwitcher.Probe;
import tr.cabro.servicio.database.DatabaseModeSwitcher.TableState;
import tr.cabro.servicio.model.enums.DatabaseMode;
import tr.cabro.servicio.settings.AppConfig;

import java.net.URI;
import java.sql.Connection;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Bağlantı testi (Ayarlar &gt; Veritabanı): sunucunun boş, Servicio'ya ait, yabancı ya da ulaşılamaz oluşu. */
class DatabaseModeSwitcherTest {

    /** Test veritabanının JDBC adresinden bağlantı ayarı kurar; şifre düz verilir (CryptoUtil uygulama örneği ister). */
    private static AppConfig.Database config(String jdbcUrl, int portOverride) {
        URI uri = URI.create(jdbcUrl.substring("jdbc:".length()));
        String query = uri.getQuery();
        String pw = query.replaceAll(".*password=([^&]*).*", "$1");
        String user = query.replaceAll(".*user=([^&]*).*", "$1");
        AppConfig.Database cfg = new AppConfig.Database() {
            @Override
            public String password() {
                return pw;
            }
        };
        cfg.setMode(DatabaseMode.REMOTE);
        cfg.setHost(uri.getHost());
        cfg.setPort(portOverride > 0 ? portOverride : uri.getPort());
        cfg.setDatabase(uri.getPath().substring(1));
        cfg.setUser(user);
        cfg.setSslMode("disable");
        return cfg;
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SERVICIO_PG_URL", matches = ".+")
    void bosSunucuEmptyDoner() throws Exception {
        try (PostgresTestDb db = new PostgresTestDb()) {
            Probe p = DatabaseModeSwitcher.probe(config(db.url, 0));
            assertThat(p.state()).isEqualTo(TableState.EMPTY);
            assertThat(p.schemaVersion()).isNull();
            assertThat(p.hasData()).isFalse();
            assertThat(p.serverVersion()).isNotBlank();
            assertThat(p.bundledVersion()).isGreaterThanOrEqualTo(30);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SERVICIO_PG_URL", matches = ".+")
    void servicioSemasiVeVeriDurumuOkunur() throws Exception {
        try (PostgresTestDb db = new PostgresTestDb()) {
            db.migrate();
            Probe p = DatabaseModeSwitcher.probe(config(db.url, 0));
            assertThat(p.state()).isEqualTo(TableState.SERVICIO);
            assertThat(p.schemaVersion()).isEqualTo(p.bundledVersion());
            assertThat(p.serverIsNewer()).isFalse();
            assertThat(p.hasData()).isFalse();

            try (Connection c = db.connect(); Statement st = c.createStatement()) {
                st.execute("INSERT INTO customers (first_name, last_name, phone_number_1) VALUES ('A', 'B', '5')");
            }
            assertThat(DatabaseModeSwitcher.probe(config(db.url, 0)).hasData()).isTrue();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SERVICIO_PG_URL", matches = ".+")
    void yabanciVeritabaniForeignDoner() throws Exception {
        try (PostgresTestDb db = new PostgresTestDb()) {
            try (Connection c = db.connect(); Statement st = c.createStatement()) {
                st.execute("CREATE TABLE baska_uygulama_tablosu (id INT)");
            }
            Probe p = DatabaseModeSwitcher.probe(config(db.url, 0));
            assertThat(p.state()).isEqualTo(TableState.FOREIGN);
            assertThat(p.hasData()).isFalse();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SERVICIO_PG_URL", matches = ".+")
    void ulasilamayanSunucuAnlasilirHataVerir() throws Exception {
        try (PostgresTestDb db = new PostgresTestDb()) {
            AppConfig.Database cfg = config(db.url, 1); // kimsenin dinlemediği port
            assertThatThrownBy(() -> DatabaseModeSwitcher.probe(cfg))
                    .isInstanceOf(RemoteDatabaseUnavailableException.class)
                    .hasMessageContaining("bağlanılamadı");
        }
    }
}
