package tr.cabro.servicio.license;

import com.google.gson.Gson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tr.cabro.servicio.license.LicenseException.Code;

import javax.swing.SwingUtilities;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Lisansın tek giriş noktası. {@link #status()} yalnızca belleğe bakar ve ağı beklemez; ağa çıkan
 * işlemler ({@link #activate}, {@link #refresh}, {@link #removeMachine}) EDT dışında çağrılmalıdır.
 * <p>
 * Lisansı yalnızca imzalı belge değiştirir. Sunucu hatası, eldeki geçerli belgeyi hiçbir zaman düşürmez.
 */
public final class LicenseManager {

    private static final Logger log = LoggerFactory.getLogger(LicenseManager.class);
    private static final int REFRESH_HOURS = 6;
    private static final long MAX_IMPORT_BYTES = 64 * 1024;

    /** İşletmenin lisans kodu; ortak veritabanında durur, böylece diğer bilgisayarlar yeniden sormaz. */
    public interface CodeStore {
        /** Kod yoksa boş metin. */
        String get();

        void set(String code);
    }

    interface MachineSource {
        String read() throws IOException;
    }

    private final LicenseFile file;
    private final LicenseClient client;
    private final LicenseVerifier verifier;
    private final MachineSource machineSource;
    private final CodeStore codes;
    private final String machineName;
    private final Clock clock;

    /** Ağ işlemlerini sıraya sokar; {@link #status()} bunu beklemez. */
    private final Object operation = new Object();
    // Aşağıdakiler "this" kilidiyle korunur
    private LicenseFile.Content content;
    private LicenseDocument document;

    private volatile String machine;
    private ScheduledExecutorService scheduler;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    /** İçinde kayıt bulunan, lisanslı sürüme yeni geçmiş kurulum: deneme yerine geçiş süresi ister. */
    private final boolean existingInstall;

    /** @param existingInstall lisanslı sürüme geçen, içinde kayıt bulunan kurulum */
    public LicenseManager(Path dataFolder, String appVersion, CodeStore codes, boolean existingInstall) {
        this(dataFolder, new LicenseClient(LicenseClient.SERVER, appVersion), new LicenseVerifier(LicenseVerifier.PUBLIC_KEYS),
                MachineId::read, codes, computerName(), Clock.systemDefaultZone(), existingInstall);
    }

    LicenseManager(Path dataFolder, LicenseClient client, LicenseVerifier verifier, MachineSource machineSource,
                   CodeStore codes, String machineName, Clock clock, boolean existingInstall) {
        this.file = new LicenseFile(dataFolder.resolve("license.json"));
        this.client = client;
        this.verifier = verifier;
        this.machineSource = machineSource;
        this.codes = codes;
        this.machineName = machineName;
        this.clock = clock;
        this.existingInstall = existingInstall;
        this.content = file.load(LocalDate.now(clock));
        this.document = stored(content.license());
        if (!file.exists()) save(); // ilk gün hemen kaydedilir
    }

    public synchronized LicenseStatus status() {
        return LicenseStatus.of(document, content.firstDay(), today());
    }

    /** Belge değiştiğinde EDT'de çağrılır. */
    public void addListener(Runnable listener) {
        listeners.add(listener);
    }

    public void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    /** İşletmenin kayıtlı lisans kodu; yoksa boş. */
    public String savedCode() {
        return codes.get();
    }

    /**
     * Bu tarihte yayınlanan sürüm lisansın güncelleme hakkı içinde mi? Belge yokken ve denemede her sürüm kurulabilir.
     */
    public synchronized boolean coversUpdate(LocalDate releasedOn) {
        return document == null || document.coversUpdate(releasedOn);
    }

    /** Açılıştan kısa süre sonra ve ardından düzenli olarak yeniler. Açılışı bekletmez. */
    public synchronized void start() {
        if (scheduler != null) return;
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "lisans-yenileme");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                refresh();
            } catch (LicenseException e) {
                log.info("Lisans yenilenemedi ({}): {}", e.code, e.getMessage());
            } catch (RuntimeException e) {
                log.warn("Lisans yenilenirken beklenmeyen hata", e);
            }
        }, 10, TimeUnit.HOURS.toSeconds(REFRESH_HOURS), TimeUnit.SECONDS);
    }

    public synchronized void stop() {
        if (scheduler != null) scheduler.shutdownNow();
        scheduler = null;
    }

    /** Kodu bu bilgisayarda etkinleştirir. Başarılı olursa kod diğer bilgisayarlar için saklanır. */
    public LicenseStatus activate(String code) throws LicenseException {
        synchronized (operation) {
            LicenseClient.Activated activated = client.activate(code.trim(), machine(), machineName);
            accept(activated.license(), activated.token());
            try {
                if (!code.trim().equals(codes.get())) codes.set(code.trim());
            } catch (RuntimeException e) {
                log.warn("Lisans etkinleşti ama kod veritabanına kaydedilemedi", e);
            }
            return status();
        }
    }

    /**
     * Belgeyi sunucudan yeniler. Belge yoksa kayıtlı kodla etkinleştirir, kod da yoksa denemeyi başlatır.
     */
    public LicenseStatus refresh() throws LicenseException {
        synchronized (operation) {
            rememberToday();
            String token;
            LicenseDocument current;
            synchronized (this) {
                token = content.token();
                current = document;
            }
            String code = codes.get();
            boolean hasCode = code != null && !code.isBlank();
            if (current != null && token != null) {
                try {
                    accept(client.refresh(token, machine()), token);
                } catch (LicenseException e) {
                    // Sunucu anahtarı tanımıyor (ör. eski yedekten dönüldü): kodla yeniden kaydolunur.
                    // Çıkarılan bilgisayar buraya düşmez, ona imzalı RELEASED belgesi gelir.
                    if (e.code != Code.NOT_ACTIVATED || !hasCode || current.status() != LicenseDocument.Status.ACTIVE) throw e;
                    return activate(code);
                }
            } else if (hasCode && (current == null || current.type() == LicenseDocument.Type.TRIAL)) {
                try {
                    return activate(code);
                } catch (LicenseException e) {
                    // Kayıtlı kod kullanılamıyorsa bu bilgisayar yine de denemesini alabilmeli
                    if (current != null || e.code == Code.UNREACHABLE) throw e;
                    log.info("Kayıtlı lisans kodu kullanılamadı ({}), deneme isteniyor", e.code);
                    accept(client.trial(machine(), existingInstall), null);
                }
            } else if (current == null) {
                accept(client.trial(machine(), existingInstall), null);
            }
            return status();
        }
    }

    /** Lisansta kayıtlı bir bilgisayarı çıkarır; sınır doluyken yer açmak için kullanılır. */
    public void removeMachine(String code, String activationId) throws LicenseException {
        synchronized (operation) {
            client.deactivate(code.trim(), activationId);
        }
    }

    /** Yönetim sayfasından indirilen lisans dosyasını yükler; internet gerekmez. */
    public LicenseStatus importFile(Path source) throws LicenseException {
        synchronized (operation) {
            SignedLicense license;
            try {
                if (Files.size(source) > MAX_IMPORT_BYTES) throw new IOException("dosya çok büyük");
                license = new Gson().fromJson(Files.readString(source), SignedLicense.class);
                if (license == null) throw new IOException("dosya boş");
            } catch (IOException | RuntimeException e) {
                throw new LicenseException(Code.INVALID_DOCUMENT, "Lisans dosyası okunamadı: " + e.getMessage(), List.of(), e);
            }
            accept(license, null);
            return status();
        }
    }

    /** Elle lisans dosyası istenirken yayıncıya verilecek kod. */
    public String machineCode() throws LicenseException {
        return machine();
    }

    /** Belge ancak imzası, bilgisayarı ve tarihi uygunsa eskisinin yerine geçer. */
    private void accept(SignedLicense license, String token) throws LicenseException {
        LicenseDocument next = verifier.verify(license);
        if (!next.machine().equals(machine())) {
            throw new LicenseException(Code.OTHER_MACHINE, "Lisans belgesi başka bir bilgisayara ait");
        }
        synchronized (this) {
            // Elle yüklenen dosya aynı lisansa aitse çevrimiçi yenileme sürsün
            if (token == null && document != null && document.licenseId().equals(next.licenseId())) token = content.token();
            boolean newer = document == null || next.issuedAt().isAfter(document.issuedAt());
            if (!newer && next.issuedAt().isBefore(document.issuedAt())) {
                throw new LicenseException(Code.OLD_DOCUMENT, "Daha yeni bir lisans belgesi zaten yüklü");
            }
            // Yeni imzalı belgenin tarihi güvenilirdir. Saat bir kez yanlışlıkla ileri alındıysa kalıcı
            // ceza olmasın diye görülen en ileri gün buna çekilir; aynı belge tekrar yüklenerek yapılamaz.
            LocalDate latest = newer
                    ? next.issuedAt().atZone(clock.getZone()).toLocalDate() : content.latestDay();
            content = new LicenseFile.Content(license, token, content.firstDay(), latest);
            document = next;
            save();
        }
        SwingUtilities.invokeLater(() -> listeners.forEach(Runnable::run));
    }

    private synchronized void rememberToday() {
        LocalDate now = LocalDate.now(clock);
        if (!now.isAfter(content.latestDay())) return;
        content = new LicenseFile.Content(content.license(), content.token(), content.firstDay(), now);
        save();
    }

    private LocalDate today() {
        LocalDate now = LocalDate.now(clock);
        LocalDate today = now.isAfter(content.latestDay()) ? now : content.latestDay();
        if (document == null) return today;
        LocalDate issued = document.issuedAt().atZone(clock.getZone()).toLocalDate();
        return issued.isAfter(today) ? issued : today;
    }

    /** Diske yazılamazsa çalışma sürer; belge bir sonraki yenilemede yeniden alınır. */
    private void save() {
        try {
            file.save(content);
        } catch (IOException e) {
            log.error("Lisans dosyası kaydedilemedi", e);
        }
    }

    private LicenseDocument stored(SignedLicense license) {
        if (license == null) return null;
        LicenseDocument saved;
        try {
            saved = verifier.verify(license);
        } catch (LicenseException e) {
            log.warn("Kayıtlı lisans belgesi geçersiz: {}", e.getMessage());
            return null;
        }
        try {
            if (saved.machine().equals(machine())) return saved;
            log.warn("Kayıtlı lisans belgesi başka bir bilgisayara ait");
            return null;
        } catch (LicenseException e) {
            // Kimlik geçici olarak okunamıyor diye geçerli lisans düşürülmez
            log.warn("Makine kimliği okunamadı, kayıtlı belge kullanılıyor: {}", e.getMessage());
            return saved;
        }
    }

    private String machine() throws LicenseException {
        if (machine == null) {
            try {
                machine = machineSource.read();
            } catch (IOException e) {
                throw new LicenseException(Code.UNREACHABLE, "Makine kimliği okunamadı: " + e.getMessage(), List.of(), e);
            }
        }
        return machine;
    }

    private static String computerName() {
        String name = System.getenv("COMPUTERNAME");
        if (name == null) name = System.getenv("HOSTNAME");
        if (name == null) {
            try {
                name = java.net.InetAddress.getLocalHost().getHostName();
            } catch (IOException e) {
                name = "Bilgisayar";
            }
        }
        return name.length() > 100 ? name.substring(0, 100) : name;
    }
}
