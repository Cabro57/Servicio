package tr.cabro.servicio.database;

import org.flywaydb.core.Flyway;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.sqlobject.statement.SqlBatch;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import tr.cabro.servicio.database.repository.AppSettingRepository;
import tr.cabro.servicio.database.repository.CustomerRepository;
import tr.cabro.servicio.database.repository.UserRepository;
import tr.cabro.servicio.license.LicenseReadOnlyException;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Lisans salt okunurken hiçbir kayıt yolu açık kalmamalı, okuma da hiç engellenmemeli. */
class WriteGuardTest {

    @TempDir
    Path dir;

    @Test
    void butunRepositorySorgulariDogruSiniflanir() throws Exception {
        File folder = new File(UserRepository.class.getResource("UserRepository.class").toURI()).getParentFile();
        int writes = 0, reads = 0;
        for (String file : folder.list((d, n) -> n.endsWith("Repository.class"))) {
            Class<?> repository = Class.forName(UserRepository.class.getPackageName() + "." + file.replace(".class", ""));
            boolean open = repository == UserRepository.class || repository == AppSettingRepository.class;
            for (Method m : repository.getDeclaredMethods()) {
                String name = repository.getSimpleName() + "." + m.getName();
                SqlUpdate update = m.getAnnotation(SqlUpdate.class);
                SqlBatch batch = m.getAnnotation(SqlBatch.class);
                SqlQuery query = m.getAnnotation(SqlQuery.class);
                if (update != null || batch != null) {
                    boolean purge = name.equals("DeviceAccessCredentialRepository.purge");
                    assertThat(WriteGuard.blocks(update != null ? update.value() : batch.value())).as(name).isEqualTo(!open && !purge);
                    writes++;
                }
                if (query != null) {
                    assertThat(WriteGuard.blocks(query.value())).as(name).isFalse();
                    reads++;
                }
            }
        }
        assertThat(writes).isGreaterThan(80);
        assertThat(reads).isGreaterThan(80);
    }

    @Test
    void yazmaninBaskaYazimlariDaYakalanir() {
        for (String sql : new String[]{"  insert into parts VALUES (1)", "/* x */ UPDATE parts SET a=1", "-- not\nDELETE FROM parts",
                "WITH x AS (SELECT 1) UPDATE parts SET a = 1", "WITH d AS (DELETE FROM parts RETURNING *) SELECT * FROM d",
                "REPLACE INTO parts VALUES (1)", "MERGE INTO parts USING x ON 1=1", "TRUNCATE parts", "DROP TABLE users", "ALTER TABLE users ADD a",
                "INSERT INTO users_backup VALUES (1)", "UPDATE device_access_credentials SET secret_encrypted = :secret"}) {
            assertThat(WriteGuard.blocks(sql)).as(sql).isTrue();
        }
        for (String sql : new String[]{"SELECT * FROM parts FOR UPDATE", "WITH x AS (SELECT updated_at FROM parts) SELECT * FROM x",
                "(SELECT 1)", "UPDATE users SET password = 1", "INSERT INTO app_settings (a) VALUES (1) ON CONFLICT (a) DO UPDATE SET a = 1"}) {
            assertThat(WriteGuard.blocks(sql)).as(sql).isFalse();
        }
    }

    @Test
    void sqliteSaltOkunurkenYazmazAmaOkur() {
        String url = "jdbc:sqlite:" + dir.resolve("t.db").toAbsolutePath();
        Flyway.configure().dataSource(url, null, null).locations("classpath:db/migration").baselineOnMigrate(true).load().migrate();
        check(url, SqlDialect.SQLITE);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SERVICIO_PG_URL", matches = ".+")
    void postgresSaltOkunurkenYazmazAmaOkur() throws Exception {
        try (PostgresTestDb db = new PostgresTestDb()) {
            db.migrate();
            check(db.url, SqlDialect.POSTGRESQL);
        }
    }

    private static void check(String url, SqlDialect dialect) {
        AtomicBoolean writable = new AtomicBoolean(true);
        Jdbi jdbi = DatabaseManager.configureJdbi(Jdbi.create(() -> {
            var c = DriverManager.getConnection(url);
            return writable.get() ? c : WriteGuard.readOnly(c);
        }), dialect);
        String insert = "INSERT INTO customers (customer_type, first_name, last_name, phone_number_1) VALUES ('BIREYSEL', 'Ayşe', 'Yılmaz', '+905551112233')";
        jdbi.useHandle(h -> h.execute(insert));

        writable.set(false);
        assertThatThrownBy(() -> jdbi.useHandle(h -> h.execute(insert))).isInstanceOf(LicenseReadOnlyException.class);
        assertThatThrownBy(() -> jdbi.useHandle(h -> h.createBatch().add(insert).execute())).isInstanceOf(LicenseReadOnlyException.class);
        assertThatThrownBy(() -> jdbi.useTransaction(h -> {
            h.attach(AppSettingRepository.class).upsert("yarim", "1");
            h.execute(insert);
        })).isInstanceOf(LicenseReadOnlyException.class);
        assertThatThrownBy(() -> jdbi.onDemand(CustomerRepository.class).delete(1L)).isInstanceOf(LicenseReadOnlyException.class);

        // Okuma, lisans kodu ve giriş çalışır; yarıda kesilen işlem geri alınmıştır
        int customers = jdbi.withHandle(h -> h.createQuery("SELECT COUNT(*) FROM customers").mapTo(Integer.class).one());
        assertThat(customers).isEqualTo(1);
        AppSettingRepository settings = jdbi.onDemand(AppSettingRepository.class);
        settings.upsert("license.code", "SRV-1");
        assertThat(settings.findAll()).containsEntry("license.code", "SRV-1").doesNotContainKey("yarim");
        assertThat(jdbi.onDemand(UserRepository.class).findAll()).isEmpty();
        assertThat(jdbi.onDemand(CustomerRepository.class).findById(1L)).isPresent();

        writable.set(true); // lisans girilince yeniden başlatmadan yazılabilir
        jdbi.useHandle(h -> h.execute(insert));
    }
}
