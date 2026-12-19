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

/** Boş PostgreSQL'e baseline, tetikleyiciler, görünümler ve uyumluluk fonksiyonları. */
@EnabledIfEnvironmentVariable(named = "SERVICIO_PG_URL", matches = ".+")
class PostgresSchemaTest {

    private static PostgresTestDb db;

    @BeforeAll
    static void setUp() throws Exception {
        db = new PostgresTestDb();
        db.migrate();
    }

    @AfterAll
    static void tearDown() throws Exception {
        if (db != null) db.close();
    }

    private static String one(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }

    @Test
    void v30UygulanirVeTumTablolarVar() throws Exception {
        try (Connection c = db.connect()) {
            assertThat(one(c, "SELECT MAX(CAST(version AS INTEGER)) FROM flyway_schema_history WHERE success")).isEqualTo("30");
            assertThat(one(c, "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'public' "
                    + "AND table_type = 'BASE TABLE' AND table_name <> 'flyway_schema_history'")).isEqualTo("32"); // 31 SQLite + app_secrets
            assertThat(one(c, "SELECT COUNT(*) FROM information_schema.views WHERE table_schema = 'public'")).isEqualTo("4");
        }
    }

    @Test
    void sqliteVePostgresAyniTabloVeSutunlaraSahip() throws Exception {
        // Aktarımın (aşama 5) dayanağı: her SQLite tablosu/sütunu PostgreSQL'de de aynı adla var
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("servicio-schema");
        String sqliteUrl = "jdbc:sqlite:" + dir.resolve("s.db");
        org.flywaydb.core.Flyway.configure().dataSource(sqliteUrl, null, null)
                .locations("classpath:db/migration").baselineOnMigrate(true).load().migrate();
        try (Connection s = DriverManager.getConnection(sqliteUrl); Connection p = db.connect();
             Statement st = s.createStatement();
             ResultSet tables = st.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table' "
                     + "AND name NOT LIKE 'sqlite_%' AND name <> 'flyway_schema_history'")) {
            List<String> names = new java.util.ArrayList<>();
            while (tables.next()) names.add(tables.getString(1));
            assertThat(names).hasSize(31);
            for (String t : names) {
                List<String> sqliteCols = new java.util.ArrayList<>();
                try (Statement s2 = s.createStatement(); ResultSet r = s2.executeQuery("PRAGMA table_info(" + t + ")")) {
                    while (r.next()) sqliteCols.add(r.getString("name"));
                }
                List<String> pgCols = new java.util.ArrayList<>();
                try (Statement p2 = p.createStatement(); ResultSet r = p2.executeQuery(
                        "SELECT column_name FROM information_schema.columns WHERE table_schema = 'public' "
                                + "AND table_name = '" + t + "'")) {
                    while (r.next()) pgCols.add(r.getString(1));
                }
                assertThat(pgCols).as("tablo " + t).containsExactlyInAnyOrderElementsOf(sqliteCols);
            }
        }
    }

    @Test
    void stokHareketiSeviyeleriBirKezArtirir() throws Exception {
        try (Connection c = db.connect(); Statement st = c.createStatement()) {
            st.execute("INSERT INTO warehouses (id, name, is_default) VALUES (1, 'Ana', 1)");
            st.execute("INSERT INTO parts (id, barcode, name) VALUES (1, 'B1', 'Parça')");
            st.execute("INSERT INTO stock_movements (part_id, warehouse_id, quantity, type) VALUES (1, 1, 5, 'IN')");
            st.execute("INSERT INTO stock_movements (part_id, warehouse_id, quantity, type) VALUES (1, 1, -2, 'OUT')");
            assertThat(one(c, "SELECT stock_quantity FROM parts WHERE id = 1")).isEqualTo("3");
            assertThat(one(c, "SELECT quantity FROM part_stock_levels WHERE part_id = 1 AND warehouse_id = 1")).isEqualTo("3");

            st.execute("INSERT INTO products (id, barcode, name) VALUES (1, 'P1', 'Ürün')");
            st.execute("INSERT INTO product_stock_movements (product_id, warehouse_id, quantity, type) VALUES (1, 1, 4, 'IN')");
            assertThat(one(c, "SELECT stock_quantity FROM products WHERE id = 1")).isEqualTo("4");
            assertThat(one(c, "SELECT quantity FROM product_stock_levels WHERE product_id = 1")).isEqualTo("4");
        }
    }

    @Test
    void stokHareketiDegistirilemezVeSilinemez() throws Exception {
        try (Connection c = db.connect(); Statement st = c.createStatement()) {
            st.execute("INSERT INTO warehouses (id, name) VALUES (2, 'Yedek') ON CONFLICT DO NOTHING");
            st.execute("INSERT INTO parts (id, barcode, name) VALUES (2, 'B2', 'Parça 2')");
            st.execute("INSERT INTO stock_movements (id, part_id, warehouse_id, quantity, type) VALUES (900, 2, 2, 1, 'IN')");
            assertThatThrownBy(() -> st.execute("UPDATE stock_movements SET quantity = 9 WHERE id = 900"))
                    .hasMessageContaining("Stok hareketleri değiştirilemez; düzeltme için yeni hareket yazın.");
            assertThatThrownBy(() -> st.execute("DELETE FROM stock_movements WHERE id = 900"))
                    .hasMessageContaining("Stok hareketleri silinemez; düzeltme için yeni hareket yazın.");
        }
    }

    @Test
    void gorunumlerCalisir() throws Exception {
        try (Connection c = db.connect(); Statement st = c.createStatement()) {
            st.execute("INSERT INTO customers (id, first_name, last_name, phone_number_1) VALUES (50, 'Ali', 'Veli', '5')");
            st.execute("INSERT INTO sales (id, customer_id, total_amount) VALUES (50, 50, 100.50)");
            st.execute("INSERT INTO payments (customer_id, amount, payment_type) VALUES (50, 40, 'CASH')");
            assertThat(one(c, "SELECT balance FROM v_customer_balances WHERE customer_id = 50")).isEqualTo("60.50");
            assertThat(one(c, "SELECT COUNT(*) FROM v_document_balances WHERE customer_id = 50")).isEqualTo("1");
            assertThat(one(c, "SELECT COUNT(*) FROM v_work_orders")).isNotNull();
        }
    }

    @Test
    void varsayilanZamanDamgasiUtc() throws Exception {
        try (Connection c = db.connect(); Statement st = c.createStatement()) {
            st.execute("SET TIME ZONE 'Asia/Tokyo'"); // oturum başka dilimde olsa da varsayılan UTC kalmalı
            st.execute("INSERT INTO customers (id, first_name, last_name, phone_number_1) VALUES (51, 'Z', 'Z', '6')");
            String fark = one(c, "SELECT ABS(EXTRACT(EPOCH FROM (created_at - (now() AT TIME ZONE 'UTC'))))::int < 5 "
                    + "FROM customers WHERE id = 51");
            assertThat(fark).isEqualTo("t");
        }
    }

    @Test
    void nocaseSiralamaVeEsitlik() throws Exception {
        try (Connection c = db.connect()) {
            assertThat(one(c, "SELECT 'Abc' = 'aBC' COLLATE NOCASE")).isEqualTo("t");
            assertThat(one(c, "SELECT string_agg(x, ',' ORDER BY x COLLATE NOCASE) FROM (VALUES ('b'),('A'),('c')) t(x)"))
                    .isEqualTo("A,b,c");
        }
    }
}
