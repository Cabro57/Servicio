package tr.cabro.servicio.database;

import org.jdbi.v3.core.Handle;

import java.util.Set;

/**
 * Uzak veritabanında (PostgreSQL) bir kaydı transaction sonuna kadar kilitler; "oku, karar ver, yaz"
 * akışlarının iki bilgisayarda aynı anda çalışıp yanlış sonuç üretmesini önler. Kayıt ağacının kökü
 * kilitlenir (servis, satış, cihaz, stok kalemi) ve kontrol kilitten SONRA okunur.
 * <p>
 * Yerel modda (SQLite) işlem zaten tek yazıcıyla sıralandığı için hiçbir şey yapmaz.
 * Kilitler hep aynı yönde alınmalı: önce kök kayıt, sonra stok kalemi (kilitlenmeyi önler).
 */
public final class RowLock {

    /** Tablo adı SQL'e gömüldüğü için yalnızca bu kümeden biri olabilir. */
    private static final Set<String> TABLES = Set.of("work_orders", "sales", "devices", "device_loans", "parts", "products");

    private RowLock() {
    }

    /** @return kayıt varsa true (SQLite'ta kontrol yapılmaz, her zaman true). */
    public static boolean forUpdate(Handle handle, String table, Long id) {
        if (!TABLES.contains(table)) throw new IllegalArgumentException("Kilitlenemeyen tablo: " + table);
        if (id == null || DatabaseManager.dialect() != SqlDialect.POSTGRESQL) return true;
        return handle.createQuery("SELECT id FROM " + table + " WHERE id = :id FOR UPDATE")
                .bind("id", id).mapTo(Long.class).findOne().isPresent();
    }
}
