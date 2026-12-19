package tr.cabro.servicio.database;

import lombok.extern.slf4j.Slf4j;
import tr.cabro.servicio.util.CryptoUtil;

import javax.sql.DataSource;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Uzak modda cihaz erişim anahtarının ({@code device-access.key}) bilgisayarlar arasında paylaşımı
 * (spec §7). Anahtar yalnızca PostgreSQL'deki {@code app_secrets} tablosunda tutulur. Veritabanına
 * erişen herkes PIN/şifreleri çözebilir; bu uzak modun güven modelinin parçasıdır.
 * <p>
 * Kurallar: sunucuda anahtar varsa her bilgisayar onu kullanır (farklı yerel anahtar silinmez, yedeklenir);
 * yoksa ilk bağlanan bilgisayar kendi anahtarını yayımlar.
 */
@Slf4j
public final class RemoteSecrets {

    static final String KEY_NAME = "device-access.key";
    static final String KEY_FILE_NAME = "device-access.key";
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private RemoteSecrets() {
    }

    /** Yerel anahtarı sunucuya yazar (varsa üzerine yazar). Yerel anahtar yoksa hiçbir şey yapmaz. */
    static void publish(Connection c, File dataFolder) throws SQLException, IOException {
        File keyFile = new File(dataFolder, KEY_FILE_NAME);
        if (!keyFile.isFile()) return;
        String value = Files.readString(keyFile.toPath()).trim();
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO app_secrets (name, value, updated_at) "
                + "VALUES (?, ?, CURRENT_TIMESTAMP AT TIME ZONE 'UTC') "
                + "ON CONFLICT (name) DO UPDATE SET value = EXCLUDED.value, updated_at = EXCLUDED.updated_at")) {
            ps.setString(1, KEY_NAME);
            ps.setString(2, value);
            ps.executeUpdate();
        }
    }

    /**
     * Sunucudaki anahtarı yerel anahtar dosyasına yazar. Yerelde farklı bir anahtar varsa önce yanına
     * yedeklenir.
     */
    static KeyOutcome adopt(Connection c, File dataFolder) throws SQLException, IOException {
        String remote = read(c);
        if (remote == null) return KeyOutcome.NO_REMOTE_KEY;
        File keyFile = new File(dataFolder, KEY_FILE_NAME);
        if (keyFile.isFile()) {
            String local = Files.readString(keyFile.toPath()).trim();
            if (local.equals(remote)) return KeyOutcome.UNCHANGED;
            File backup = new File(dataFolder, KEY_FILE_NAME + ".bak-" + LocalDateTime.now().format(STAMP));
            Files.copy(keyFile.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING);
            log.warn("Yerel cihaz erişim anahtarı sunucudakinden farklı; {} olarak yedeklendi.", backup.getName());
        }
        File tmp = new File(dataFolder, KEY_FILE_NAME + ".tmp");
        Files.writeString(tmp.toPath(), remote);
        Files.move(tmp.toPath(), keyFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
        CryptoUtil.resetKeyCache();
        return KeyOutcome.REPLACED;
    }

    /** {@link #adopt} sonucu. {@code REPLACED}: yerel anahtar değişti; eski anahtarla şifrelenmiş yerel değerler (config şifresi) yeniden şifrelenmeli. */
    enum KeyOutcome { NO_REMOTE_KEY, UNCHANGED, REPLACED }

    /** Açılışta (uzak mod): sunucuda anahtar varsa benimser, yoksa yerel anahtarı yayımlar. Hata açılışı durdurmaz. */
    static KeyOutcome syncOnConnect(DataSource ds, File dataFolder) {
        try (Connection c = ds.getConnection()) {
            KeyOutcome outcome = adopt(c, dataFolder);
            if (outcome == KeyOutcome.NO_REMOTE_KEY) publish(c, dataFolder);
            return outcome;
        } catch (Exception e) {
            log.error("Cihaz erişim anahtarı sunucuyla eşitlenemedi; PIN/şifre alanları okunamayabilir.", e);
            return KeyOutcome.UNCHANGED;
        }
    }

    /**
     * Yeni bir anahtar üretilirken çağrılır ({@link CryptoUtil}). Uzak modda, başka bir bilgisayar daha
     * önce yayımladıysa onunki kullanılır; yoksa bu yayımlanır. İki bilgisayar aynı anda üretirse tek kazanan olur.
     *
     * @return kullanılacak anahtar (base64); yerel modda ya da hata olursa verilen değer
     */
    public static String shareNewKey(String encodedNew) {
        DataSource ds = DatabaseManager.activeRemoteDataSource();
        if (ds == null) return encodedNew;
        try (Connection c = ds.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO app_secrets (name, value, updated_at) "
                    + "VALUES (?, ?, CURRENT_TIMESTAMP AT TIME ZONE 'UTC') ON CONFLICT (name) DO NOTHING")) {
                ps.setString(1, KEY_NAME);
                ps.setString(2, encodedNew);
                ps.executeUpdate();
            }
            String winner = read(c);
            return winner != null ? winner : encodedNew;
        } catch (SQLException e) {
            log.error("Yeni cihaz erişim anahtarı sunucuyla paylaşılamadı.", e);
            return encodedNew;
        }
    }

    private static String read(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT value FROM app_secrets WHERE name = ?")) {
            ps.setString(1, KEY_NAME);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1).trim() : null;
            }
        }
    }
}
