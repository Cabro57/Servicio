package tr.cabro.servicio.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Yerel → uzak → yerel gidiş-dönüşü: satırlar, stok toplamları, bakiyeler, görseller ve anahtar eşit kalmalı. */
@EnabledIfEnvironmentVariable(named = "SERVICIO_PG_URL", matches = ".+")
class DatabaseTransferTest {

    private static final String KEY = "c2VydmljaW8tdGVzdC1hbmFodGFyLTMyLWJheXQtbGlr"; // base64, içeriği önemsiz

    private static PostgresTestDb pgDb;
    private static HikariDataSource pg;

    @TempDir
    static Path temp;

    @BeforeAll
    static void setUp() throws Exception {
        pgDb = new PostgresTestDb();
        pgDb.migrate();
        pg = pool(pgDb.url + (pgDb.url.contains("?") ? "&" : "?") + "stringtype=unspecified", 4);
    }

    @AfterAll
    static void tearDown() throws Exception {
        if (pg != null) pg.close();
        if (pgDb != null) pgDb.close();
    }

    private static HikariDataSource pool(String url, int size) {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(url);
        cfg.setMaximumPoolSize(size);
        if (url.startsWith("jdbc:sqlite")) {
            cfg.addDataSourceProperty("foreign_keys", "true");
        } else {
            cfg.setConnectionInitSql("SET TIME ZONE 'UTC'");
        }
        return new HikariDataSource(cfg);
    }

    /** Migration'ları uygulanmış boş bir SQLite dosyası. */
    private static HikariDataSource newSqlite(String name) {
        String url = "jdbc:sqlite:" + temp.resolve(name).toAbsolutePath();
        Flyway.configure().dataSource(url, null, null).locations("classpath:db/migration").load().migrate();
        return pool(url, 2);
    }

    private static void seed(HikariDataSource sqlite) throws Exception {
        String seed = Files.readString(Path.of(DatabaseTransferTest.class.getResource("/smoke-seed.sql").toURI()), StandardCharsets.UTF_8);
        try (Connection c = sqlite.getConnection(); Statement st = c.createStatement()) {
            for (String stmt : seed.split(";\\s*\\n")) {
                String sql = stmt.replaceAll("(?m)^--.*$", "").trim();
                if (!sql.isEmpty()) st.execute(sql);
            }
            st.execute("UPDATE business_profile SET logo_path = 'logo.png' WHERE id = 1");
            st.execute("UPDATE users SET profile_picture = 'ali.png' WHERE id = 1");
        }
    }

    /** Tüm tabloların ve görünümlerin biçimden bağımsız dökümü (sıralı satır metinleri). */
    private static Map<String, List<String>> dump(HikariDataSource ds) throws Exception {
        Map<String, List<String>> out = new LinkedHashMap<>();
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            List<String> names = new ArrayList<>();
            boolean sqlite = c.getMetaData().getURL().startsWith("jdbc:sqlite");
            String listing = sqlite
                    ? "SELECT name FROM sqlite_master WHERE type IN ('table','view') AND name NOT LIKE 'sqlite_%' ORDER BY name"
                    : "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' ORDER BY table_name";
            try (ResultSet rs = st.executeQuery(listing)) {
                while (rs.next()) names.add(rs.getString(1));
            }
            for (String name : names) {
                if (name.equals("flyway_schema_history") || name.equals("app_secrets") || name.equals("app_files")) continue;
                List<String> rows = new ArrayList<>();
                try (ResultSet rs = st.executeQuery("SELECT * FROM \"" + name + "\"")) {
                    ResultSetMetaData md = rs.getMetaData();
                    while (rs.next()) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 1; i <= md.getColumnCount(); i++) {
                            sb.append(md.getColumnLabel(i)).append('=').append(normalize(rs.getString(i))).append('|');
                        }
                        rows.add(sb.toString());
                    }
                }
                Collections.sort(rows);
                out.put(name, rows);
            }
        }
        return out;
    }

    private static String normalize(String v) {
        if (v == null) return "∅";
        if (v.matches("-?\\d+(\\.\\d+)?")) return new BigDecimal(v).stripTrailingZeros().toPlainString();
        if (v.length() > 10 && v.charAt(10) == ' ' && v.matches("\\d{4}-\\d{2}-\\d{2} .*")) return v.replace(' ', 'T');
        return v;
    }

    private static String scalar(HikariDataSource ds, String sql) throws Exception {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }

    private static File folder(String name, boolean withFiles) throws Exception {
        File dir = temp.resolve(name).toFile();
        new File(dir, "logos").mkdirs();
        new File(dir, "profiles").mkdirs();
        if (withFiles) {
            Files.write(new File(dir, "logos/logo.png").toPath(), new byte[]{1, 2, 3, 4, 5, (byte) 200});
            Files.write(new File(dir, "profiles/ali.png").toPath(), new byte[]{9, 8, 7});
            Files.writeString(new File(dir, "device-access.key").toPath(), KEY);
        }
        return dir;
    }

    @Test
    void yerelUzakYerelGidisDonusuAyniVeriyiVerir() throws Exception {
        try (HikariDataSource local1 = newSqlite("local1.db"); HikariDataSource local2 = newSqlite("local2.db")) {
            seed(local1);
            File folder1 = folder("data1", true);
            Map<String, List<String>> before = dump(local1);
            assertThat(before.get("stock_movements")).isNotEmpty();
            assertThat(before.get("v_customer_balances")).isNotEmpty();

            // Yerel → uzak (çift sayım olmamalı)
            List<String> phases = new ArrayList<>();
            DatabaseTransfer.Result up = DatabaseTransfer.run(local1, SqlDialect.SQLITE, pg, SqlDialect.POSTGRESQL,
                    new DatabaseTransfer.Options(true, folder1), new DatabaseTransfer.Progress() {
                        @Override
                        public void phase(DatabaseTransfer.Phase phase) {
                            phases.add(phase.name());
                        }
                    });
            assertThat(up.files()).isEqualTo(2);
            assertThat(phases).containsExactly("CHECK", "WIPE", "COPY", "STOCK", "SEQUENCES", "VERIFY", "FILES");
            assertThat(up.rows().get("stock_movements")).isEqualTo(Long.valueOf(before.get("stock_movements").size()));

            assertThat(dump(pg)).isEqualTo(before);
            assertThat(scalar(pg, "SELECT COALESCE(SUM(quantity), 0) FROM part_stock_levels"))
                    .isEqualTo(scalar(local1, "SELECT CAST(COALESCE(SUM(quantity), 0) AS TEXT) FROM part_stock_levels"));
            assertThat(scalar(pg, "SELECT COALESCE(SUM(quantity), 0) FROM product_stock_levels"))
                    .isEqualTo(scalar(local1, "SELECT CAST(COALESCE(SUM(quantity), 0) AS TEXT) FROM product_stock_levels"));
            // Sunucu tarafı: görseller ve anahtar
            assertThat(scalar(pg, "SELECT COUNT(*) FROM app_files WHERE (dir, name) IN (('logos','logo.png'), ('profiles','ali.png'))"))
                    .isEqualTo("2");
            assertThat(scalar(pg, "SELECT value FROM app_secrets WHERE name = 'device-access.key'")).isEqualTo(KEY);
            // Kimlik sayaçları ilerletildi: id verilmeden eklenen kayıt çakışmaz
            try (Connection c = pg.getConnection(); Statement st = c.createStatement()) {
                st.execute("INSERT INTO customers (customer_type, first_name, last_name, phone_number_1) VALUES ('BIREYSEL', 'Yeni', 'Kayıt', '+905550000000')");
            }
            try (Connection c = pg.getConnection(); Statement st = c.createStatement()) {
                st.execute("DELETE FROM customers WHERE first_name = 'Yeni'");
            }

            // Uzak → yerel (boş, yeni bir veri klasörüne)
            File folder2 = folder("data2", false);
            DatabaseTransfer.Result down = DatabaseTransfer.run(pg, SqlDialect.POSTGRESQL, local2, SqlDialect.SQLITE,
                    new DatabaseTransfer.Options(true, folder2), DatabaseTransfer.Progress.NONE);
            assertThat(down.files()).isGreaterThanOrEqualTo(2); // sunucudaki tüm görseller iner (diğer testlerinki dahil)

            assertThat(dump(local2)).isEqualTo(before);
            assertThat(Files.readAllBytes(new File(folder2, "logos/logo.png").toPath())).containsExactly(1, 2, 3, 4, 5, (byte) 200);
            assertThat(Files.readAllBytes(new File(folder2, "profiles/ali.png").toPath())).containsExactly(9, 8, 7);
            assertThat(Files.readString(new File(folder2, "device-access.key").toPath()).trim()).isEqualTo(KEY);
        }
    }

    @Test
    void doluHedefOnaysizReddedilirVeDegismez() throws Exception {
        try (HikariDataSource local = newSqlite("local3.db")) {
            seed(local);
            DatabaseTransfer.run(local, SqlDialect.SQLITE, pg, SqlDialect.POSTGRESQL,
                    new DatabaseTransfer.Options(true, null), DatabaseTransfer.Progress.NONE);
            String before = scalar(pg, "SELECT COUNT(*) FROM customers");

            assertThatThrownBy(() -> DatabaseTransfer.run(local, SqlDialect.SQLITE, pg, SqlDialect.POSTGRESQL,
                    new DatabaseTransfer.Options(false, null), DatabaseTransfer.Progress.NONE))
                    .isInstanceOf(TransferException.class).hasMessageContaining("onay");
            assertThat(scalar(pg, "SELECT COUNT(*) FROM customers")).isEqualTo(before);
        }
    }

    @Test
    void truncateYetkisiYoksaAnlasilirHataVerirVeHedefDegismez() throws Exception {
        try (HikariDataSource local = newSqlite("local4.db");
             Connection admin = pgDb.connect(); Statement st = admin.createStatement()) {
            seed(local);
            DatabaseTransfer.run(local, SqlDialect.SQLITE, pg, SqlDialect.POSTGRESQL,
                    new DatabaseTransfer.Options(true, null), DatabaseTransfer.Progress.NONE);
            String before = scalar(pg, "SELECT COUNT(*) FROM customers");

            String role = "limited_" + Long.toHexString(System.nanoTime());
            st.execute("CREATE ROLE " + role + " LOGIN PASSWORD 'x'");
            try {
                st.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO " + role);
                String url = pgDb.url.substring(0, pgDb.url.indexOf('?')) + "?user=" + role + "&password=x&stringtype=unspecified";
                try (HikariDataSource limited = pool(url, 2)) {
                    assertThatThrownBy(() -> DatabaseTransfer.run(local, SqlDialect.SQLITE, limited, SqlDialect.POSTGRESQL,
                            new DatabaseTransfer.Options(true, null), DatabaseTransfer.Progress.NONE))
                            .isInstanceOf(TransferException.class).hasMessageContaining("TRUNCATE");
                }
            } finally {
                st.execute("DROP OWNED BY " + role);
                st.execute("DROP ROLE " + role);
            }
            assertThat(scalar(pg, "SELECT COUNT(*) FROM customers")).isEqualTo(before);
        }
    }

    @Test
    void farkliSemaSurumuReddedilir() throws Exception {
        try (HikariDataSource local = newSqlite("local5.db")) {
            try (Connection c = local.getConnection(); Statement st = c.createStatement()) {
                st.execute("UPDATE flyway_schema_history SET version = '29' WHERE version = '30'");
            }
            assertThatThrownBy(() -> DatabaseTransfer.run(local, SqlDialect.SQLITE, pg, SqlDialect.POSTGRESQL,
                    new DatabaseTransfer.Options(true, null), DatabaseTransfer.Progress.NONE))
                    .isInstanceOf(TransferException.class).hasMessageContaining("sürümü");
        }
    }

    @Test
    void yedekKopyaAkisiSunucuyuYerelSqliteaAktarir() throws Exception {
        try (HikariDataSource local = newSqlite("seed6.db"); HikariDataSource copy = pool("jdbc:sqlite:" + temp.resolve("copy6.db").toAbsolutePath(), 2)) {
            seed(local);
            DatabaseTransfer.run(local, SqlDialect.SQLITE, pg, SqlDialect.POSTGRESQL,
                    new DatabaseTransfer.Options(true, null), DatabaseTransfer.Progress.NONE);
            // BackupManager.create'in uzak moddaki çekirdeği: boş dosya sunucunun sürümüne getirilir ve veri aktarılır
            BackupManager.copyRemoteToSqlite(pg, DatabaseManager.appliedSchemaVersion(pg), copy);
            assertThat(dump(copy)).isEqualTo(dump(local));
        }
    }

    @Test
    void gorselVeAnahtarEsitlemesi() throws Exception {
        DatabaseManager.useRemoteDataSourceForTesting(pg);
        try {
            // Yerelde var, sunucuda yok → yüklenir ve yerel zaman sunucuyla eşitlenir
            File a = folder("sync-a", false);
            File logo = new File(a, "logos/yeni.png");
            Files.write(logo.toPath(), new byte[]{4, 4, 4});
            assertThat(RemoteFiles.checkDue("logos", "yeni.png")).isTrue();
            RemoteFiles.ensureLocal("logos", "yeni.png", logo);
            assertThat(scalar(pg, "SELECT COUNT(*) FROM app_files WHERE dir = 'logos' AND name = 'yeni.png'")).isEqualTo("1");
            assertThat(RemoteFiles.checkDue("logos", "yeni.png")).isFalse(); // 30 sn içinde yeniden sorulmaz

            // Başka bilgisayar: yerelde yok → indirilir
            File b = folder("sync-b", false);
            File logoB = new File(b, "logos/yeni.png");
            RemoteFiles.ensureLocal("logos", "yeni.png", logoB);
            assertThat(Files.readAllBytes(logoB.toPath())).containsExactly(4, 4, 4);
            assertThat(logoB.lastModified()).isEqualTo(logo.lastModified());

            // Yol kaçışı reddedilir
            assertThat(RemoteFiles.isSafe("logos", "../x.png")).isFalse();
            assertThat(RemoteFiles.isSafe("baska", "x.png")).isFalse();

            // Anahtar: yeni anahtar üretilirken sunucudakiyle çakışmada ilk yayımlanan kazanır
            try (Connection c = pg.getConnection(); Statement st = c.createStatement()) {
                st.execute("DELETE FROM app_secrets");
            }
            assertThat(RemoteSecrets.shareNewKey("ILK")).isEqualTo("ILK");
            assertThat(RemoteSecrets.shareNewKey("IKINCI")).isEqualTo("ILK");

            // Açılışta: sunucudaki anahtar benimsenir, farklı yerel anahtar yedeklenir
            File c = folder("sync-c", false);
            Files.writeString(new File(c, "device-access.key").toPath(), "YEREL");
            RemoteSecrets.syncOnConnect(pg, c);
            assertThat(Files.readString(new File(c, "device-access.key").toPath()).trim()).isEqualTo("ILK");
            assertThat(c.list((d, n) -> n.startsWith("device-access.key.bak-"))).hasSize(1);
        } finally {
            DatabaseManager.useRemoteDataSourceForTesting(null);
        }
    }

    @Test
    void bosluklaYazilmisTarihBenzeriMetinDegismezYalnizcaZamanDamgasiSutunlariDuzelir() throws Exception {
        String lookalike = "2026-12-01 10:00:00";
        try (HikariDataSource local = newSqlite("local7.db"); HikariDataSource back = newSqlite("back7.db")) {
            seed(local);
            try (Connection c = local.getConnection(); Statement st = c.createStatement()) {
                // TEXT sütunları: tarih biçimine benzeyen ama tarih olmayan metinler
                st.execute("UPDATE work_orders SET reported_fault = '" + lookalike + "' WHERE id = 1");
                st.execute("UPDATE customers SET business_name = '" + lookalike + "' WHERE id = 2");
                // TIMESTAMP sütunu: SQLite CURRENT_TIMESTAMP biçimi (boşluklu)
                st.execute("UPDATE work_orders SET created_at = '2026-12-01 09:30:00' WHERE id = 1");
            }
            DatabaseTransfer.run(local, SqlDialect.SQLITE, pg, SqlDialect.POSTGRESQL,
                    new DatabaseTransfer.Options(true, null), DatabaseTransfer.Progress.NONE);
            assertThat(scalar(pg, "SELECT reported_fault FROM work_orders WHERE id = 1")).isEqualTo(lookalike);
            assertThat(scalar(pg, "SELECT business_name FROM customers WHERE id = 2")).isEqualTo(lookalike);
            assertThat(scalar(pg, "SELECT to_char(created_at, 'YYYY-MM-DD HH24:MI:SS') FROM work_orders WHERE id = 1"))
                    .isEqualTo("2026-12-01 09:30:00");

            DatabaseTransfer.run(pg, SqlDialect.POSTGRESQL, back, SqlDialect.SQLITE,
                    new DatabaseTransfer.Options(true, null), DatabaseTransfer.Progress.NONE);
            assertThat(scalar(back, "SELECT reported_fault FROM work_orders WHERE id = 1")).isEqualTo(lookalike);
            assertThat(scalar(back, "SELECT business_name FROM customers WHERE id = 2")).isEqualTo(lookalike);
            // zaman damgası sütunu uygulamanın 'T' ayraçlı biçimine gelir
            assertThat(scalar(back, "SELECT created_at FROM work_orders WHERE id = 1")).isEqualTo("2026-12-01T09:30:00");
        }
    }
}
