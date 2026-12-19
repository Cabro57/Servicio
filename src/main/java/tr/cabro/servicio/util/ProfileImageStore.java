package tr.cabro.servicio.util;

import lombok.extern.slf4j.Slf4j;
import com.formdev.flatlaf.util.SystemFileChooser;
import tr.cabro.servicio.Servicio;
import tr.cabro.servicio.application.utils.ScaledImageIcon;
import tr.cabro.servicio.database.RemoteFiles;
import tr.cabro.servicio.service.DbExecutor;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Kullanıcının seçtiği görselleri (profil fotoğrafı, işletme logosu) veri klasörüne kopyalar.
 * <p>
 * Veritabanında yalnızca dosya ADI saklanır, tam yol değil — böylece veri klasörü taşınsa da
 * görseller bulunabilir. Aynı akış hem ilk kurulum ekranında hem profil/ayar panellerinde
 * kullanılıyordu; tek yerde toplandı.
 * <p>
 * Görselleri arayüze yükleme işi de buradadır ({@link #loadThen}). Dosya arka plan thread'inde
 * okunur, en uzun kenarı {@value #MAX_EDGE} piksele indirilir ve önbelleğe alınır. Eskiden logo
 * ve profil resmi EDT'de {@code new ImageIcon(dosya)} ile okunuyordu; {@code MediaTracker}
 * beklemesi yavaş makinelerde (Linux müşteri logu) kilit ekranında ve menü başlığında saniyelerce
 * takılma yapıyordu.
 */
@Slf4j
public final class ProfileImageStore {

    /** Profil fotoğraflarının tutulduğu alt klasör. */
    public static final String PROFILES_DIR = "profiles";

    /** İşletme logosunun tutulduğu alt klasör. */
    public static final String LOGOS_DIR = "logos";

    /** Arayüzde tutulan kopyanın en uzun kenarı (piksel). En büyük kullanım 2x ölçekte bile bunu aşmaz. */
    private static final int MAX_EDGE = 512;

    /** Dosya yolu → çözülmüş görsel. Dosya değişince (tarih/boy) kayıt geçersiz sayılır. */
    private static final Map<String, Cached> CACHE = new ConcurrentHashMap<>();

    private static final ExecutorService LOADER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Servicio-ImageLoader");
        t.setDaemon(true);
        return t;
    });

    private record Cached(long modified, long length, BufferedImage image) {}

    private ProfileImageStore() {}

    /** Görselin bulunduğu klasör (yoksa oluşturulmaz — yalnızca yol döner). */
    public static File directory(String subDir) {
        return new File(Servicio.getInstance().getDataFolder(), subDir);
    }

    /** Kayıtlı dosya adına karşılık gelen görsel dosyası. */
    public static File resolve(String subDir, String fileName) {
        return new File(directory(subDir), fileName);
    }

    /**
     * Dosya seçme penceresi açar ve seçilen görseli hedef klasöre kopyalar.
     *
     * @return veritabanına yazılacak dosya adı; kullanıcı vazgeçtiyse {@code null}
     * @throws IOException kopyalama başarısız olursa (çağıran kullanıcıya bildirmeli)
     */
    public static String chooseAndStore(Component parent, String dialogTitle, String subDir) throws IOException {
        SystemFileChooser chooser = new SystemFileChooser();
        chooser.setDialogTitle(dialogTitle);
        chooser.setFileFilter(new SystemFileChooser.FileNameExtensionFilter(
                "Resim Dosyaları (*.jpg, *.png)", "jpg", "png", "jpeg"));

        if (chooser.showOpenDialog(parent) != JFileChooser.APPROVE_OPTION) return null;

        File source = chooser.getSelectedFile();
        if (source == null) return null;

        File dir = directory(subDir);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Klasör oluşturulamadı: " + dir.getAbsolutePath());
        }

        File stored = new File(dir, source.getName());
        Files.copy(source.toPath(), stored.toPath(), StandardCopyOption.REPLACE_EXISTING);
        // Uzak modda diğer bilgisayarlar da görsün: sunucuya arka planda yüklenir (başarısızsa sonraki açılışta yeniden denenir)
        DbExecutor.run(() -> RemoteFiles.uploadQuietly(subDir, source.getName(), stored));
        return source.getName();
    }

    /**
     * Görsel dosyasını döndürür; uzak modda önce sunucuyla eşitler (yerelde yoksa indirir). Ağ erişimi yapabilir,
     * bu yüzden arka plan thread'inde (PDF üretimi gibi) çağrılmalıdır.
     */
    public static File resolveSynced(String subDir, String fileName) {
        File file = resolve(subDir, fileName);
        RemoteFiles.ensureLocal(subDir, fileName, file);
        return file;
    }

    /**
     * Görseli yükler ve sonucu EDT'de {@code onEdt}'ye verir. Önbellekte güncel kopya varsa ve EDT'den
     * çağrıldıysa hemen (aynı çağrı içinde) verir, böylece ikon bir an boş görünmez. Ad boşsa, dosya
     * yoksa veya okunamazsa {@code null} verilir. Sonuç gecikmeli gelebileceği için çağıran, o arada
     * gösterilecek görselin değişip değişmediğini kendisi denetlemeli.
     */
    public static void loadThen(String subDir, String fileName, Consumer<BufferedImage> onEdt) {
        CompletableFuture<BufferedImage> future = load(subDir, fileName);
        if (future.isDone() && SwingUtilities.isEventDispatchThread()) {
            onEdt.accept(future.join());
            return;
        }
        future.thenAccept(image -> SwingUtilities.invokeLater(() -> onEdt.accept(image)));
    }

    /** Görseli arka planda yükler; önbellekte güncel kopya varsa tamamlanmış future döner. Hata vermez, null döner. */
    public static CompletableFuture<BufferedImage> load(String subDir, String fileName) {
        if (fileName == null || fileName.isBlank()) return CompletableFuture.completedFuture(null);
        File file = resolve(subDir, fileName);
        // Uzak mod: sunucudaki sürüm yerelden yeni ya da yerelde yoksa önce indirilir (arka planda, 30 sn'de bir denetlenir)
        if (RemoteFiles.checkDue(subDir, fileName)) {
            return CompletableFuture.supplyAsync(() -> {
                RemoteFiles.ensureLocal(subDir, fileName, file);
                return file.isFile() ? read(file) : null;
            }, LOADER);
        }
        if (!file.isFile()) return CompletableFuture.completedFuture(null);
        Cached hit = CACHE.get(file.getAbsolutePath());
        if (hit != null && hit.modified() == file.lastModified() && hit.length() == file.length()) {
            return CompletableFuture.completedFuture(hit.image());
        }
        return CompletableFuture.supplyAsync(() -> read(file), LOADER);
    }

    private static BufferedImage read(File file) {
        long modified = file.lastModified();
        long length = file.length();
        try {
            BufferedImage image = ImageIO.read(file);
            if (image == null) image = readWithToolkit(file);
            if (image == null) {
                log.warn("Görsel okunamadı (desteklenmeyen biçim): " + file.getAbsolutePath());
                return null;
            }
            image = ScaledImageIcon.fitWithin(image, MAX_EDGE);
            CACHE.put(file.getAbsolutePath(), new Cached(modified, length, image));
            return image;
        } catch (Exception e) {
            log.warn("Görsel okunamadı: " + file.getAbsolutePath(), e);
            return null;
        }
    }

    /**
     * ImageIO'nun okuyamadığı dosyalar (ör. bazı JPEG türleri) için AWT okuyucusu. {@code Toolkit.getImage}
     * dosya adına göre süresiz önbelleklediği için aynı adla değiştirilen dosyada eskisini verirdi;
     * {@code createImage} her seferinde yeniden okur.
     */
    private static BufferedImage readWithToolkit(File file) {
        Image image = new ImageIcon(Toolkit.getDefaultToolkit().createImage(file.getAbsolutePath())).getImage();
        int w = image.getWidth(null), h = image.getHeight(null);
        if (w <= 0 || h <= 0) return null;
        BufferedImage buffered = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = buffered.createGraphics();
        g.drawImage(image, 0, 0, null);
        g.dispose();
        image.flush();
        return buffered;
    }
}
