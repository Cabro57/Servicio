package tr.cabro.servicio.database;

import lombok.extern.slf4j.Slf4j;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.output.MigrateResult;
import org.jdbi.v3.core.HandleCallback;
import org.jdbi.v3.core.HandleConsumer;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.sqlite3.SQLitePlugin;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import tr.cabro.servicio.Servicio;
import tr.cabro.servicio.database.argument.BooleanArgumentFactory;
import tr.cabro.servicio.database.argument.LocalDateTimeArgumentFactory;
import tr.cabro.servicio.database.mapper.SQLiteBigDecimalMapper;
import tr.cabro.servicio.database.mapper.SQLiteDateMapper;
import tr.cabro.servicio.database.mapper.SQLiteDateTimeMapper;
import tr.cabro.servicio.settings.AppConfig;
import tr.cabro.servicio.settings.AppSettings;

import java.io.File;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.function.BooleanSupplier;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
public class DatabaseManager {

    /** Sunucuya ulaşılamadığında gösterilen ortak ileti. */
    static final String UNREACHABLE_MESSAGE = "Veritabanı sunucusuna bağlanılamadı. Adres, port, kullanıcı ve şifreyi ve "
            + "sunucunun açık olduğunu denetleyin.";


    private static HikariDataSource dataSource;
    private static final String DB_FILE_NAME = "database.db";
    private static Jdbi jdbi;
    private static volatile boolean restoring;
    private static volatile String latestSchemaVersion;
    /** Açık olan veritabanının lehçesi; mod değişikliği yeniden başlatma gerektirdiği için süreç boyunca sabit. */
    private static volatile SqlDialect dialect = SqlDialect.SQLITE;
    /** Lisans yazmaya izin veriyor mu (bkz. {@link WriteGuard}). */
    private static volatile BooleanSupplier writable = () -> true;

    // --- BAŞLATMA VE AYARLAR (Config + Initializer Birleşimi) ---

    public static void initialize() {
        try {
            AppConfig.Database dbConfig = AppSettings.get().getDatabase();
            dialect = SqlDialect.of(dbConfig.getMode());

            boolean isFirstRun;
            if (dialect == SqlDialect.POSTGRESQL) {
                dataSource = connectRemote(dbConfig);
                isFirstRun = false; // sunucudaki şemayı Flyway/appliedSchemaVersion belirler
            } else {
                File dbFile = databaseFile();
                File dbFolder = dbFile.getParentFile();
                if (!dbFolder.exists()) dbFolder.mkdirs();
                isFirstRun = !dbFile.exists();
                dataSource = new HikariDataSource(sqliteConfig(dbFile));
            }

            // Jdbi bir kez kurulur ve bağlantıyı her seferinde o anki havuzdan ister. Geri yüklemede havuz
            // yenilense de servislerin ve ekranların elindeki repository'ler kapanmış havuza bağlı kalmaz.
            if (jdbi == null) {
                jdbi = configureJdbi(Jdbi.create(DatabaseManager::guardedConnection), dialect);
            }

            // 3. Şema zaten güncelse Flyway'i hiç yükleme (bkz. bundledSchemaVersion)
            if (!isFirstRun) {
                Integer bundled = bundledSchemaVersion();
                if (bundled != null && bundled.equals(appliedSchemaVersion())) {
                    latestSchemaVersion = String.valueOf(bundled);
                    syncRemoteKey();
                    log.info("Veritabanı şeması güncel (v{}), migration denetimi atlandı.", bundled);
                    return;
                }
            }

            // 4. Migration (Flyway) ve migration öncesi yedek
            // Uzak modda baselineOnMigrate KAPALI: başka bir uygulamanın tabloları olan dolu bir veritabanına
            // baseline atılıp V30 onların üstüne uygulanmasın (bkz. checkRemoteIsServicio).
            Flyway flyway = Flyway.configure()
                    .dataSource(dataSource)
                    .locations("classpath:" + dialect.migrationDir())
                    .baselineOnMigrate(dialect == SqlDialect.SQLITE)
                    .load();

            MigrationInfoService info = flyway.info();
            latestSchemaVersion = Arrays.stream(info.all())
                    .filter(m -> m.getState().isResolved() && m.getVersion() != null)
                    .map(MigrationInfo::getVersion)
                    .max(Comparator.naturalOrder())
                    .map(MigrationVersion::getVersion)
                    .orElse(null);

            if (dialect == SqlDialect.POSTGRESQL) {
                checkRemoteSchemaNotNewer(dataSource, latestSchemaVersion);
            }

            // Yalnızca gerçekten bekleyen migration varsa; her açılışta alınıp bir öncekini ezmesin.
            // Uzak modda yedek kopya aşama 5'te (DatabaseTransfer) gelecek; SQLite dosyası kopyalanamaz.
            // Uzak modda yalnızca sunucuda zaten bir Servicio şeması varsa (boş sunucuda yedeklenecek veri yok).
            if (!isFirstRun && info.pending().length > 0
                    && (dialect == SqlDialect.SQLITE || appliedSchemaVersion() != null)) {
                log.info("Migration öncesi güvenlik yedeği alınıyor...");
                BackupManager.createQuietly(BackupManager.Kind.PRE_MIGRATE);
            }

            MigrateResult result = flyway.migrate();

            if (result.migrationsExecuted > 0) {
                log.info("Migration tamamlandı. Versiyon: {} -> {}",
                        result.initialSchemaVersion, result.targetSchemaVersion);
            }
            syncRemoteKey();

        } catch (RemoteDatabaseException e) {
            // Kullanıcıya anlatılabilir uzak veritabanı hatası: açılış akışı ayrı yakalar (yığın izi yok)
            closeQuietly();
            dialect = SqlDialect.SQLITE; // başarısız açılıştan sonra yerel moda dönülebilsin (bkz. Servicio açılış akışı)
            log.error("Uzak veritabanı kullanılamıyor: {}", e.getMessage());
            throw e;
        } catch (Exception e) {
            if (dialect == SqlDialect.POSTGRESQL && isConnectionFailure(e)) {
                closeQuietly();
                dialect = SqlDialect.SQLITE;
                RemoteDatabaseUnavailableException unavailable = new RemoteDatabaseUnavailableException(
                        UNREACHABLE_MESSAGE, e);
                log.error("Uzak veritabanına bağlanılamadı", e);
                throw unavailable;
            }
            log.error("Veritabanı başlatma hatası", e);
            throw new RuntimeException(e);
        }
    }

    /**
     * Uzak havuzu açar ve Servicio'ya ait bir veritabanı olduğunu doğrular. Havuz bağlantı kuramazsa
     * {@link RemoteDatabaseUnavailableException} fırlatır.
     */
    private static HikariDataSource connectRemote(AppConfig.Database dbConfig) {
        log.info("Uzak veritabanı (PostgreSQL) kullanılıyor: {}:{}/{}",
                dbConfig.getHost(), dbConfig.getPort(), dbConfig.getDatabase());
        HikariDataSource ds;
        try {
            ds = new HikariDataSource(RemoteDatabase.hikariConfig(dbConfig));
        } catch (RuntimeException e) {
            throw new RemoteDatabaseUnavailableException(
                    UNREACHABLE_MESSAGE, e);
        }
        try (Connection c = ds.getConnection()) {
            checkRemoteIsServicio(c);
        } catch (SQLException e) {
            ds.close();
            throw new RemoteDatabaseUnavailableException("Veritabanı sunucusuna bağlanılamadı.", e);
        } catch (RuntimeException e) {
            ds.close();
            throw e;
        }
        return ds;
    }

    /**
     * Uzak veritabanı ya boş (Flyway kuracak) ya da zaten Servicio'nun olmalı. Boş değilse ve Servicio'ya
     * ait görünmüyorsa reddedilir; Flyway başka bir uygulamanın tabloları üstüne şema kurmaz.
     */
    static void checkRemoteIsServicio(Connection c) throws SQLException {
        java.util.Set<String> tables = tableNames(c);
        if (tables.isEmpty()) return;
        boolean servicio = tables.contains("flyway_schema_history")
                && tables.contains("work_orders") && tables.contains("app_settings");
        if (!servicio) {
            throw new RemoteDatabaseRejectedException(RemoteDatabaseRejectedException.Reason.NOT_SERVICIO,
                    "Bu veritabanı boş değil ve Servicio'ya ait değil.");
        }
    }

    /** Geçerli şemadaki tablo adları (PostgreSQL). */
    static java.util.Set<String> tableNames(Connection c) throws SQLException {
        java.util.Set<String> tables = new java.util.HashSet<>();
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT table_name FROM information_schema.tables "
                     + "WHERE table_schema = current_schema() AND table_type = 'BASE TABLE'")) {
            while (rs.next()) tables.add(rs.getString(1));
        }
        return tables;
    }

    /** Sunucudaki şema bu uygulamadan yeniyse bağlanmayı reddeder (eski istemci veriyi bozmasın). */
    static void checkRemoteSchemaNotNewer(javax.sql.DataSource ds, String latestBundled) {
        Integer applied = appliedSchemaVersion(ds);
        if (applied == null || latestBundled == null) return;
        if (applied > Integer.parseInt(latestBundled)) {
            throw new RemoteDatabaseRejectedException(RemoteDatabaseRejectedException.Reason.SCHEMA_TOO_NEW,
                    "Sunucudaki veritabanı daha yeni bir Servicio sürümüyle güncellenmiş. "
                            + "Bu bilgisayardaki uygulamayı güncelleyin.");
        }
    }

    private static boolean isConnectionFailure(Throwable t) {
        for (; t != null; t = t.getCause()) {
            if (t instanceof java.sql.SQLTransientConnectionException
                    || t instanceof java.sql.SQLNonTransientConnectionException) return true;
            if (t instanceof SQLException se && se.getSQLState() != null
                    && (se.getSQLState().startsWith("08") || se.getSQLState().startsWith("28"))) return true;
        }
        return false;
    }

    private static void closeQuietly() {
        try {
            if (dataSource != null) dataSource.close();
        } catch (Exception ignored) {
            // zaten başarısız bir açılış; asıl hata fırlatılacak
        }
        dataSource = null;
    }

    /** Eklentileri, argüman fabrikalarını ve sütun eşleyicilerini kurar (testler de aynı ayarı kullanır). */
    static Jdbi configureJdbi(Jdbi jdbi, SqlDialect dialect) {
        jdbi.installPlugin(new SqlObjectPlugin());
        if (dialect == SqlDialect.SQLITE) jdbi.installPlugin(new SQLitePlugin());
        jdbi.registerArgument(new LocalDateTimeArgumentFactory());
        jdbi.registerArgument(new BooleanArgumentFactory());
        jdbi.registerColumnMapper(LocalDateTime.class, new SQLiteDateTimeMapper());
        jdbi.registerColumnMapper(LocalDate.class, new SQLiteDateMapper());
        jdbi.registerColumnMapper(BigDecimal.class, new SQLiteBigDecimalMapper());
        return jdbi;
    }

    /** Uzak modda cihaz erişim anahtarını sunucuyla eşitler (bkz. {@link RemoteSecrets}). */
    private static void syncRemoteKey() {
        if (dialect != SqlDialect.POSTGRESQL) return;
        AppConfig.Database cfg = AppSettings.get().getDatabase();
        String plainPassword = cfg.password(); // eski anahtarla çözülür; anahtar değişirse yeniden şifrelenir
        if (RemoteSecrets.syncOnConnect(dataSource, Servicio.getInstance().getDataFolder())
                == RemoteSecrets.KeyOutcome.REPLACED) {
            cfg.setPassword(plainPassword);
            AppSettings.save();
            log.info("Yerel anahtar sunucudakiyle değiştirildi; sunucu şifresi yeni anahtarla yeniden şifrelendi.");
        }
    }

    static HikariConfig sqliteConfig(File dbFile) {
        // Native kütüphane her açılışta geçici klasöre çıkarılmasın (ilk bağlantıdan önce olmalı)
        SqliteNativeLibrary.prepare(Servicio.getInstance().getDataFolder());

        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:sqlite:" + dbFile.getAbsolutePath());

        config.setPoolName("Servicio-SQLite-Pool");
        config.setMaximumPoolSize(1); // SQLite için tek bağlantı
        config.setConnectionTimeout(30000);
        config.setLeakDetectionThreshold(2000);

        // Performans Ayarları (WAL Modu)
        config.addDataSourceProperty("journal_mode", "WAL");
        config.addDataSourceProperty("synchronous", "NORMAL");
        config.addDataSourceProperty("foreign_keys", "true");
        config.addDataSourceProperty("busy_timeout", "30000");
        return config;
    }

    /** Uzak (PostgreSQL) modda açık havuz; yerel modda ya da kapalıyken {@code null}. */
    static javax.sql.DataSource activeRemoteDataSource() {
        HikariDataSource ds = dataSource;
        return dialect == SqlDialect.POSTGRESQL && ds != null && !ds.isClosed() ? ds : null;
    }

    /** Açık veritabanının SQL lehçesi (bkz. {@link SqlDialect#current()}). */
    static SqlDialect dialect() {
        return dialect;
    }

    /** Yalnızca testler için: aynı süreçte iki lehçeyi sırayla denemek. Üretim kodu çağırmaz. */
    static void useDialectForTesting(SqlDialect d) {
        dialect = d;
    }

    /** Yalnızca testler için: uzak mod havuzunu verilen havuza bağlar (RemoteFiles/RemoteSecrets bunu kullanır). */
    static void useRemoteDataSourceForTesting(HikariDataSource ds) {
        dataSource = ds;
        dialect = ds == null ? SqlDialect.SQLITE : SqlDialect.POSTGRESQL;
    }

    /** Yalnızca testler için: servis katmanını (DatabaseManager.inTransaction) verilen Jdbi'ya bağlar. */
    static void useJdbiForTesting(Jdbi testJdbi, SqlDialect d) {
        jdbi = testJdbi;
        dialect = d;
    }

    /** {@code db/migration/V<n>__*.sql} adlarıyla birebir eşleşir. */
    private static final Pattern MIGRATION_FILE = Pattern.compile("V(\\d+)__.+\\.sql");

    /**
     * Uygulama jar'ındaki en yüksek migration sürümü. Flyway'in kendisi her açılışta ~550 ms harcıyor
     * (sınıf yükleme + classpath taraması + info/migrate); şema güncelken bu süre boşa gidiyordu.
     * <p>
     * {@code null} döner (ve Flyway her zamanki gibi tam çalışır) şu durumlarda:
     * <ul>
     *   <li>jar dışından (IDE, {@code target/classes}) çalışılıyorsa: geliştirmede Flyway'in checksum
     *       doğrulaması devrede kalsın,</li>
     *   <li>klasörde {@code V<tamsayı>__} kalıbına uymayan bir .sql varsa (ör. {@code V31_1__}, {@code R__}):
     *       sürüm karşılaştırması güvenilir olmaz,</li>
     *   <li>jar okunamazsa.</li>
     * </ul>
     */
    private static Integer bundledSchemaVersion() {
        final String migrationDir = dialect.migrationDir() + "/";
        try {
            var source = DatabaseManager.class.getProtectionDomain().getCodeSource();
            if (source == null) return null;
            File jarFile = new File(source.getLocation().toURI());
            if (!jarFile.isFile()) return null;

            int max = -1;
            try (JarFile jar = new JarFile(jarFile)) {
                Enumeration<JarEntry> entries = jar.entries();
                while (entries.hasMoreElements()) {
                    String name = entries.nextElement().getName();
                    if (!name.startsWith(migrationDir) || name.length() == migrationDir.length()) continue;
                    String file = name.substring(migrationDir.length());
                    if (file.endsWith("/")) continue;
                    Matcher m = MIGRATION_FILE.matcher(file);
                    if (!m.matches()) return null;
                    max = Math.max(max, Integer.parseInt(m.group(1)));
                }
            }
            return max >= 0 ? max : null;
        } catch (Exception e) {
            log.debug("Paketteki migration sürümü okunamadı; Flyway tam çalışacak.", e);
            return null;
        }
    }

    /**
     * Veritabanına başarıyla uygulanmış en yüksek migration sürümü. Başarısız kalmış bir migration
     * kaydı varsa ya da tablo okunamazsa {@code null}: Flyway durumu kendisi ele alsın.
     */
    private static Integer appliedSchemaVersion() {
        return appliedSchemaVersion(dataSource);
    }

    static Integer appliedSchemaVersion(javax.sql.DataSource ds) {
        // FALSE/TRUE her iki lehçede geçerli (SQLite 3.23+, PostgreSQL boolean); "success = 0" PostgreSQL'de hata verir
        String sql = "SELECT CASE WHEN EXISTS (SELECT 1 FROM flyway_schema_history WHERE success = FALSE) THEN NULL "
                + "ELSE (SELECT MAX(CAST(version AS INTEGER)) FROM flyway_schema_history "
                + "WHERE success = TRUE AND version IS NOT NULL) END";
        try (Connection conn = ds.getConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            if (!rs.next()) return null;
            int v = rs.getInt(1);
            return rs.wasNull() ? null : v;
        } catch (SQLException e) {
            return null;
        }
    }

    public static void shutdown() {
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
    }

    public static Connection getConnection() throws SQLException {
        if (restoring) throw new SQLException("Yedek geri yükleniyor; veritabanı geçici olarak kapalı.");
        if (dataSource == null || dataSource.isClosed()) initialize();
        return dataSource.getConnection();
    }

    /** Servislerin ve ekranların bütün kayıtları bu denetimden geçer. */
    public static void setWritable(BooleanSupplier supplier) {
        writable = supplier;
    }

    static Connection guardedConnection() throws SQLException {
        Connection connection = getConnection();
        return writable.getAsBoolean() ? connection : WriteGuard.readOnly(connection);
    }

    /** Bağlantı havuzu durumu: {aktif, boşta, toplam}; havuz yoksa sıfırlar (Kaynak Kullanımı sayfası). */
    public static int[] poolStats() {
        try {
            if (dataSource != null && dataSource.getHikariPoolMXBean() != null) {
                var pool = dataSource.getHikariPoolMXBean();
                return new int[]{pool.getActiveConnections(), pool.getIdleConnections(), pool.getTotalConnections()};
            }
        } catch (Exception ignored) {
            // Havuz kapanırken okunamayabilir; sayfa "—" gösterir.
        }
        return new int[]{0, 0, 0};
    }

    public static Jdbi getJdbi() {
        if (restoring) throw new IllegalStateException("Yedek geri yükleniyor; veritabanı geçici olarak kapalı.");
        if (jdbi == null) initialize();
        return jdbi;
    }

    /**
     * Birden fazla repository'nin tek atomik işlemde yazması gerektiğinde kullanılır
     * (örn. POS satışı: sales + sale_items + stock_movements + payments).
     * <p>
     * {@code jdbi.onDemand(...)} ile alınan repository'ler HER ÇAĞRIDA kendi handle'ını
     * açar ve ortak transaction'a GİRMEZ. Bu yüzden transaction içinde kullanılacak
     * repository'ler {@code handle.attach(XRepository.class)} ile alınmalıdır:
     * <pre>{@code
     * DatabaseManager.inTransaction(handle -> {
     *     SaleRepository saleRepo = handle.attach(SaleRepository.class);
     *     ...
     *     return sale;
     * });
     * }</pre>
     */
    public static <R, X extends Exception> R inTransaction(HandleCallback<R, X> callback) throws X {
        return getJdbi().inTransaction(callback);
    }

    /** {@link #inTransaction} ile aynı, dönüş değeri olmayan işlemler için. */
    public static <X extends Exception> void useTransaction(HandleConsumer<X> consumer) throws X {
        getJdbi().useTransaction(consumer);
    }

    // --- GERİ YÜKLEME DESTEĞİ (bkz. BackupManager) ---

    /** Canlı veritabanı dosyası. */
    public static File databaseFile() {
        return new File(new File(Servicio.getInstance().getDataFolder(), "database"), DB_FILE_NAME);
    }

    /** Uygulamanın bildiği en yeni şema sürümü (ör. "28"); daha yeni sürümün yedeğini reddetmek için. */
    public static String getLatestSchemaVersion() {
        return latestSchemaVersion;
    }

    /**
     * Havuzu kapatır ve geri yükleme bitene kadar yeniden açılmasını engeller. Bu sırada bağlantı
     * isteyen arka plan işi, kapalı havuzu sessizce eski dosyayla yeniden açmak yerine hata alır.
     */
    static void beginRestore() {
        restoring = true;
        shutdown();
    }

    static void endRestore() {
        restoring = false;
    }
}
