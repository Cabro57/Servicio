package tr.cabro.servicio.application.component;

import tr.cabro.servicio.i18n.DateFormats;
import tr.cabro.servicio.license.LicenseException;
import tr.cabro.servicio.license.LicenseStatus;

import java.time.LocalDate;

/**
 * Lisans durumunun ekranda görünen hali; Ayarlar &gt; Lisans, uyarı şeridi ve alt çubuk aynı metni kullanır.
 *
 * @param shortText alt çubuk metni; gösterilecek bir şey yoksa null
 * @param notice    ana ekranda uyarı şeridi çıksın mı
 */
public record LicenseText(String title, String detail, String shortText, String color, String icon, boolean notice) {

    private static final int NOTICE_DAYS = 7;
    private static final String WARNING = "Servicio.warningColor", DANGER = "Servicio.dangerColor";
    private static final String KEEPS = " Kayıtlarınız duruyor: görüntüleyebilir, yazdırabilir ve yedek alabilirsiniz.";

    public static LicenseText of(LicenseStatus s) {
        boolean soon = s.daysLeft() <= NOTICE_DAYS;
        return switch (s.state()) {
            case PENDING -> new LicenseText("Lisans sunucusuna henüz ulaşılamadı",
                    "İnternet bağlantısı gelince deneme süreniz kendiliğinden başlar. Bağlantısız kullanım: " + left(s) + ".",
                    "Lisans bekleniyor", soon ? WARNING : "Label.foreground", "icons/clock.svg", soon);
            case TRIAL -> new LicenseText(s.document().plan() + ": " + left(s),
                    "Son gün " + date(s.until()) + ". Bütün özellikler açık. Devam etmek için lisans kodu girin.",
                    s.document().plan() + ": " + left(s), soon ? WARNING : "Servicio.infoColor", "icons/clock.svg", soon);
            case ACTIVE -> active(s, soon);
            case GRACE -> switch (s.reason()) {
                case OFFLINE -> new LicenseText("Lisans uzun süredir doğrulanamadı",
                        "Bu bilgisayarı internete bağlayın. Bağlanmazsa " + date(s.until()) + " gününden sonra yeni kayıt yapılamaz.",
                        "Lisans doğrulanamadı: " + left(s), WARNING, "icons/triangle-alert.svg", true);
                default -> new LicenseText("Lisans süreniz bitti, ek süre: " + left(s),
                        date(s.until()) + " gününden sonra yeni kayıt yapılamaz. Yenilemek için satıcınızla görüşün.",
                        "Ek süre: " + left(s), WARNING, "icons/triangle-alert.svg", true);
            };
            case READ_ONLY -> new LicenseText("Salt okunur mod", switch (s.reason()) {
                case EXPIRED -> "Lisans süreniz bitti, yeni kayıt yapılamıyor.";
                case OFFLINE -> "Lisans uzun süredir doğrulanamadı, yeni kayıt yapılamıyor. İnternete bağlanıp \"Şimdi denetle\" deyin.";
                case REVOKED -> "Bu lisans iptal edilmiş, yeni kayıt yapılamıyor. Satıcınızla görüşün.";
                case RELEASED -> "Bu bilgisayar lisanstan çıkarılmış, yeni kayıt yapılamıyor. Kullanmak için lisans kodunu yeniden girin.";
                default -> "Bu bilgisayarda lisans yok, yeni kayıt yapılamıyor. İnternete bağlanın ya da lisans kodu girin.";
            } + KEEPS, "Salt okunur", DANGER, "icons/lock.svg", true);
        };
    }

    private static LicenseText active(LicenseStatus s, boolean soon) {
        if (s.needsConnection()) {
            return new LicenseText("Lisans doğrulanamıyor: " + left(s),
                    "Lisansınız sürüyor ama sunucuya ulaşılamıyor. " + date(s.until()) + " gününe kadar internete bağlanın.",
                    "Lisans: internet gerekli", WARNING, "icons/triangle-alert.svg", true);
        }
        LocalDate expires = s.document().expiresAt();
        boolean ending = soon && expires != null && expires.equals(s.until());
        if (ending) {
            return new LicenseText("Lisans süreniz bitiyor: " + left(s), "Son gün " + date(expires) + ". Yenilemek için satıcınızla görüşün.",
                    "Lisans: " + left(s), WARNING, "icons/clock.svg", true);
        }
        return new LicenseText("Lisans etkin", expires == null ? "Süresiz lisans." : "Son gün " + date(expires) + ".",
                null, "Servicio.successColor", "icons/circle-check.svg", false);
    }

    /** Lisans işlemi hatasının kullanıcıya söylenecek nedeni. */
    public static String error(LicenseException e) {
        return switch (e.code) {
            case INVALID_CODE -> "Bu kod bulunamadı. Kodu harf harf denetleyin.";
            case REVOKED -> "Bu lisans iptal edilmiş. Satıcınızla görüşün.";
            case EXPIRED -> "Bu lisansın süresi bitmiş. Yenilemek için satıcınızla görüşün.";
            case SEATS_FULL -> "Lisansın bilgisayar sınırı dolu.";
            case NOT_ACTIVATED -> "Bu bilgisayar lisansta kayıtlı değil. Lisans kodunu yeniden girin.";
            case RELEASE_LIMIT -> "30 günde en fazla 2 bilgisayar çıkarılabilir. Daha fazlası için satıcınızla görüşün.";
            case TRIAL_UNAVAILABLE -> "Deneme şu anda açık değil. Lisans kodu girin.";
            case INVALID_DOCUMENT -> "Lisans dosyası geçersiz ya da bozuk.";
            case OTHER_MACHINE -> "Bu lisans dosyası başka bir bilgisayar için hazırlanmış. Satıcınıza bu bilgisayarın cihaz kodunu gönderin.";
            case OLD_DOCUMENT -> "Bu bilgisayarda daha yeni bir lisans zaten yüklü.";
            case UNREACHABLE -> "Lisans sunucusuna ulaşılamadı. İnternet bağlantınızı kontrol edip yeniden deneyin.";
        };
    }

    private static String left(LicenseStatus s) {
        return s.daysLeft() == 0 ? "bugün son gün" : s.daysLeft() + " gün kaldı";
    }

    private static String date(LocalDate date) {
        return DateFormats.shortDate().format(date);
    }
}
