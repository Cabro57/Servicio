package tr.cabro.servicio;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import tr.cabro.servicio.application.ApplicationBootstrap;
import tr.cabro.servicio.application.DatabaseStartupRecovery;
import tr.cabro.servicio.application.MainUI;
import tr.cabro.servicio.application.component.AppSplashScreen;
import tr.cabro.servicio.application.listeners.InactivityMonitor;
import tr.cabro.servicio.application.system.FormManager;
import tr.cabro.servicio.database.*;
import tr.cabro.servicio.model.enums.BackupMode;
import tr.cabro.servicio.service.ServiceManager;
import tr.cabro.servicio.i18n.AppLocale;
import tr.cabro.servicio.license.LicenseManager;
import tr.cabro.servicio.settings.AppSettings;
import tr.cabro.servicio.settings.SettingKeys;
import tr.cabro.servicio.service.DbExecutor;
import tr.cabro.servicio.updater.UpdateService;
import tr.cabro.servicio.util.StartupTimer;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.io.File;
import java.io.InputStream;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Servicio uygulamasının çekirdek sınıfı.
 * <p>
 * Sorumluluklar:
 *   - Bağımlılıkları başlat (DB, Settings, Services)
 *   - Yaşam döngüsünü yönet (run, shutdown)
 *   - Güncelleme kontrolünü başlat (non-blocking)
 * <p>
 * UI mantığı → ApplicationBootstrap
 * Başlatma akışı → ApplicationBootstrap.launch()
 */
@Slf4j
public final class Servicio {

    @Getter private static Servicio instance;

    @Getter private final File dataFolder;
    @Getter private MainUI frame;
    @Getter private static InactivityMonitor inactivityMonitor;
    @Getter private final UpdateService updateService;
    @Getter private final LicenseManager licenseManager;

    private boolean running = false;
    /** Pencere açıldıktan sonra arka planda alınan açılış yedeği; kapanışta beklenir. */
    private volatile CompletableFuture<Void> startupBackup;
    private String appVersion = null;

    /**
     * Tüm ağır init işlemlerini yapar.
     * Arka plan thread'inde çağrılır (EDT değil).
     *
     * @param baseFolder Uygulama kök dizini.
     * @param splash     Mesaj güncellemesi için splash ekranı.
     */
    public Servicio(File baseFolder, AppSplashScreen splash) {
        instance = this;
        StartupTimer.mark("hazırlık");

        // ── Veri klasörü ──────────────────────────────────────────────────────
        splash.updateMessage("Klasör yapıları kontrol ediliyor...");
        this.dataFolder = new File(baseFolder, ".servicio");
        if (!this.dataFolder.exists() && this.dataFolder.mkdirs()) {
            log.info("Veri klasörü oluşturuldu: {}", this.dataFolder.getAbsolutePath());
        }

        // ── Ayarlar ───────────────────────────────────────────────────────────
        // Her şeyden önce yüklenir: güncelleme kontrolü "atlanan sürüm"ü, tema kurulumu Look&Feel'i,
        // yedekleme politikası da modunu buradan okuyor.
        splash.updateMessage("Ayarlar yükleniyor...");
        AppSettings.init(this.dataFolder);
        AppLocale.init();
        StartupTimer.mark("ayarlar");

        // ── Güncelleme kontrolü (bloklamaz) ───────────────────────────────────
        updateService = new UpdateService();
        updateService.checkOnSplash(splash);

        // ── Veritabanı ────────────────────────────────────────────────────────
        splash.updateMessage("Veritabanı bağlantısı kuruluyor...");
        DatabaseStartupRecovery.initialize(splash);
        StartupTimer.mark("veritabanı");

        // ── Servisler ─────────────────────────────────────────────────────────
        splash.updateMessage("Servis yöneticileri başlatılıyor...");
        ServiceManager.initialize();
        StartupTimer.mark("servisler");

        // ── Lisans (ağı beklemez; yenileme run() sonrası arka planda) ─────────
        licenseManager = createLicenseManager();
        DatabaseManager.setWritable(() -> licenseManager.status().writable());
        StartupTimer.mark("lisans");

        // ── Aktivite İzleyici ─────────────────────────────────────────────────
        splash.updateMessage("Arka plan işlemleri hazırlanıyor...");
        initInactivityMonitor();
    }

    /**
     * Uygulamayı çalıştırır; UI'yi EDT üzerinde açar.
     * Constructor tamamlandıktan hemen sonra çağrılır.
     */
    public void run(AppSplashScreen splash) {
        if (running) return;
        running = true;
        log.info("Servicio başlatılıyor (v{})...", getAppVersion());

        BackupScheduler.start();
        DeviceAccessPurgeScheduler.start();
        licenseManager.start();

        // Yazı tipi kaydı arka planda sürüyorsa burada (EDT dışında) beklenir; EDT donmaz.
        ApplicationBootstrap.awaitUiWarmup();
        StartupTimer.mark("ön ısıtma bekleme");

        EventQueue.invokeLater(() -> {
            StartupTimer.mark("EDT sırası");

            // Look & Feel kurulumu
            ApplicationBootstrap.setupLookAndFeel();
            StartupTimer.mark("görünüm");

            // Ana pencereyi aç
            splash.updateMessage("Arayüz hazırlanıyor...");
            frame = new MainUI();
            StartupTimer.mark("ana pencere kurulumu");
            frame.setVisible(true);

            // Splash kapat
            splash.dispose();
            StartupTimer.finish("pencere gösterimi");

            // Açılış yedeği pencere açıldıktan sonra, arka planda: VACUUM INTO tutarlı bir anlık kopya
            // aldığı için arayüzün aynı anda veritabanını kullanması güvenli (tek bağlantıyı kısa süre
            // paylaşırlar). Önceden pencere bu yedeğin bitmesini bekliyordu; süre veriyle büyüyordu.
            if (isBackupMode(BackupMode.ON_START, BackupMode.ON_START_AND_EXIT)) {
                startupBackup = DbExecutor.run(() -> BackupManager.createQuietly(BackupManager.Kind.AUTO));
            }

            // Periyodik sessiz güncelleme denetimi; sonuç yalnızca alt çubukta gösterilir.
            updateService.startAutomaticChecks();
        });
    }

    /**
     * Uygulamayı güvenli şekilde kapatır.
     * Ayarları kaydeder, yedek alır, DB'yi kapatır.
     */
    public void shutdown() {
        try {
            log.info("Kapatma prosedürü başlatıldı...");

            if (frame != null) {
                AppSettings.get().getUi().setFullSize(frame.getExtendedState() == JFrame.MAXIMIZED_BOTH);
                frame.dispose();
            }

            AppSettings.save();

            if (inactivityMonitor != null) inactivityMonitor.stop();
            if (updateService     != null) updateService.stop();
            if (licenseManager    != null) licenseManager.stop();
            BackupScheduler.stop();
            DeviceAccessPurgeScheduler.stop();

            // Açılış yedeği hâlâ sürüyorsa bitmesini bekle; havuz altından kapanıp yarım kalmasın.
            if (startupBackup != null) {
                try {
                    startupBackup.get(30, TimeUnit.SECONDS);
                } catch (Exception e) {
                    log.warn("Açılış yedeği kapanışta beklenemedi: {}", e.toString());
                }
            }

            if (isBackupMode(BackupMode.ON_EXIT, BackupMode.ON_START_AND_EXIT)) {
                BackupManager.createQuietly(BackupManager.Kind.AUTO);
            }

            DatabaseManager.shutdown();

            // İndirilmiş ama "Sonra" denmiş güncelleme: yeniden açmadan kur, bir sonraki açılışta hazır olsun.
            if (updateService != null) updateService.installOnExitIfReady();

            log.info("Güle güle!");
            System.exit(0);

        } catch (Exception e) {
            log.error("Kapatma sırasında kritik hata", e);
            System.exit(1);
        }
    }


    private LicenseManager createLicenseManager() {
        LicenseManager.CodeStore codes = new LicenseManager.CodeStore() {
            @Override
            public String get() {
                return ServiceManager.getAppSettingService().getString(SettingKeys.LICENSE_CODE, "");
            }

            @Override
            public void set(String code) {
                ServiceManager.getAppSettingService().setString(SettingKeys.LICENSE_CODE, code);
            }
        };
        boolean existingInstall = DatabaseManager.getJdbi().withHandle(h -> h.createQuery(
                        "SELECT (SELECT COUNT(*) FROM work_orders) + (SELECT COUNT(*) FROM customers) + (SELECT COUNT(*) FROM sales)")
                .mapTo(Long.class).one()) > 0;
        return new LicenseManager(dataFolder.toPath(), getAppVersion(), codes, existingInstall);
    }

    private void initInactivityMonitor() {
        Action lockAction = new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                FormManager.lockForInactivity();
            }
        };
        inactivityMonitor = new InactivityMonitor(lockAction);
        inactivityMonitor.setTimeout(ServiceManager.getAppSettingService().getAutoLockMinutes());
    }

    private static boolean isBackupMode(BackupMode... modes) {
        BackupMode current = AppSettings.get().getBackup().getMode();
        for (BackupMode m : modes) {
            if (current == m) return true;
        }
        return false;
    }

    public String getAppVersion() {
        if (appVersion != null) return appVersion;

        try (InputStream is = Servicio.class.getResourceAsStream("/version.properties")) {
            Properties props = new Properties();
            props.load(is);
            appVersion = props.getProperty("version", "0.0.0");
        } catch (Exception e) {
            appVersion = "dev-build";
        }
        return appVersion;
    }

    public static void main(String[] args) {
        ApplicationBootstrap.launch();
    }
}
