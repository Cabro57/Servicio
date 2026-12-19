package tr.cabro.servicio.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tr.cabro.servicio.database.repository.*;
import tr.cabro.servicio.model.DeviceLoan;
import tr.cabro.servicio.model.enums.LoanDirection;
import tr.cabro.servicio.model.enums.ReferenceType;
import tr.cabro.servicio.model.enums.StockItemKind;
import tr.cabro.servicio.service.*;
import tr.cabro.servicio.service.exception.ConcurrentChangeException;
import tr.cabro.servicio.service.exception.ValidationException;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Uzak modda iki bilgisayarın aynı anda çalışmasını taklit eder: aynı PostgreSQL'e birden çok bağlantıyla
 * eş zamanlı vurur. Kilit olmasaydı her testte birden fazla iş başarılı olurdu (stok eksiye düşer,
 * cihaz iki kez emanet verilir, satış iki kez iade edilir).
 */
@EnabledIfEnvironmentVariable(named = "SERVICIO_PG_URL", matches = ".+")
class ConcurrencyTest {

    private static PostgresTestDb db;
    private static HikariDataSource ds;
    private static Jdbi jdbi;

    @BeforeAll
    static void setUp() throws Exception {
        db = new PostgresTestDb();
        db.migrate();
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(db.url + (db.url.contains("?") ? "&" : "?") + "stringtype=unspecified");
        cfg.setMaximumPoolSize(12);
        cfg.setConnectionInitSql("SET TIME ZONE 'UTC'; SET lock_timeout = '10s'");
        ds = new HikariDataSource(cfg);
        jdbi = DatabaseManager.configureJdbi(Jdbi.create(ds), SqlDialect.POSTGRESQL);
        DatabaseManager.useJdbiForTesting(jdbi, SqlDialect.POSTGRESQL);
        try (Connection c = db.connect(); Statement st = c.createStatement()) {
            st.execute("INSERT INTO customers (id, customer_type, first_name, last_name, phone_number_1) VALUES (1, 'BIREYSEL', 'Ayşe', 'Yılmaz', '+905551112233')");
            st.execute("INSERT INTO parts (id, barcode, name, warehouse_id, purchase_price, sale_price, category_id) VALUES (1, 'B1', 'Ekran', 1, 1, 2, 1)");
            st.execute("INSERT INTO products (id, barcode, name, category_id, purchase_price, sale_price) VALUES (1, 'P1', 'Kılıf', 1, 1, 2)");
            st.execute("INSERT INTO devices (id, device_type_id, brand_id, model, serial_no) VALUES (1, 1, 1, 'A', 'S1'), (2, 1, 1, 'B', 'S2')");
            st.execute("INSERT INTO sales (id, customer_id, type, sale_date, subtotal, total_amount) VALUES (1, 1, 'SALE', '2026-12-01T10:00:00', 50, 50)");
            st.execute("INSERT INTO sale_items (id, sale_id, product_id, item_name, quantity, purchase_price, unit_price, line_total, warehouse_id)"
                    + " VALUES (1, 1, 1, 'Kılıf', 2, 10, 25, 50, 1)");
        }
    }

    @AfterAll
    static void tearDown() throws Exception {
        DatabaseManager.useDialectForTesting(SqlDialect.SQLITE);
        if (ds != null) ds.close();
        if (db != null) db.close();
    }

    /** Görevleri aynı anda başlatır, hatasız bitenlerin sayısını ve hataları döner. */
    private static Result race(int threads, Callable<?> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                return task.call();
            }));
        }
        start.countDown();
        Result result = new Result();
        for (Future<Object> f : futures) {
            try {
                f.get();
                result.success++;
            } catch (ExecutionException e) {
                Throwable root = e.getCause();
                while (root.getCause() != null && !(root instanceof ValidationException)) root = root.getCause();
                result.errors.add(root);
            }
        }
        pool.shutdown();
        return result;
    }

    private static int count(String sql) {
        return jdbi.withHandle(h -> h.createQuery(sql).mapTo(Integer.class).one());
    }

    private static final class Result {
        int success;
        final List<Throwable> errors = new ArrayList<>();
    }

    @Test
    void stokYalnizcaMevcutAdetKadarDusulur() throws Exception {
        StockService stock = new StockService(null);
        jdbi.useTransaction(h -> stock.record(h, StockItemKind.PART, 1L, 1L, 3, ReferenceType.OPENING, null, null, null));

        // Her görev önce "yeterli mi" der, bekler, sonra düşer: kilit yoksa 8'i de geçer.
        Result r = race(8, () -> {
            jdbi.useTransaction(h -> {
                stock.requireAvailable(h, StockItemKind.PART, 1L, 1L, 1);
                try {
                    Thread.sleep(80);
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                stock.record(h, StockItemKind.PART, 1L, 1L, -1, ReferenceType.WORK_ORDER, 1L, null, null);
            });
            return null;
        });

        assertThat(r.success).isEqualTo(3);
        assertThat(r.errors).hasSize(5).allMatch(e -> e instanceof ValidationException);
        int level = jdbi.withHandle(h -> h.attach(StockLedgerRepository.class).level(StockItemKind.PART, 1L, 1L));
        assertThat(level).isZero();
    }

    @Test
    void ayniCihazIkiKezEmanetVerilemez() throws Exception {
        DeviceLoanService service = new DeviceLoanService(jdbi.onDemand(DeviceLoanRepository.class));
        Result r = race(6, () -> {
            DeviceLoan loan = new DeviceLoan();
            loan.setDeviceId(1L);
            loan.setCustomerId(1L);
            loan.setDirection(LoanDirection.IN);
            return service.start(loan, false, "Ayşe").get();
        });
        assertThat(r.success).isEqualTo(1);
        assertThat(r.errors).hasSize(5).allMatch(e -> e instanceof ValidationException);
        assertThat(count("SELECT COUNT(*) FROM device_loans WHERE device_id = 1 AND returned_at IS NULL")).isEqualTo(1);
    }

    @Test
    void ayniCihazIkiKezSatilamaz() throws Exception {
        DeviceTransactionService service = new DeviceTransactionService(jdbi.onDemand(DeviceTransactionRepository.class));
        service.recordPurchase(2L, 1L, BigDecimal.TEN, null, null, null).get();

        Result r = race(6, () -> service.recordSale(2L, 1L, BigDecimal.TEN, null, null, null).get());
        assertThat(r.success).isEqualTo(1);
        assertThat(r.errors).hasSize(5).allMatch(e -> e instanceof ValidationException);
        assertThat(count("SELECT COUNT(*) FROM device_transactions WHERE device_id = 2 AND type = 'SALE'")).isEqualTo(1);
    }

    @Test
    void ayniSatisinKalemiIkiKezIadeEdilemez() throws Exception {
        StockService stock = new StockService(null);
        PaymentService payments = new PaymentService(jdbi.onDemand(PaymentRepository.class),
                jdbi.onDemand(PaymentAllocationRepository.class), jdbi.onDemand(AccountRepository.class));
        SaleService sales = new SaleService(jdbi.onDemand(SaleRepository.class), jdbi.onDemand(SaleItemRepository.class),
                jdbi.onDemand(CustomerRepository.class), payments, stock);

        // Satışta 2 adet var; iki bilgisayar da 2 adedin hepsini iade etmek ister.
        Result r = race(4, () -> sales.recordReturn(1L, List.of(new SaleService.ReturnLine(1L, 2)), null, null).get());
        assertThat(r.success).isEqualTo(1);
        assertThat(r.errors).hasSize(3).allMatch(e -> e instanceof ValidationException);
        assertThat(count("SELECT COALESCE(SUM(-quantity), 0) FROM sale_items WHERE source_sale_item_id = 1")).isEqualTo(2);
    }

    @Test
    void kilitBeklemeHatasiOrtakMesajaCevrilir() throws Exception {
        // Bir bağlantı kaydı kilitler, ikincisi lock_timeout'u kısa tutup kilit bekler → 55P03
        try (Connection holder = db.connect()) {
            holder.setAutoCommit(false);
            try (Statement st = holder.createStatement()) {
                st.execute("SELECT id FROM devices WHERE id = 1 FOR UPDATE");
            }
            Throwable error = null;
            try (Connection other = db.connect(); Statement st = other.createStatement()) {
                st.execute("SET lock_timeout = '300ms'");
                st.execute("SELECT id FROM devices WHERE id = 1 FOR UPDATE");
            } catch (java.sql.SQLException e) {
                error = e;
            }
            assertThat(error).isNotNull();
            ConcurrentChangeException translated = ConcurrentChangeException.from(
                    new org.jdbi.v3.core.statement.UnableToExecuteStatementException((java.sql.SQLException) error, null),
                    SqlDialect.POSTGRESQL);
            assertThat(translated).isNotNull();
            assertThat(translated.getMessage()).isNotBlank().doesNotContain("error.concurrentChange");
            // Yerel modda (tek kullanıcı) çeviri yapılmaz
            assertThat(ConcurrentChangeException.from(error, SqlDialect.SQLITE)).isNull();
            holder.rollback();
        }
    }
}
