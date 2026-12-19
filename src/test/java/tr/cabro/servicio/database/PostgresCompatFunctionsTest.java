package tr.cabro.servicio.database;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Uyumluluk fonksiyonları (strftime, julianday, date, group_concat) AYNI girdiyle gerçek SQLite'ta ve
 * PostgreSQL'de çalıştırılır; çıktılar birebir aynı olmalı (spec §9 madde 3).
 */
@EnabledIfEnvironmentVariable(named = "SERVICIO_PG_URL", matches = ".+")
class PostgresCompatFunctionsTest {

    private static PostgresTestDb db;
    private static Connection pg;
    private static Connection sqlite;

    @BeforeAll
    static void setUp() throws Exception {
        db = new PostgresTestDb();
        db.migrate();
        pg = db.connect();
        sqlite = DriverManager.getConnection("jdbc:sqlite::memory:");
    }

    @AfterAll
    static void tearDown() throws Exception {
        if (pg != null) pg.close();
        if (sqlite != null) sqlite.close();
        if (db != null) db.close();
    }

    private static String one(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }

    /** İki veritabanında aynı SQL çalışır, sonuçlar eşit olmalı. */
    private static void assertSame(String sql) throws SQLException {
        assertThat(one(pg, sql)).as(sql).isEqualTo(one(sqlite, sql));
    }

    // Yıl başı/sonu, artık yıl, pazartesi/pazar sınırları; %W için en riskli günler
    private static final List<String> ZAMANLAR = List.of(
            "2026-01-01 00:00:00", "2026-01-04 23:59:59", "2026-01-05 00:00:00", "2026-01-11 12:30:45",
            "2026-12-19 14:30:05", "2026-12-31 23:59:59", "2025-12-29 08:00:00", "2024-02-29 10:15:00",
            "2024-12-31 00:00:00", "2023-01-01 00:00:00", "2023-01-02 00:00:00", "2021-01-03 05:05:05",
            "2020-12-27 01:02:03", "2027-03-14 09:26:53", "2022-07-04 22:10:00");

    @Test
    void strftimeBicimleri() throws SQLException {
        for (String t : ZAMANLAR) {
            for (String f : List.of("%Y-%m-%dT%H", "%Y-%m-%d", "%Y-%W", "%Y-%m", "%Y-%m-01", "%H:%M:%S", "%%Y")) {
                assertSame("SELECT strftime('" + f + "', '" + t + "')");
            }
        }
    }

    @Test
    void strftimeTimestampSutunuyla() throws SQLException {
        for (String t : ZAMANLAR) {
            assertThat(one(pg, "SELECT strftime('%Y-%W', TIMESTAMP '" + t + "')"))
                    .isEqualTo(one(sqlite, "SELECT strftime('%Y-%W', '" + t + "')"));
        }
    }

    @Test
    void strftimeIsoTSeparatorluMetin() throws SQLException {
        assertSame("SELECT strftime('%Y-%m-%d', '2026-12-19T14:30:05')");
    }

    @Test
    void strftimeDesteklenmeyenBelirtecHataVerir() {
        assertThatThrownBy(() -> one(pg, "SELECT strftime('%j', '2026-01-01')"))
                .hasMessageContaining("desteklenmeyen belirteç");
    }

    @Test
    void julianday() throws SQLException {
        for (String t : ZAMANLAR) {
            double pgVal = Double.parseDouble(one(pg, "SELECT julianday('" + t + "')"));
            double sqliteVal = Double.parseDouble(one(sqlite, "SELECT julianday('" + t + "')"));
            assertThat(pgVal).as(t).isCloseTo(sqliteVal, org.assertj.core.data.Offset.offset(1e-6));
        }
        // Gün farkı (AnalyticsRepository'deki kullanım)
        double pgDiff = Double.parseDouble(one(pg,
                "SELECT julianday(TIMESTAMP '2026-12-19 12:00:00') - julianday(TIMESTAMP '2026-12-17 06:00:00')"));
        assertThat(pgDiff).isCloseTo(2.25, org.assertj.core.data.Offset.offset(1e-9));
    }

    @Test
    void dateDegistiricileri() throws SQLException {
        for (String t : List.of("2026-12-31", "2024-02-28", "2026-03-01", "2026-12-19 23:59:59", "2026-12-19T10:00:00")) {
            for (String m : List.of("+1 day", "-1 days", "-6 days", "+30 days", "+0 days")) {
                assertSame("SELECT date('" + t + "', '" + m + "')");
            }
        }
    }

    @Test
    void dateSutunKarsilastirmasiTimestampIleCalisir() throws SQLException {
        // ReportRepository / AnalyticsRepository: "kolon < date(:to, '+1 day')"
        try (Statement st = pg.createStatement()) {
            st.execute("CREATE TEMP TABLE t (d TIMESTAMP)");
            st.execute("INSERT INTO t VALUES ('2026-12-19 23:59:59'), ('2026-12-20 00:00:00')");
        }
        assertThat(one(pg, "SELECT COUNT(*) FROM t WHERE d >= '2026-12-19' AND d < date('2026-12-19', '+1 day')")).isEqualTo("1");
        assertThat(one(pg, "SELECT COUNT(*) FROM t WHERE d < date(TIMESTAMP '2026-12-19 08:00:00', '+1 day')")).isEqualTo("1");
    }

    @Test
    void dateDesteklenmeyenDegistiriciHataVerir() {
        assertThatThrownBy(() -> one(pg, "SELECT date('2026-12-19', 'weekday 1')"))
                .hasMessageContaining("desteklenmeyen değiştirici");
    }

    @Test
    void groupConcat() throws SQLException {
        String sql = "SELECT group_concat(x, ', ') FROM (SELECT 'a' AS x UNION ALL SELECT 'b' UNION ALL SELECT 'c')";
        assertSame(sql);
        String nullIcin = "SELECT group_concat(x, ', ') FROM (SELECT 'a' AS x UNION ALL SELECT NULL UNION ALL SELECT 'c')";
        assertSame(nullIcin);
        assertThat(one(pg, "SELECT group_concat(x, ', ') FROM (SELECT 'a'::text AS x WHERE false) q")).isNull();
    }
}
