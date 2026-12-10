package tr.cabro.servicio.i18n;

import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;

/**
 * Aktif {@link AppLocale#formatLocale()}'a göre tarih/saat pattern'i seçen merkezi sınıf.
 * <p>
 * {@code tr-TR} girdisi projede daha önce her yerde hardcode edilen pattern'lerle
 * birebir aynıdır — bölge ayarı değiştirilmediği sürece görünümde bir değişiklik olmaz.
 * <p>
 * Bölge yalnızca sırayı/ayırıcıları belirler; ay ve gün ADLARI arayüz dilinden gelir.
 * Aksi halde İngilizce Windows'ta (bölge "otomatik" → en-US) Türkçe arayüzde "Dec 10, 2026"
 * görünüyordu. Belgeler (PDF, fiş, WhatsApp şablonu) metni sabit Türkçe olduğu için
 * {@link #documentDate()}/{@link #documentDateTime()} ile adları her zaman Türkçe yazar.
 */
public final class DateFormats {

    private static final Map<String, String[]> PATTERNS = Map.of(
            "tr-TR", new String[]{"dd MMM yyyy", "dd MMM yyyy HH:mm"},
            "en-US", new String[]{"MMM dd, yyyy", "MMM dd, yyyy hh:mm a"},
            "en-GB", new String[]{"dd MMM yyyy", "dd MMM yyyy HH:mm"},
            "de-DE", new String[]{"dd.MM.yyyy", "dd.MM.yyyy HH:mm"}
    );

    private static final String[] DEFAULT_PATTERNS = PATTERNS.get("tr-TR");

    private static final Locale DOCUMENT_LOCALE = Locale.of("tr", "TR");

    private DateFormats() {}

    /** Gün/ay/yıl gösterimi için formatlayıcı, ör. "13 Ağu 2026". */
    public static DateTimeFormatter shortDate() {
        return DateTimeFormatter.ofPattern(patterns()[0], AppLocale.uiLocale());
    }

    /** Gün/ay/yıl + saat gösterimi için formatlayıcı, ör. "13 Ağu 2026 14:30". */
    public static DateTimeFormatter dateTime() {
        return DateTimeFormatter.ofPattern(patterns()[1], AppLocale.uiLocale());
    }

    /** Türkçe belge metni içindeki tarih: bölgenin sırası, Türkçe ay adı. */
    public static DateTimeFormatter documentDate() {
        return DateTimeFormatter.ofPattern(patterns()[0], DOCUMENT_LOCALE);
    }

    /** Türkçe belge metni içindeki tarih + saat: bölgenin sırası, Türkçe ay adı. */
    public static DateTimeFormatter documentDateTime() {
        return DateTimeFormatter.ofPattern(patterns()[1], DOCUMENT_LOCALE);
    }

    private static String[] patterns() {
        return PATTERNS.getOrDefault(AppLocale.formatLocale().toLanguageTag(), DEFAULT_PATTERNS);
    }
}
