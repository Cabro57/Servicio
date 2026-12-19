package tr.cabro.servicio.database.mapper;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/** Mapper'lar hem SQLite'ın hem PostgreSQL'in {@code getString} biçimini okumalı. */
class PostgresFormatMapperTest {

    private static ResultSet rs(String value) {
        return (ResultSet) Proxy.newProxyInstance(getClass0(), new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> method.getName().equals("getString") ? value : null);
    }

    private static ClassLoader getClass0() {
        return PostgresFormatMapperTest.class.getClassLoader();
    }

    private final SQLiteDateTimeMapper dateTime = new SQLiteDateTimeMapper();

    @Test
    void postgresZamanDamgasiOkunur() throws Exception {
        assertThat(dateTime.map(rs("2026-12-19 14:30:05"), 1, null)).isEqualTo(LocalDateTime.of(2026, 12, 19, 14, 30, 5));
        assertThat(dateTime.map(rs("2026-12-19 14:30:05.123456"), 1, null))
                .isEqualTo(LocalDateTime.of(2026, 12, 19, 14, 30, 5, 123_456_000));
        assertThat(dateTime.map(rs("2026-12-19 14:30:05.5"), 1, null))
                .isEqualTo(LocalDateTime.of(2026, 12, 19, 14, 30, 5, 500_000_000));
    }

    @Test
    void sqliteIsoBicimiDeOkunur() throws Exception {
        assertThat(dateTime.map(rs("2026-12-19T14:30:05"), 1, null)).isEqualTo(LocalDateTime.of(2026, 12, 19, 14, 30, 5));
        assertThat(dateTime.map(rs("2026-12-19 14:30"), 1, null)).isEqualTo(LocalDateTime.of(2026, 12, 19, 14, 30));
    }

    @Test
    void tarihVeBosDegerler() throws Exception {
        assertThat(new SQLiteDateMapper().map(rs("2026-12-19"), 1, null)).isEqualTo(LocalDate.of(2026, 12, 19));
        assertThat(new SQLiteDateMapper().map(rs("2026-12-19 00:00:00"), 1, null)).isEqualTo(LocalDate.of(2026, 12, 19));
        assertThat(dateTime.map(rs(null), 1, null)).isNull();
    }

    @Test
    void postgresNumericOkunur() throws Exception {
        assertThat(new SQLiteBigDecimalMapper().map(rs("1250.50"), 1, null)).isEqualByComparingTo(new BigDecimal("1250.5"));
        assertThat(new SQLiteBigDecimalMapper().map(rs(null), 1, null)).isNull();
    }
}
