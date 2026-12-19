package tr.cabro.servicio.database;

import lombok.extern.slf4j.Slf4j;

import javax.sql.DataSource;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Uzak modda veri klasöründeki görsellerin (işletme logosu, profil fotoğrafı) PostgreSQL'deki
 * {@code app_files} tablosuyla eşitlenmesi. Veritabanında yalnızca dosya adı tutulduğu için diğer
 * bilgisayarlarda görsel olmazdı; içerik sunucuda saklanır, her bilgisayar kendi veri klasörüne indirir.
 * <p>
 * Yerel dosyanın değişme zamanı, sunucudaki {@code updated_at} ile aynı tutulur (yükleme ve indirmeden
 * sonra eşitlenir); karşılaştırma bu sayede bilgisayar saatlerinden bağımsızdır.
 */
@Slf4j
public final class RemoteFiles {

    public static final String LOGOS = "logos";
    public static final String PROFILES = "profiles";

    private static final long MAX_BYTES = 20L * 1024 * 1024;
    private static final long TOLERANCE_MS = 2000;
    private static final long RECHECK_NANOS = 30_000_000_000L;

    private static final Map<String, Long> LAST_CHECK = new ConcurrentHashMap<>();

    private RemoteFiles() {
    }

    /** Dizin ve ad güvenli mi (yol kaçışı yok, bilinen klasör). */
    static boolean isSafe(String dir, String name) {
        return (LOGOS.equals(dir) || PROFILES.equals(dir)) && name != null && !name.isBlank()
                && new File(name).getName().equals(name) && !name.equals("..") && !name.equals(".");
    }

    // ------------------------------------------------------------------ bağlantı düzeyi (aktarım kullanır)

    /** Dosyayı sunucuya yazar; yerel dosyanın zamanını sunucudakiyle eşitler. */
    static void upload(Connection c, String dir, String name, File file) throws SQLException, IOException {
        if (file.length() > MAX_BYTES) throw new IOException("Görsel çok büyük: " + file.getName());
        byte[] bytes = Files.readAllBytes(file.toPath());
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO app_files (dir, name, content, updated_at) "
                + "VALUES (?, ?, ?, CURRENT_TIMESTAMP AT TIME ZONE 'UTC') "
                + "ON CONFLICT (dir, name) DO UPDATE SET content = EXCLUDED.content, updated_at = EXCLUDED.updated_at "
                + "RETURNING (EXTRACT(EPOCH FROM updated_at) * 1000)::bigint")) {
            ps.setString(1, dir);
            ps.setString(2, name);
            ps.setBytes(3, bytes);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) file.setLastModified(rs.getLong(1));
            }
        }
    }

    /** Sunucudaki dosyayı yerel klasöre indirir. @return sunucuda varsa true */
    static boolean download(Connection c, String dir, String name, File target) throws SQLException, IOException {
        try (PreparedStatement ps = c.prepareStatement("SELECT content, (EXTRACT(EPOCH FROM updated_at) * 1000)::bigint "
                + "FROM app_files WHERE dir = ? AND name = ?")) {
            ps.setString(1, dir);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return false;
                File parent = target.getParentFile();
                if (parent != null) Files.createDirectories(parent.toPath());
                File tmp = new File(parent, name + ".tmp");
                Files.write(tmp.toPath(), rs.getBytes(1));
                tmp.setLastModified(rs.getLong(2));
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                return true;
            }
        }
    }

    /** Sunucudaki dosyanın değişme zamanı (ms, UTC); yoksa -1. */
    static long remoteMillis(Connection c, String dir, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT (EXTRACT(EPOCH FROM updated_at) * 1000)::bigint "
                + "FROM app_files WHERE dir = ? AND name = ?")) {
            ps.setString(1, dir);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : -1;
            }
        }
    }

    /** Sunucudaki tüm görsellerin (dizin, ad) çiftleri. */
    static java.util.List<String[]> listAll(Connection c) throws SQLException {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT dir, name FROM app_files ORDER BY dir, name");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) out.add(new String[]{rs.getString(1), rs.getString(2)});
        }
        return out;
    }

    // ------------------------------------------------------------------ uygulama düzeyi (ProfileImageStore kullanır)

    /** Uzak mod mu ve bu görselin sunucuyla yeniden denetlenmesi gerekiyor mu (30 sn'de bir). */
    public static boolean checkDue(String dir, String name) {
        if (DatabaseManager.activeRemoteDataSource() == null || !isSafe(dir, name)) return false;
        Long last = LAST_CHECK.get(dir + "/" + name);
        return last == null || System.nanoTime() - last > RECHECK_NANOS;
    }

    /**
     * Yerel dosyayı sunucuyla eşitler: yerelde yoksa ya da sunucudaki yeniyse indirir; sunucuda yoksa ya da
     * yerel yeniyse yükler. Arka plan thread'inde çağrılmalıdır (ağ erişimi). Hata fırlatmaz, loglar.
     */
    public static void ensureLocal(String dir, String name, File local) {
        DataSource ds = DatabaseManager.activeRemoteDataSource();
        if (ds == null || !isSafe(dir, name)) return;
        LAST_CHECK.put(dir + "/" + name, System.nanoTime());
        try (Connection c = ds.getConnection()) {
            long remote = remoteMillis(c, dir, name);
            boolean has = local.isFile();
            if (!has && remote >= 0) {
                download(c, dir, name, local);
            } else if (has && remote < 0) {
                upload(c, dir, name, local);
            } else if (has) {
                long mtime = local.lastModified();
                if (mtime > remote + TOLERANCE_MS) upload(c, dir, name, local);
                else if (remote > mtime + TOLERANCE_MS) download(c, dir, name, local);
            }
        } catch (Exception e) {
            log.warn("Görsel sunucuyla eşitlenemedi ({}/{}): {}", dir, name, e.getMessage());
        }
    }

    /** Yeni seçilen görseli sunucuya yükler (arka planda çağrılır). Başarısızsa sonraki {@link #ensureLocal} yeniden dener. */
    public static void uploadQuietly(String dir, String name, File local) {
        DataSource ds = DatabaseManager.activeRemoteDataSource();
        if (ds == null || !isSafe(dir, name) || !local.isFile()) return;
        try (Connection c = ds.getConnection()) {
            upload(c, dir, name, local);
            LAST_CHECK.put(dir + "/" + name, System.nanoTime());
        } catch (Exception e) {
            log.warn("Görsel sunucuya yüklenemedi ({}/{}): {}", dir, name, e.getMessage());
        }
    }
}
