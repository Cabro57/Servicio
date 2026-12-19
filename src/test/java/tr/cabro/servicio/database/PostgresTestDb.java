package tr.cabro.servicio.database;

import org.flywaydb.core.Flyway;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Her test sınıfı için SERVICIO_PG_URL sunucusunda geçici, boş bir veritabanı açar ve kapanışta siler.
 * Ortam değişkeni, CREATE DATABASE yetkisi olan bir kullanıcıyla verilmelidir.
 */
final class PostgresTestDb implements AutoCloseable {

    private static final Pattern URL = Pattern.compile("^(jdbc:postgresql://[^/]+/)([^?]+)(.*)$");

    private final String adminUrl;
    private final String name;
    final String url;

    PostgresTestDb() throws SQLException {
        String base = System.getenv("SERVICIO_PG_URL");
        Matcher m = URL.matcher(base);
        if (!m.matches()) throw new IllegalStateException("SERVICIO_PG_URL biçimi geçersiz: " + base);
        adminUrl = base;
        name = "servicio_t_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        url = m.group(1) + name + m.group(3);
        try (Connection c = DriverManager.getConnection(adminUrl); Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + name);
        }
    }

    Connection connect() throws SQLException {
        return DriverManager.getConnection(url);
    }

    /** Servicio'nun PostgreSQL migration'larını uygular (üretimdeki ayarla: baselineOnMigrate kapalı). */
    void migrate() {
        Flyway.configure().dataSource(url, null, null)
                .locations("classpath:" + SqlDialect.POSTGRESQL.migrationDir())
                .baselineOnMigrate(false)
                .load().migrate();
    }

    @Override
    public void close() throws SQLException {
        try (Connection c = DriverManager.getConnection(adminUrl); Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
        }
    }
}
