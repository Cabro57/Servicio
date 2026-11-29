package tr.cabro.servicio.database;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.sqlite.SQLiteJDBCLoader;
import org.sqlite.util.OSInfo;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * sqlite-jdbc'nin native kütüphanesini veri klasöründe bir kez hazırlar.
 * <p>
 * sqlite-jdbc varsayılan olarak her açılışta kütüphaneyi ({@code sqlitejdbc.dll} /
 * {@code libsqlitejdbc.so}, ~1 MB) jar'dan geçici klasöre çıkarıp yükler: ölçümde ilk bağlantı
 * ~185 ms yerine hazır dosyayla ~70 ms sürüyor. Linux'ta {@code /tmp} {@code noexec} bağlanmışsa
 * varsayılan yol hiç çalışmaz.
 * <p>
 * Dosya sürüme göre ayrı klasöre yazılır ({@code native/sqlite-jdbc-<sürüm>/<os>/<arch>/}); güncelleme
 * sqlite-jdbc'yi yükseltince yenisi çıkarılır, eskiler silinir. Bir şey ters giderse özellik
 * ayarlanmaz ve sqlite-jdbc kendi varsayılan yöntemine döner; hazır dosya yüklenemezse de
 * sqlite-jdbc jar'dan çıkarmaya kendisi geri düşer.
 */
final class SqliteNativeLibrary {

    private static final Logger log = LoggerFactory.getLogger(SqliteNativeLibrary.class);
    private static final String DIR_PREFIX = "sqlite-jdbc-";
    private static boolean prepared;

    private SqliteNativeLibrary() {}

    /** İlk veritabanı bağlantısından önce çağrılmalı; sonraki çağrılar etkisizdir. */
    static synchronized void prepare(File dataFolder) {
        if (prepared) return;
        prepared = true;
        if (System.getProperty("org.sqlite.lib.path") != null) return; // dışarıdan verilmiş

        try {
            String osFolder = OSInfo.getNativeLibFolderPathForCurrentOS();
            String libName = System.mapLibraryName("sqlitejdbc");
            String version = SQLiteJDBCLoader.getVersion();
            File nativeRoot = new File(dataFolder, "native");
            File dir = new File(new File(nativeRoot, DIR_PREFIX + version), osFolder);
            File lib = new File(dir, libName);

            if (!lib.isFile()) {
                String resource = "/org/sqlite/native/" + osFolder + "/" + libName;
                try (InputStream in = SQLiteJDBCLoader.class.getResourceAsStream(resource)) {
                    if (in == null) {
                        log.warn("SQLite native kütüphanesi jar'da bulunamadı ({}); varsayılan yükleme kullanılacak.", resource);
                        return;
                    }
                    Files.createDirectories(dir.toPath());
                    // Yarım kalmış dosya hiç görünmesin: önce geçici dosyaya, sonra tek adımda yerine.
                    Path tmp = Files.createTempFile(dir.toPath(), libName, ".part");
                    try {
                        Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
                        Files.move(tmp, lib.toPath(), StandardCopyOption.ATOMIC_MOVE);
                    } finally {
                        Files.deleteIfExists(tmp);
                    }
                }
                deleteOtherVersions(nativeRoot, DIR_PREFIX + version);
                log.info("SQLite native kütüphanesi hazırlandı: {}", lib.getAbsolutePath());
            }

            System.setProperty("org.sqlite.lib.path", dir.getAbsolutePath());
            System.setProperty("org.sqlite.lib.name", libName);
        } catch (Throwable e) {
            log.warn("SQLite native kütüphanesi hazırlanamadı; varsayılan yükleme kullanılacak: {}", e.toString());
        }
    }

    private static void deleteOtherVersions(File nativeRoot, String keep) {
        File[] dirs = nativeRoot.listFiles(f -> f.isDirectory() && f.getName().startsWith(DIR_PREFIX)
                && !f.getName().equals(keep));
        if (dirs == null) return;
        for (File d : dirs) {
            try (var walk = Files.walk(d.toPath())) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            } catch (Exception e) {
                // Kullanımdaki eski dosya silinemeyebilir (Windows); bir sonraki sürümde yeniden denenir.
                log.debug("Eski SQLite native klasörü silinemedi: {}", d, e);
            }
        }
    }
}
