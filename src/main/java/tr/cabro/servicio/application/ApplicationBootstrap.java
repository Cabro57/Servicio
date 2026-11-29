package tr.cabro.servicio.application;

import com.formdev.flatlaf.FlatLaf;
import com.formdev.flatlaf.fonts.roboto.FlatRobotoFont;
import com.formdev.flatlaf.util.SystemInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tr.cabro.servicio.Servicio;
import tr.cabro.servicio.application.component.AppSplashScreen;
import tr.cabro.servicio.application.themes.LafService;
import tr.cabro.servicio.application.themes.ToastTheme;
import tr.cabro.servicio.i18n.Messages;
import tr.cabro.servicio.util.AppLock;
import tr.cabro.servicio.util.DataDirResolver;
import tr.cabro.servicio.util.EdtStallMonitor;

import javax.swing.*;
import java.awt.Toolkit;
import java.io.File;
import java.util.concurrent.CountDownLatch;

/**
 * Uygulama başlatma akışını yöneten bootstrap sınıfı.
 * <p>
 * Servicio.main() bu sınıfı başlatır; karmaşık başlatma mantığı buraya taşındı.
 * <p>
 * Akış:
 *   1. AppLock kontrolü
 *   2. Splash ekranını göster (EDT)
 *   3. Arka planda Servicio'yu başlat (non-EDT)
 *      a. Servicio constructor → init işlemleri + güncelleme kontrolü (non-blocking)
 *      b. Servicio.run() → UI kurulumu (EDT'ye geçer)
 *   4. UI açılınca güncel güncelleme kontrolü sonucunu işle
 */
public final class ApplicationBootstrap {

    private static final Logger log = LoggerFactory.getLogger(ApplicationBootstrap.class);

    /** Arka plandaki arayüz ön ısıtması (yazı tipi kaydı vb.) bitince açılır. */
    private static final CountDownLatch UI_WARMUP = new CountDownLatch(1);

    private ApplicationBootstrap() {}

    /**
     * Uygulamayı başlatır. Servicio.main() buradan çağırır.
     */
    public static void launch() {
        // 1. Tek örnek kontrolü
        // NOT: Burada ve aşağıdaki hata durumunda JOptionPane kasıtlı olarak kullanılıyor —
        // raven.modal.ModalDialog bir RootPaneContainer (görünür pencere) gerektirir, ama bu iki
        // hata henüz hiçbir pencere kurulmadan (null parent ile) oluşuyor. Projenin geri kalanı
        // raven.modal kullanıyor, bu ikisi tek istisna.
        if (!AppLock.acquireLock()) {
            JOptionPane.showMessageDialog(null,
                    Messages.get("app.already.running"),
                    Messages.get("app.already.running.title"), JOptionPane.WARNING_MESSAGE);
            return;
        }

        // Linux'ta (GNOME) sistem yazısı ~15 px, Windows'ta 12 px. FlatLaf Linux'ta 15 px'i "ölçek 1"
        // saydığı için yazılar %25 büyürken MigLayout'taki sabit genişlikler (500!, 340!, 940...) aynı
        // kalıyor, pencere içerikleri taşıp kesiliyordu. Bölen 12 olunca ölçek her platformda
        // "yazı boyu / 12" olur: düzen yazıyla birlikte büyür, oranlar Windows'takiyle aynı kalır.
        // Launcher bunu zaten ayarlar; IDE'den doğrudan Servicio.main çalışırsa diye burada da, ön ısıtma
        // iş parçacığı FlatLaf sınıflarını yüklemeden önce ayarlanır.
        if (SystemInfo.isLinux && System.getProperty("flatlaf.uiScale.fontSizeDivider") == null) {
            System.setProperty("flatlaf.uiScale.fontSizeDivider", "12");
        }

        // Yazı tipi kaydı ve masaüstü ayarları açılış ekranı ve veritabanıyla paralel hazırlansın
        startUiWarmup();

        // EDT'yi bekleten olayları loga yazan izleyici; ilk pencereden önce takılmalı
        EdtStallMonitor.install();

        // 2. Splash'i hemen göster (EDT)
        final AppSplashScreen splash = new AppSplashScreen();
        SwingUtilities.invokeLater(() -> splash.setVisible(true));

        // 3. Ağır işlemleri arka plana at
        Thread startupThread = new Thread(() -> {
            try {
                Servicio app = new Servicio(resolveBaseFolder(), splash);
                app.run(splash);
            } catch (Exception e) {
                log.error("Başlatma sırasında kritik hata!", e);
                JOptionPane.showMessageDialog(null,
                        Messages.get("app.startup.failed", e.getMessage()),
                        Messages.get("app.startup.failed.title"), JOptionPane.ERROR_MESSAGE);
                System.exit(1);
            }
        }, "servicio-startup");
        startupThread.setDaemon(false); // Ana thread olarak çalışsın
        startupThread.start();
    }

    /**
     * Veri klasörünün ({@code .servicio/}) oluşturulacağı kök dizini döner.
     * <p>
     * Normalde {@link Launcher#main} bunu çok daha erken (logback konfigüre olmadan önce)
     * {@link DataDirResolver} ile hesaplayıp {@code servicio.baseDir} sistem özelliğine yazar —
     * burada aynı değeri okuyup tekrar kullanıyoruz (logback'in kullandığı yolla tutarlı kalması için).
     * Özellik yoksa (ör. IDE'den doğrudan {@code Servicio.main} çalıştırılırsa) yeniden hesaplanır.
     */
    private static File resolveBaseFolder() {
        String resolved = System.getProperty("servicio.baseDir");
        return (resolved != null) ? new File(resolved) : DataDirResolver.resolveBaseFolder();
    }

    /**
     * Arayüzün EDT'de pahalı olan hazırlıklarını arka planda başlatır.
     * <p>
     * İlk {@code registerFont} çağrısı Java'ya sistemdeki TÜM yazı tiplerini açtırır (Windows'ta ~0,5 sn,
     * Linux'ta fontconfig ve yüklü yazı tipi sayısına göre daha fazla). Bu iş önceden EDT'de
     * {@link #setupLookAndFeel} içinde yapılıyor, ana pencere açılırken arayüz donuyordu. Artık açılış
     * ekranı ve veritabanı hazırlığıyla paralel yürür; {@link #awaitUiWarmup} ile beklenir.
     */
    private static void startUiWarmup() {
        Thread t = new Thread(() -> {
            try {
                long t0 = System.nanoTime();
                FlatRobotoFont.install();
                long t1 = System.nanoTime();
                // Linux: FlatLaf yazı boyunu/ölçeği GNOME masaüstü ayarlarından okur (LinuxFontPolicy).
                // İlk okuma XSETTINGS/masaüstü özelliklerini yükler; EDT yerine burada yapılır.
                if (SystemInfo.isLinux) {
                    Toolkit tk = Toolkit.getDefaultToolkit();
                    tk.getDesktopProperty("gnome.Net/FontName");
                    tk.getDesktopProperty("gnome.Xft/DPI");
                }
                long t2 = System.nanoTime();
                log.info("Arayüz ön ısıtması tamam: yazı tipleri {} ms, masaüstü ayarları {} ms",
                        (t1 - t0) / 1_000_000, (t2 - t1) / 1_000_000);
            } catch (Throwable e) {
                // Ön ısıtma yalnızca hız içindir; başarısız olursa arayüz varsayılan yazı tipiyle açılır.
                log.warn("Arayüz ön ısıtması başarısız oldu", e);
            } finally {
                UI_WARMUP.countDown();
            }
        }, "servicio-ui-warmup");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Ön ısıtmanın bitmesini bekler. Başlatma iş parçacığından, EDT'ye arayüz kurulumu gönderilmeden
     * önce çağrılır (EDT'de beklenmez). Ön ısıtma {@link #launch} başında başlatılır; hata durumunda da
     * {@code finally} ile serbest bırakıldığı için sonsuza kadar beklemez.
     */
    public static void awaitUiWarmup() {
        try {
            UI_WARMUP.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * FlatLaf kurulumu — EDT'de çağrılmalıdır.
     * Servicio.run() içinden, {@link #awaitUiWarmup} sonrasında çağrılır; yazı tipleri o sırada kayıtlıdır.
     */
    public static void setupLookAndFeel() {
        FlatLaf.registerCustomDefaultsSource("themes");
        FlatLaf.setPreferredFontFamily(FlatRobotoFont.FAMILY);
        FlatLaf.setPreferredLightFontFamily(FlatRobotoFont.FAMILY_LIGHT);
        FlatLaf.setPreferredSemiboldFontFamily(FlatRobotoFont.FAMILY_SEMIBOLD);
        LafService.setup();
        ToastTheme.install();
    }
}