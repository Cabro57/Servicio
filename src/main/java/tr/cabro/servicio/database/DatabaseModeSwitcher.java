package tr.cabro.servicio.database;

import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationVersion;
import tr.cabro.servicio.Servicio;
import tr.cabro.servicio.model.enums.DatabaseMode;
import tr.cabro.servicio.service.exception.ValidationException;
import tr.cabro.servicio.settings.AppConfig;
import tr.cabro.servicio.settings.AppSettings;

import javax.sql.DataSource;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;

/**
 * Yerel ↔ uzak mod geçişlerinin iş mantığı (arayüzden bağımsız, arka plan thread'inde çalışır).
 * Geçiş yalnızca yapılandırmayı ({@code config.json}) değiştirir; çalışan havuz değiştirilmez, mod
 * değişikliği uygulamanın yeniden başlatılmasıyla etkinleşir (spec §4.4).
 */
@Slf4j
public final class DatabaseModeSwitcher {

    /** Sunucudaki veritabanının durumu. */
    public enum TableState {
        /** Hiç tablo yok; Servicio şemayı kurar. */
        EMPTY,
        /** Servicio şeması var. */
        SERVICIO,
        /** Başka bir uygulamanın tabloları var; kullanılamaz. */
        FOREIGN
    }

    /**
     * Bağlantı testinin sonucu.
     *
     * @param serverVersion  ör. "17.2"
     * @param schemaVersion  sunucudaki uygulanmış şema sürümü (boş sunucuda null)
     * @param bundledVersion bu uygulamanın bildiği en yeni PostgreSQL şema sürümü
     * @param hasData        iş tablolarında (müşteri, servis, satış, parça, ürün, cihaz) kayıt var mı
     */
    public record Probe(String serverVersion, Integer schemaVersion, int bundledVersion, TableState state, boolean hasData) {
        public boolean serverIsNewer() {
            return schemaVersion != null && schemaVersion > bundledVersion;
        }
    }

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private DatabaseModeSwitcher() {
    }

    // ------------------------------------------------------------------ bağlantı testi

    /** Sunucuya bağlanır ve durumunu okur; hiçbir şey yazmaz. 10 sn içinde bağlanamazsa {@link RemoteDatabaseUnavailableException}. */
    public static Probe probe(AppConfig.Database cfg) {
        try (HikariDataSource ds = open(cfg); Connection c = ds.getConnection()) {
            String version = c.getMetaData().getDatabaseProductVersion();
            TableState state;
            try {
                java.util.Set<String> tables = DatabaseManager.tableNames(c);
                if (tables.isEmpty()) {
                    state = TableState.EMPTY;
                } else {
                    DatabaseManager.checkRemoteIsServicio(c);
                    state = TableState.SERVICIO;
                }
            } catch (RemoteDatabaseRejectedException e) {
                state = TableState.FOREIGN;
            }
            Integer applied = state == TableState.SERVICIO ? DatabaseManager.appliedSchemaVersion(ds) : null;
            boolean hasData = state == TableState.SERVICIO && hasBusinessData(c);
            return new Probe(version, applied, bundledVersion(ds), state, hasData);
        } catch (SQLException e) {
            throw new RemoteDatabaseUnavailableException(DatabaseManager.UNREACHABLE_MESSAGE, e);
        }
    }

    private static boolean hasBusinessData(Connection c) {
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT (SELECT COUNT(*) FROM customers) + (SELECT COUNT(*) FROM work_orders) "
                     + "+ (SELECT COUNT(*) FROM sales) + (SELECT COUNT(*) FROM parts) + (SELECT COUNT(*) FROM products) "
                     + "+ (SELECT COUNT(*) FROM devices)")) {
            return rs.next() && rs.getLong(1) > 0;
        } catch (SQLException e) {
            return false;
        }
    }

    private static HikariDataSource open(AppConfig.Database cfg) {
        try {
            return new HikariDataSource(RemoteDatabase.hikariConfig(cfg));
        } catch (RuntimeException e) {
            throw new RemoteDatabaseUnavailableException(DatabaseManager.UNREACHABLE_MESSAGE, e);
        }
    }

    /** Paketteki en yeni PostgreSQL migration sürümü. */
    static int bundledVersion(DataSource ds) {
        MigrationInfo[] all = Flyway.configure().dataSource(ds)
                .locations("classpath:" + SqlDialect.POSTGRESQL.migrationDir()).load().info().all();
        return java.util.Arrays.stream(all)
                .filter(m -> m.getVersion() != null)
                .map(MigrationInfo::getVersion).max(Comparator.naturalOrder())
                .map(v -> Integer.parseInt(v.getVersion())).orElse(0);
    }

    // ------------------------------------------------------------------ yerel → uzak

    /**
     * Sunucuyu hazırlar (şemayı kurar/günceller), isteniyorsa yerel veriyi aktarır ve yapılandırmayı uzak moda alır.
     * Önce yerel verinin yedeği alınır; alınamazsa hiçbir şey yapılmaz.
     *
     * @param transfer  true → yerel veri sunucuya aktarılır (dolu sunucuda {@code overwrite} onayı gerekir)
     * @param overwrite sunucudaki mevcut iş verisinin silinip üzerine yazılmasına onay verildi
     */
    public static void switchToRemote(AppConfig.Database cfg, boolean transfer, boolean overwrite,
                                      DatabaseTransfer.Progress progress) throws IOException {
        requireCurrent(SqlDialect.SQLITE);
        // Yerel veri her durumda önce yedeklenir (geri dönüş yolu); alınamazsa dur.
        BackupManager.create(BackupManager.Kind.MANUAL);

        try (HikariDataSource remote = prepareRemote(cfg)) {
            if (transfer) {
                try (HikariDataSource local = new HikariDataSource(DatabaseManager.sqliteConfig(DatabaseManager.databaseFile()))) {
                    DatabaseTransfer.run(local, SqlDialect.SQLITE, remote, SqlDialect.POSTGRESQL,
                            new DatabaseTransfer.Options(overwrite, Servicio.getInstance().getDataFolder()), progress);
                }
            } else {
                // Aktarılmıyorsa da bu bilgisayarın anahtarı sunucudakine uyar (varsa sunucununki benimsenir)
                adoptRemoteKey(remote, cfg);
            }
        }
        commitMode(cfg, DatabaseMode.REMOTE);
    }

    /** Sunucuyu açar, Servicio'ya ait olduğunu doğrular ve şemayı bu sürüme getirir (başka uygulamanın veritabanına dokunmaz). */
    static HikariDataSource prepareRemote(AppConfig.Database cfg) {
        HikariDataSource ds = open(cfg);
        try {
            try (Connection c = ds.getConnection()) {
                DatabaseManager.checkRemoteIsServicio(c);
            } catch (SQLException e) {
                throw new RemoteDatabaseUnavailableException(DatabaseManager.UNREACHABLE_MESSAGE, e);
            }
            DatabaseManager.checkRemoteSchemaNotNewer(ds, String.valueOf(bundledVersion(ds)));
            Flyway.configure().dataSource(ds).locations("classpath:" + SqlDialect.POSTGRESQL.migrationDir())
                    .baselineOnMigrate(false).load().migrate();
            return ds;
        } catch (RuntimeException e) {
            ds.close();
            throw e;
        }
    }

    private static void adoptRemoteKey(DataSource remote, AppConfig.Database cfg) {
        String plain = cfg.password();
        if (RemoteSecrets.syncOnConnect(remote, Servicio.getInstance().getDataFolder()) == RemoteSecrets.KeyOutcome.REPLACED) {
            cfg.setPassword(plain);
        }
    }

    // ------------------------------------------------------------------ uzak → yerel

    /**
     * Yapılandırmayı yerel moda alır. {@code download} true ise sunucudaki veri yerel veritabanına indirilir:
     * mevcut yerel veritabanı dosyası {@code .before-remote-...} adıyla kenara alınır (yedek) ve yeni dosya
     * sunucudaki veriyle kurulur; hata olursa eski dosya geri konur.
     */
    public static void switchToLocal(boolean download, DatabaseTransfer.Progress progress) throws IOException {
        requireCurrent(SqlDialect.POSTGRESQL);
        AppConfig.Database cfg = AppSettings.get().getDatabase();
        if (download) {
            DataSource remote = DatabaseManager.activeRemoteDataSource();
            if (remote == null) throw new RemoteDatabaseUnavailableException(DatabaseManager.UNREACHABLE_MESSAGE, null);
            String plain = cfg.password(); // sunucunun anahtarı yerele yazılırsa şifre yeniden şifrelenir
            File db = DatabaseManager.databaseFile();
            db.getParentFile().mkdirs();
            List<Path[]> aside = setAside(db);
            try {
                int version = DatabaseManager.appliedSchemaVersion(remote);
                try (HikariDataSource local = new HikariDataSource(DatabaseManager.sqliteConfig(db))) {
                    Flyway.configure().dataSource(local).locations("classpath:" + SqlDialect.SQLITE.migrationDir())
                            .target(MigrationVersion.fromVersion(String.valueOf(version))).load().migrate();
                    DatabaseTransfer.run(remote, SqlDialect.POSTGRESQL, local, SqlDialect.SQLITE,
                            new DatabaseTransfer.Options(true, Servicio.getInstance().getDataFolder()), progress);
                }
            } catch (RuntimeException e) {
                log.error("Sunucudaki veri yerele indirilemedi, önceki yerel veritabanı geri konuyor", e);
                for (String suffix : new String[]{"", "-wal", "-shm"}) Files.deleteIfExists(Path.of(db + suffix));
                for (Path[] pair : aside) Files.move(pair[1], pair[0], StandardCopyOption.REPLACE_EXISTING);
                throw e;
            }
            cfg.setPassword(plain);
        }
        commitMode(cfg, DatabaseMode.LOCAL);
    }

    /** Mevcut yerel veritabanı dosyalarını (varsa) yanlarına {@code .before-remote-<zaman>} ekleyerek kenara alır. */
    private static List<Path[]> setAside(File db) throws IOException {
        String stamp = LocalDateTime.now().format(STAMP);
        List<Path[]> moved = new java.util.ArrayList<>();
        for (String suffix : new String[]{"", "-wal", "-shm"}) {
            Path from = Path.of(db + suffix);
            if (!Files.exists(from)) continue;
            Path to = Path.of(db + suffix + ".before-remote-" + stamp);
            Files.move(from, to);
            moved.add(new Path[]{from, to});
        }
        return moved;
    }

    // ------------------------------------------------------------------ ortak

    private static void commitMode(AppConfig.Database cfg, DatabaseMode mode) {
        AppConfig.Database stored = AppSettings.get().getDatabase();
        if (stored != cfg) {
            stored.setHost(cfg.getHost());
            stored.setPort(cfg.getPort());
            stored.setDatabase(cfg.getDatabase());
            stored.setUser(cfg.getUser());
            stored.setEncryptedPassword(cfg.getEncryptedPassword());
            stored.setSslMode(cfg.getSslMode());
        }
        stored.setMode(mode);
        AppSettings.save();
        log.info("Veritabanı modu {} olarak kaydedildi; yeniden başlatma gerekir.", mode);
    }

    private static void requireCurrent(SqlDialect expected) {
        if (SqlDialect.current() != expected) {
            throw new ValidationException(expected == SqlDialect.SQLITE
                    ? "Bu işlem yalnızca yerel moddayken yapılabilir." : "Bu işlem yalnızca uzak moddayken yapılabilir.");
        }
    }
}
