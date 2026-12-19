package tr.cabro.servicio.settings;

import lombok.Getter;
import lombok.Setter;
import tr.cabro.servicio.model.enums.BackupMode;
import tr.cabro.servicio.model.enums.DatabaseMode;
import tr.cabro.servicio.util.CryptoUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code config.json} dosyasının bire bir karşılığı olan düz veri sınıfı.
 * <p>
 * Buraya YALNIZCA makineye/kullanıcıya özel tercihler girer: pencere durumu, tema, tablo sayfa
 * boyutları, yedekleme hedefi, atlanan güncelleme sürümü. İşletmeye ait politikalar (barkod öneki,
 * cihaz erişim kodu silme süresi, otomatik kilit süresi) veritabanındaki {@code app_settings}
 * tablosunda tutulur — çünkü onların yedeğe girmesi ve geri yüklenince gelmesi gerekir.
 * Bkz. {@link tr.cabro.servicio.service.AppSettingService}.
 * <p>
 * Bu sınıf hiçbir uygulama nesnesine (özellikle {@code Servicio}) bağımlı olmamalıdır; ayarlar
 * uygulamanın en erken aşamasında, veritabanı ve UI kurulmadan önce yüklenir.
 */
@Getter
@Setter
public class AppConfig {

    /** Dosya biçimi sürümü. Yapı değiştiğinde artırılır ve {@link ConfigMigrations}'a geçiş eklenir. */
    public static final int CURRENT_SCHEMA_VERSION = 3;

    private int schemaVersion = CURRENT_SCHEMA_VERSION;

    private Ui ui = new Ui();
    private Tables tables = new Tables();
    private Backup backup = new Backup();
    private Update update = new Update();
    private Printing printing = new Printing();
    private Sound sound = new Sound();
    private Database database = new Database();

    /**
     * Elle düzenlenmiş ya da eksik bir dosyadan sonra {@code null} kalan blokları varsayılana çeker.
     * Gson, JSON'da bulunmayan alanlara dokunmaz ama açıkça {@code null} yazılmış olanları null yapar.
     */
    public void normalize() {
        if (ui == null) ui = new Ui();
        if (tables == null) tables = new Tables();
        if (backup == null) backup = new Backup();
        if (update == null) update = new Update();
        if (printing == null) printing = new Printing();
        if (sound == null) sound = new Sound();
        if (database == null) database = new Database();
        ui.normalize();
        backup.normalize();
        printing.normalize();
        sound.normalize();
        database.normalize();
    }

    /** Arayüz tercihleri — pencere, tema, arama geçmişi. */
    @Getter
    @Setter
    public static class Ui {

        private boolean fullSize = false;
        private boolean skipExitConfirmation = false;

        /** Aktif Look&Feel sınıf adı (ör. {@code com.formdev.flatlaf.FlatLightLaf}). */
        private String lafClassName;

        /** IntelliJ tema dosyası referansı ({@code res:<dosya>.theme.json}); yalnızca ThemeLaf için anlamlı. */
        private String lafTheme;

        /** Vurgu rengi, {@link java.awt.Color#getRGB()} değeri. Boşsa tema varsayılanı kullanılır. */
        private Integer accentColor;

        /** Arayüz yazı boyutu farkı (pt), tema varsayılanına eklenir. {@code -1 | 0 | 1 | 2}. */
        private int fontSizeDelta = 0;

        private List<String> recentSearch = new ArrayList<>();
        private List<String> recentSearchFavorite = new ArrayList<>();

        /** Arayüz mesajlarının dili. {@code "auto" | "tr" | "en"}. */
        private String language = "auto";

        /** Tarih sırası ve sayı ayırıcıları için bölge. {@code "auto" | "tr-TR" | "en-US" | "en-GB" | "de-DE"}. */
        private String formatRegion = "auto";

        /** Sadece gösterim sembolü; iş her zaman TL bazlı hesaplanır. {@code "TRY" | "USD" | "EUR" | "GBP"}. */
        private String currencyCode = "TRY";

        void normalize() {
            if (recentSearch == null) recentSearch = new ArrayList<>();
            if (recentSearchFavorite == null) recentSearchFavorite = new ArrayList<>();
        }
    }

    /** Liste ekranlarında sayfa başına gösterilen kayıt sayıları. */
    @Getter
    @Setter
    public static class Tables {

        private int workOrderPageSize = 10;
        private int partPageSize = 10;
        private int customerPageSize = 10;
        private int devicePageSize = 10;
        private int supplierPageSize = 10;
    }

    /** Yedekleme tercihleri. */
    @Getter
    @Setter
    public static class Backup {

        /**
         * Yedek klasörü. Varsayılan olarak veri klasörüne GÖRELİ tutulur ({@code backups}); kullanıcı
         * dışarıdan bir klasör seçerse mutlak yol saklanır. Çözümleme {@link AppSettings#getBackupDir()}
         * üzerinden yapılır — veri klasörü taşınsa bile varsayılan yol bozulmaz.
         */
        private String path = "backups";

        private BackupMode mode = BackupMode.ON_START;
        private int interval = 15;

        void normalize() {
            if (path == null || path.isBlank()) path = "backups";
            if (mode == null) mode = BackupMode.ON_START;
        }
    }

    /** Güncelleme tercihleri. */
    @Getter
    @Setter
    public static class Update {

        /** Kullanıcının "bu sürümü atla" dediği sürüm; bu sürüm için tekrar bildirim gösterilmez. */
        private String skippedVersion;

        /** Açılışta ve belirli aralıklarla sessizce denetle; yeni sürüm yalnızca alt çubukta gösterilir. */
        private boolean autoCheck = true;

        /** Ön sürümleri (GitHub pre-release) de al; yeni sürümler herkese açılmadan önce gelir. */
        private boolean betaChannel = false;
    }

    /** Yazdırma tercihleri — fiş yazıcısı makineye bağlı olduğu için burada. */
    @Getter
    @Setter
    public static class Printing {

        public static final int MAX_COPIES = 5;

        /** Termal fişlerin (satış, iade, tahsilat, kabul/teslim fişi) basılacağı rulo genişliği. */
        private ReceiptPaperWidth receiptPaperWidth = ReceiptPaperWidth.MM_80;

        /** Termal fişlerin gönderileceği yazıcının adı; boşsa sistem varsayılanı. */
        private String receiptPrinter = "";

        /** A4 belgelerin (formlar, raporlar) gönderileceği yazıcının adı; boşsa sistem varsayılanı. */
        private String documentPrinter = "";

        /** Doğrudan yazdırılan her fişin kaç kopya basılacağı. */
        private int receiptCopies = 1;

        /** Doğrudan yazdırılan her A4 belgenin kaç kopya basılacağı. */
        private int documentCopies = 1;

        /** POS'ta satış tamamlanınca fiş PDF açılmak yerine doğrudan fiş yazıcısına basılır. */
        private boolean autoPrintSaleReceipt;

        /** Yeni servis kaydında cihaz kabul fişi doğrudan fiş yazıcısına basılır. */
        private boolean autoPrintIntakeSlip;

        void normalize() {
            if (receiptPaperWidth == null) receiptPaperWidth = ReceiptPaperWidth.MM_80;
            if (receiptPrinter == null) receiptPrinter = "";
            if (documentPrinter == null) documentPrinter = "";
            receiptCopies = Math.max(1, Math.min(MAX_COPIES, receiptCopies));
            documentCopies = Math.max(1, Math.min(MAX_COPIES, documentCopies));
        }
    }

    /** Bildirim sesleri: makineye bağlı (her bilgisayarın hoparlörü/ortamı farklı). */
    @Getter
    @Setter
    public static class Sound {

        /** Kapalıysa hiçbir bildirim sesi çalmaz (POS sesleri dahil). */
        private boolean enabled = true;

        /** Ses seviyesi, 0-100. */
        private int volume = 70;

        void normalize() {
            volume = Math.max(0, Math.min(100, volume));
        }
    }

    /**
     * Veritabanı bağlantısı: yerel SQLite dosyası ya da uzak PostgreSQL. Makineye özgüdür (her
     * bilgisayar kendi modunu seçer); şifre düz metin tutulmaz, {@link CryptoUtil} ile şifrelenir.
     * Mod değişikliği uygulamanın yeniden başlatılmasıyla geçerli olur.
     */
    @Getter
    @Setter
    public static class Database {

        public static final int DEFAULT_PORT = 5432;

        private DatabaseMode mode = DatabaseMode.LOCAL;
        private String host = "";
        private int port = DEFAULT_PORT;
        private String database = "servicio";
        private String user = "";
        /** AES-GCM ile şifrelenmiş, base64; düz metin şifre için {@link #setPassword(String)} kullan. */
        private String encryptedPassword = "";
        /** PostgreSQL {@code sslmode}: disable | allow | prefer | require | verify-ca | verify-full. */
        private String sslMode = "prefer";

        public boolean isRemote() {
            return mode == DatabaseMode.REMOTE;
        }

        public void setPassword(String plain) {
            encryptedPassword = plain == null || plain.isEmpty() ? "" : CryptoUtil.encrypt(plain);
        }

        /** Şifrenin çözülmüş hali; kayıtlı şifre yoksa boş metin. */
        public String password() {
            return encryptedPassword == null || encryptedPassword.isEmpty() ? "" : CryptoUtil.decrypt(encryptedPassword);
        }

        void normalize() {
            if (mode == null) mode = DatabaseMode.LOCAL;
            if (host == null) host = "";
            if (port <= 0 || port > 65535) port = DEFAULT_PORT;
            if (database == null || database.isBlank()) database = "servicio";
            if (user == null) user = "";
            if (encryptedPassword == null) encryptedPassword = "";
            if (sslMode == null || sslMode.isBlank()) sslMode = "prefer";
        }
    }
}
