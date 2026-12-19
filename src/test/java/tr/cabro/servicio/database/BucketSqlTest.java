package tr.cabro.servicio.database;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tr.cabro.servicio.reports.Bucket;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;

import static org.assertj.core.api.Assertions.assertThat;

/** Kova anahtarları (özellikle haftalık: pazartesi) iki lehçede aynı günü vermeli (spec §9 madde 4). */
@EnabledIfEnvironmentVariable(named = "SERVICIO_PG_URL", matches = ".+")
class BucketSqlTest {

    private static PostgresTestDb db;
    private static Connection pg;
    private static Connection sqlite;

    @BeforeAll
    static void setUp() throws Exception {
        db = new PostgresTestDb();
        db.migrate();
        pg = db.connect();
        sqlite = DriverManager.getConnection("jdbc:sqlite::memory:");
        try (Statement st = pg.createStatement()) {
            st.execute("CREATE TEMP TABLE t (ts TIMESTAMP)");
        }
        try (Statement st = sqlite.createStatement()) {
            st.execute("CREATE TABLE t (ts TIMESTAMP)");
        }
    }

    @AfterAll
    static void tearDown() throws Exception {
        if (pg != null) pg.close();
        if (sqlite != null) sqlite.close();
        if (db != null) db.close();
    }

    private static String key(Connection c, Bucket b, SqlDialect d, String ts) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute("DELETE FROM t");
            st.execute("INSERT INTO t VALUES ('" + ts + "')");
            try (ResultSet rs = st.executeQuery("SELECT " + b.sql("ts", d) + " FROM t")) {
                rs.next();
                return rs.getString(1);
            }
        }
    }

    @Test
    void herKovaIkiLehcedeAyniAnahtariVerir() throws SQLException {
        // Yıl geçişi, artık yıl, ay sonları dahil iki aylık gün gün tarama + gün içi saatler
        for (LocalDate d = LocalDate.of(2025, 12, 1); d.isBefore(LocalDate.of(2026, 3, 5)); d = d.plusDays(1)) {
            for (String time : new String[]{"T00:00:00", "T13:45:10", "T23:59:59"}) {
                String ts = d + time;
                for (Bucket b : Bucket.values()) {
                    assertThat(key(pg, b, SqlDialect.POSTGRESQL, ts)).as(b + " " + ts).isEqualTo(key(sqlite, b, SqlDialect.SQLITE, ts));
                }
            }
        }
        assertThat(key(pg, Bucket.DAY, SqlDialect.POSTGRESQL, "2024-02-29T10:00:00")).isEqualTo("2024-02-29");
    }

    @Test
    void haftalikKovaHaftaninPazartesisiDir() throws SQLException {
        for (LocalDate d = LocalDate.of(2026, 1, 1); d.isBefore(LocalDate.of(2026, 2, 15)); d = d.plusDays(1)) {
            String expected = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toString();
            assertThat(key(pg, Bucket.WEEK, SqlDialect.POSTGRESQL, d + "T12:00:00")).as(d.toString()).isEqualTo(expected);
            assertThat(key(sqlite, Bucket.WEEK, SqlDialect.SQLITE, d + "T12:00:00")).as(d.toString()).isEqualTo(expected);
        }
    }
}
