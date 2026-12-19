package tr.cabro.servicio.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Hız ölçümü (yaklaşık 140 bin satırlık SENTETİK veri). Yalnızca SERVICIO_PERF=1 ve SERVICIO_PG_URL varken çalışır;
 * kullanıcının gerçek veritabanına dokunmaz.
 */
@EnabledIfEnvironmentVariable(named = "SERVICIO_PERF", matches = "1")
@EnabledIfEnvironmentVariable(named = "SERVICIO_PG_URL", matches = ".+")
class DatabaseTransferPerfTest {

    @TempDir
    Path temp;

    private static HikariDataSource pool(String url) {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(url);
        cfg.setMaximumPoolSize(2);
        if (url.startsWith("jdbc:sqlite")) cfg.addDataSourceProperty("foreign_keys", "true");
        return new HikariDataSource(cfg);
    }

    private static void insert(Statement st, String table, int count, String columns, String values) throws Exception {
        st.execute("WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < " + count + ") "
                + "INSERT INTO " + table + " (" + columns + ") SELECT " + values + " FROM n");
    }

    @Test
    void yuzBinSatirlikAktarimSuresi() throws Exception {
        String sqliteUrl = "jdbc:sqlite:" + temp.resolve("perf-a.db").toAbsolutePath();
        String sqliteUrl2 = "jdbc:sqlite:" + temp.resolve("perf-b.db").toAbsolutePath();
        Flyway.configure().dataSource(sqliteUrl, null, null).locations("classpath:db/migration").load().migrate();
        Flyway.configure().dataSource(sqliteUrl2, null, null).locations("classpath:db/migration").load().migrate();

        try (PostgresTestDb pgDb = new PostgresTestDb();
             HikariDataSource a = pool(sqliteUrl); HikariDataSource b = pool(sqliteUrl2)) {
            pgDb.migrate();
            long rows = 0;
            try (Connection c = a.getConnection(); Statement st = c.createStatement()) {
                String ts = "'2026-11-' || printf('%02d', 1 + i % 28) || 'T10:00:00'";
                insert(st, "customers", 3000, "id, customer_type, first_name, last_name, phone_number_1, created_at, updated_at",
                        "1000 + i, 'BIREYSEL', 'Ad' || i, 'Soyad' || i, '+90555' || printf('%07d', i), " + ts + ", " + ts);
                insert(st, "devices", 4000, "id, device_type_id, brand_id, model, created_at, updated_at",
                        "1000 + i, 1, 1, 'Model ' || i, " + ts + ", " + ts);
                insert(st, "parts", 100, "id, barcode, name, warehouse_id, purchase_price, sale_price, category_id, created_at, updated_at",
                        "1000 + i, 'PB' || i, 'Parça ' || i, 1, 10.5, 20.75, 1, " + ts + ", " + ts);
                insert(st, "work_orders", 20000, "id, customer_id, device_id, reported_fault, service_status, created_at, updated_at",
                        "1000 + i, 1001 + i % 3000, 1001 + i % 4000, 'Arıza ' || i, 'DELIVERED', " + ts + ", " + ts);
                insert(st, "work_order_items", 35000, "id, service_id, item_type, source_type, part_id, item_name, quantity, purchase_price, unit_price, tax_rate, warehouse_id, created_at",
                        "1000 + i, 1001 + i % 20000, 'PART', 'PRESET', 1001 + i % 100, 'Parça', 1, 10.5, 20.75, 0, 1, " + ts);
                insert(st, "work_order_status_history", 20000, "work_order_id, status, changed_at, created_at",
                        "1001 + (i - 1), 'ACCEPTED', " + ts + ", " + ts);
                insert(st, "stock_movements", 30000, "id, part_id, warehouse_id, quantity, type, reference_type, unit_cost, created_at",
                        "1000 + i, 1001 + i % 100, 1, CASE WHEN i % 3 = 0 THEN -1 ELSE 2 END, CASE WHEN i % 3 = 0 THEN 'OUT' ELSE 'IN' END, 'ADJUSTMENT', 10.5, " + ts);
                insert(st, "payments", 15000, "id, customer_id, amount, payment_type, payment_date, created_at",
                        "1000 + i, 1001 + i % 3000, 100.5, 'CASH', " + ts + ", " + ts);
                insert(st, "payment_allocations", 15000, "id, payment_id, target_type, target_id, amount, created_at",
                        "1000 + i, 1000 + i, 'WORK_ORDER', 1001 + i % 20000, 100.5, " + ts);
                try (ResultSet rs = st.executeQuery("SELECT (SELECT COUNT(*) FROM customers) + (SELECT COUNT(*) FROM devices) + (SELECT COUNT(*) FROM parts)"
                        + " + (SELECT COUNT(*) FROM work_orders) + (SELECT COUNT(*) FROM work_order_items) + (SELECT COUNT(*) FROM work_order_status_history)"
                        + " + (SELECT COUNT(*) FROM stock_movements) + (SELECT COUNT(*) FROM payments) + (SELECT COUNT(*) FROM payment_allocations)")) {
                    rs.next();
                    rows = rs.getLong(1);
                }
            }
            assertThat(rows).isGreaterThan(130_000);

            HikariDataSource pg = pool(pgDb.url + (pgDb.url.contains("?") ? "&" : "?") + "stringtype=unspecified");
            try (pg) {
                long t0 = System.nanoTime();
                DatabaseTransfer.run(a, SqlDialect.SQLITE, pg, SqlDialect.POSTGRESQL,
                        new DatabaseTransfer.Options(true, null), DatabaseTransfer.Progress.NONE);
                Duration up = Duration.ofNanos(System.nanoTime() - t0);

                long t1 = System.nanoTime();
                DatabaseTransfer.run(pg, SqlDialect.POSTGRESQL, b, SqlDialect.SQLITE,
                        new DatabaseTransfer.Options(true, null), DatabaseTransfer.Progress.NONE);
                Duration down = Duration.ofNanos(System.nanoTime() - t1);

                System.out.println("PERF: " + rows + " satır; yerel→uzak " + up.toMillis() + " ms, uzak→yerel " + down.toMillis() + " ms");
                assertThat(up).isLessThan(Duration.ofMinutes(2));
                assertThat(down).isLessThan(Duration.ofMinutes(2));
            }
        }
    }
}
