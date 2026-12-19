package tr.cabro.servicio.database;

import tr.cabro.servicio.model.enums.DatabaseMode;

/**
 * Çalışan veritabanının SQL lehçesi. Yalnızca SQL'i çalışma anında üreten yerlerde dallanmak için;
 * statik sorgular iki lehçede de geçerli ortak SQL olarak yazılır (bkz. docs/UZAK_VERITABANI_SPEC.md §4.1).
 */
public enum SqlDialect {
    SQLITE("db/migration"),
    POSTGRESQL("db/migration-postgresql");

    private final String migrationDir;

    SqlDialect(String migrationDir) {
        this.migrationDir = migrationDir;
    }

    /** Bu lehçenin Flyway migration klasörü (classpath içinde, sonunda eğik çizgi yok). */
    public String migrationDir() {
        return migrationDir;
    }

    public static SqlDialect of(DatabaseMode mode) {
        return mode == DatabaseMode.REMOTE ? POSTGRESQL : SQLITE;
    }

    /** Şu an açık olan veritabanının lehçesi. */
    public static SqlDialect current() {
        return DatabaseManager.dialect();
    }
}
