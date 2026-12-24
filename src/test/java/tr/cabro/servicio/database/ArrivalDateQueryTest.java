package tr.cabro.servicio.database;

import org.flywaydb.core.Flyway;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tr.cabro.servicio.database.repository.AccountRepository;
import tr.cabro.servicio.database.repository.AnalyticsRepository;
import tr.cabro.servicio.database.repository.ReportRepository;
import tr.cabro.servicio.database.repository.WorkOrderRepository;
import tr.cabro.servicio.reports.Bucket;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Teslim alma tarihi kayıt tarihinden önce olan servis (31 Ocak'ta geldi, 3 Şubat'ta sisteme girildi)
 * listelerde ve raporlarda geldiği güne yazılmalı.
 */
class ArrivalDateQueryTest {

    private static final LocalDate JAN_1 = LocalDate.of(2026, 1, 1), JAN_31 = LocalDate.of(2026, 1, 31);
    private static final LocalDate FEB_1 = LocalDate.of(2026, 2, 1), FEB_28 = LocalDate.of(2026, 2, 28);

    @TempDir
    static Path dir;
    private static Jdbi jdbi;

    @BeforeAll
    static void setUp() {
        String url = "jdbc:sqlite:" + dir.resolve("arrival.db").toAbsolutePath();
        Flyway.configure().dataSource(url, null, null).locations("classpath:db/migration")
                .baselineOnMigrate(true).load().migrate();
        DatabaseManager.useDialectForTesting(SqlDialect.SQLITE);
        jdbi = DatabaseManager.configureJdbi(Jdbi.create(() -> DriverManager.getConnection(url)), SqlDialect.SQLITE);
        jdbi.useHandle(h -> {
            h.execute("INSERT INTO customers (id, first_name, last_name, phone_number_1) VALUES (1, 'Ada', 'Test', '05550000000')");
            h.execute("INSERT INTO device_types (id, name) VALUES (901, 'Test türü')");
            h.execute("INSERT INTO device_brands (id, name) VALUES (901, 'Test marka')");
            h.execute("INSERT INTO devices (id, device_type_id, brand_id, model) VALUES (1, 901, 901, 'M')");
            // 1: geç girilen kayıt. 2: 1 Şubat'ta gelip aynı gün girilen kayıt.
            h.execute("INSERT INTO work_orders (id, customer_id, device_id, reported_fault, service_status, created_at) VALUES "
                    + "(1, 1, 1, 'x', 'ACCEPTED', '2026-02-03T10:00:00'), (2, 1, 1, 'y', 'ACCEPTED', '2026-02-01T09:00:00')");
            h.execute("INSERT INTO work_order_status_history (work_order_id, status, changed_at, created_at) VALUES "
                    + "(1, 'ACCEPTED', '2026-01-31T15:00:00', '2026-02-03T10:00:00'), (2, 'ACCEPTED', '2026-02-01T09:00:00', '2026-02-01T09:00:00')");
            h.execute("INSERT INTO work_order_items (service_id, item_type, source_type, item_name, quantity, purchase_price, unit_price) VALUES "
                    + "(1, 'LABOR', 'CUSTOM', 'a', 1, 0, 100), (2, 'LABOR', 'CUSTOM', 'b', 1, 0, 40)");
        });
    }

    @Test
    void raporlarGelisAyinaYazar() {
        AnalyticsRepository a = new AnalyticsRepository(jdbi);
        assertThat(a.firstActivity()).isEqualTo(JAN_31);
        assertThat(a.serviceStats(JAN_1, JAN_31).opened()).isEqualTo(1);
        assertThat(a.serviceStats(JAN_1, JAN_31).avgTicket()).isEqualTo(100);
        assertThat(a.serviceStats(FEB_1, FEB_28).opened()).isEqualTo(1);
        for (Bucket b : Bucket.values()) {
            assertThat(a.financeTrend(b, JAN_1, JAN_31)).singleElement().satisfies(p -> assertThat(p.labor()).isEqualTo(100));
            assertThat(a.serviceFlow(b, JAN_1, JAN_31)).singleElement().satisfies(p -> assertThat(p.opened()).isEqualTo(1));
        }
        assertThat(a.serviceItems("LABOR", JAN_1, JAN_31, 10)).singleElement().satisfies(r -> assertThat(r.name()).isEqualTo("a"));
        assertThat(a.topCustomers(JAN_1, JAN_31, 10)).singleElement().satisfies(r -> assertThat(r.service()).isEqualTo(100));
        assertThat(a.debtors(10)).singleElement().satisfies(r -> assertThat(r.oldestOpen()).isEqualTo("2026-01-31"));
        assertThat(a.byBrand(JAN_1, JAN_31)).singleElement().satisfies(r -> assertThat(r.revenue()).isEqualTo(100));
    }

    @Test
    void anaSayfaKartlariGelisGununuSayar() {
        var card = jdbi.onDemand(ReportRepository.class).getSummaryCards("2026-01-01", "2026-01-31");
        assertThat(card.getTotalRecords()).isEqualTo(1);
        assertThat(card.getTotalRevenue().doubleValue()).isEqualTo(100);
        LocalDateTime day = JAN_31.atStartOfDay();
        assertThat(jdbi.onDemand(WorkOrderRepository.class).countReceivedBetween(day, day.plusDays(1))).isEqualTo(1);
    }

    @Test
    void listelerGelisTarihineGoreSiralanir() {
        WorkOrderRepository repo = jdbi.onDemand(WorkOrderRepository.class);
        assertThat(repo.findAll()).extracting("id").containsExactly(2L, 1L);
        assertThat(repo.findAll().get(1).getArrivalDate()).isEqualTo(LocalDateTime.of(2026, 1, 31, 15, 0));
        assertThat(repo.searchFilteredPaged("", new HashMap<>(), 1, 10).getItems()).extracting("id").containsExactly(2L, 1L);
        assertThat(jdbi.onDemand(AccountRepository.class).findOpenDocumentsByCustomer(1L))
                .extracting("documentId").containsExactly(1L, 2L);
    }
}
