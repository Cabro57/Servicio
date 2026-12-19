package tr.cabro.servicio.database;

import com.zaxxer.hikari.HikariConfig;
import tr.cabro.servicio.settings.AppConfig;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/** Uzak PostgreSQL bağlantısının JDBC adresi ve havuz ayarları. */
public final class RemoteDatabase {

    /** PostgreSQL JDBC sürücüsünün {@code sslmode} değerleri. */
    public static final Set<String> SSL_MODES =
            Set.of("disable", "allow", "prefer", "require", "verify-ca", "verify-full");

    /** Uzak modda en fazla bağlantı sayısı (SQLite'ta tek bağlantı). */
    public static final int MAX_POOL_SIZE = 4;

    private RemoteDatabase() {}

    /**
     * {@code stringtype=unspecified}: tarihler {@code VARCHAR} olarak (ISO metni) bağlanıyor; bu ayarla
     * sunucu parametre tipini sütundan çıkarır ve {@code TIMESTAMP} sütunlarıyla karşılaştırma çalışır.
     */
    public static String jdbcUrl(AppConfig.Database db) {
        String ssl = SSL_MODES.contains(db.getSslMode()) ? db.getSslMode() : "prefer";
        return "jdbc:postgresql://" + db.getHost().trim() + ":" + db.getPort() + "/" + encode(db.getDatabase().trim())
                + "?stringtype=unspecified&ApplicationName=Servicio&sslmode=" + ssl;
    }

    /** Havuz ayarları; bağlantı bilgisi {@code db}'den gelir. Şifre burada çözülür. */
    public static HikariConfig hikariConfig(AppConfig.Database db) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(jdbcUrl(db));
        config.setUsername(db.getUser());
        config.setPassword(db.password());
        config.setPoolName("Servicio-PostgreSQL-Pool");
        config.setMaximumPoolSize(MAX_POOL_SIZE);
        config.setMinimumIdle(1);
        config.setConnectionTimeout(10_000);
        config.setLeakDetectionThreshold(2000);
        // SQLite'ın CURRENT_TIMESTAMP değeri UTC; oturum da UTC açılır ki iki modda saat aynı olsun
        // lock_timeout: başka bir bilgisayarın tuttuğu kayıt kilidini sonsuza kadar beklemez (55P03 → ortak çakışma mesajı)
        config.setConnectionInitSql("SET TIME ZONE 'UTC'; SET lock_timeout = '10s'");
        return config;
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
