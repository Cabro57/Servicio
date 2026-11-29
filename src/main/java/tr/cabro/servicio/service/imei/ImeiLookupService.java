package tr.cabro.servicio.service.imei;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tr.cabro.servicio.Servicio;
import tr.cabro.servicio.model.Device;
import tr.cabro.servicio.service.AppSettingService;
import tr.cabro.servicio.service.DeviceService;
import tr.cabro.servicio.util.Imei;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * IMEI'den cihazın marka/modelini bulur.
 * <ol>
 *   <li><b>Yerel:</b> aynı TAC'li (ilk 8 hane) daha önce kaydedilmiş bir cihaz varsa tür, marka ve
 *       model oradan gelir. Ücretsiz, internetsiz; dükkân cihaz girdikçe kendiliğinden büyür.</li>
 *   <li><b>Çevrimiçi:</b> yerelde yoksa ve Ayarlar'da API anahtarı girilmişse imeidb.xyz'e sorulur
 *       (istek başına ücretli). Sonuç oturum boyunca TAC'e göre önbellekte tutulur; aynı model için
 *       ikinci kez ödeme yapılmaz. Cihaz kaydedilince sonraki sorgular zaten yerelden döner.</li>
 * </ol>
 * Ağ çağrıları veritabanı kuyruğunu bekletmemek için ayrı bir arka plan iş parçacığında yürür.
 */
public final class ImeiLookupService {

    private static final Logger log = LoggerFactory.getLogger(ImeiLookupService.class);

    private static final String API_BASE = "https://imeidb.xyz/api";
    private static final int TIMEOUT_MS = 8000;

    /** Sonucun nereden geldiği. */
    public enum Source { LOCAL, ONLINE }

    /**
     * @param type   çevrimiçi servisin cihaz türü ("Smartphone", "Tablet"…); yerelde {@code null}
     * @param device yerel eşleşmede kaynak cihaz kaydı (tür ve marka kimlikleriyle); çevrimiçide {@code null}
     */
    public record Match(Source source, String brand, String model, String type, Device device) {
        public boolean isTablet() {
            return type != null && type.equalsIgnoreCase("Tablet");
        }
    }

    private static final ExecutorService NET = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "servicio-imei");
        t.setDaemon(true);
        return t;
    });

    private final DeviceService deviceService;
    private final AppSettingService settings;
    /** TAC → çevrimiçi sonuç (bulunamadı dahil); oturumluk. */
    private final Map<String, Optional<Match>> onlineCache = new ConcurrentHashMap<>();

    public ImeiLookupService(DeviceService deviceService, AppSettingService settings) {
        this.deviceService = deviceService;
        this.settings = settings;
    }

    /** Çevrimiçi sorgu için anahtar girilmiş mi. */
    public boolean isOnlineEnabled() {
        return !settings.getImeiApiKey().isEmpty();
    }

    /**
     * Geçerli bir IMEI'nin marka/modelini arar. Geçersiz IMEI'de, yerelde yoksa ve anahtar da
     * yoksa boş döner. Çevrimiçi hata (geçersiz anahtar, bakiye bitti…) {@link ImeiLookupException}
     * ile tamamlanır; mesajı kullanıcıya gösterilebilir.
     */
    public CompletableFuture<Optional<Match>> lookup(String imei) {
        if (!Imei.isValid(imei)) return CompletableFuture.completedFuture(Optional.empty());
        String tac = Imei.tac(imei);
        return deviceService.getLatestByTac(tac).thenCompose(local -> {
            if (local.isPresent()) {
                Device d = local.get();
                String brand = d.getBrand() != null ? d.getBrand().getName() : null;
                return CompletableFuture.completedFuture(Optional.of(new Match(Source.LOCAL, brand, d.getModel(), null, d)));
            }
            String key = settings.getImeiApiKey();
            if (key.isEmpty()) return CompletableFuture.completedFuture(Optional.<Match>empty());
            Optional<Match> cached = onlineCache.get(tac);
            if (cached != null) return CompletableFuture.completedFuture(cached);
            return CompletableFuture.supplyAsync(() -> {
                Optional<Match> result = fetch(imei, key);
                onlineCache.put(tac, result);
                return result;
            }, NET);
        });
    }

    /** Anahtarı doğrular ve kalan bakiyeyi (USD) döner; Ayarlar'daki "Denetle" düğmesi için. */
    public CompletableFuture<BigDecimal> balance(String key) {
        return CompletableFuture.supplyAsync(() -> {
            JsonObject json = get(API_BASE + "/balance", key);
            JsonElement balance = json.get("balance");
            if (balance == null || balance.isJsonNull()) throw new ImeiLookupException("Bakiye bilgisi alınamadı.");
            return balance.getAsBigDecimal();
        }, NET);
    }

    // ------------------------------------------------------------------ imeidb.xyz

    private Optional<Match> fetch(String imei, String key) {
        JsonObject json;
        try {
            json = get(API_BASE + "/imei/" + URLEncoder.encode(imei, StandardCharsets.UTF_8) + "?format=json", key);
        } catch (NotFound e) {
            return Optional.empty();
        }
        JsonObject data = json.has("data") && json.get("data").isJsonObject() ? json.getAsJsonObject("data") : null;
        if (data == null) return Optional.empty();
        String brand = text(data, "brand");
        String model = text(data, "model");
        if (brand == null && model == null) return Optional.empty();
        log.info("IMEI çevrimiçi sorgulandı: TAC {} → {} {}", Imei.tac(imei), brand, model);
        return Optional.of(new Match(Source.ONLINE, brand, model, text(data, "type"), null));
    }

    /** İsteği yapar; başarılıysa gövdeyi, değilse anlaşılır mesajlı {@link ImeiLookupException} döner. */
    private static JsonObject get(String url, String key) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            // Anahtar adreste değil başlıkta: günlüklere ve vekil sunuculara düşmesin.
            conn.setRequestProperty("X-Api-Key", key);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "Servicio/" + Servicio.getInstance().getAppVersion());
            int status = conn.getResponseCode();
            InputStream in = status < 400 ? conn.getInputStream() : conn.getErrorStream();
            String body = in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
            JsonObject json = parse(body);
            boolean success = json != null && (!json.has("success") || json.get("success").getAsBoolean());
            if (status < 400 && success) return json;

            int code = json != null && json.has("code") ? json.get("code").getAsInt() : status;
            String message = json != null ? text(json, "message") : null;
            throw switch (code) {
                case 401 -> new ImeiLookupException("IMEI sorgu anahtarı geçersiz; Ayarlar > IMEI Sorgusu'ndan kontrol edin.");
                case 402 -> new ImeiLookupException("IMEI sorgu bakiyesi bitti; imeidb.xyz hesabına bakiye yükleyin.");
                case 429 -> new ImeiLookupException("Çok sık IMEI sorgusu yapıldı; biraz sonra tekrar deneyin.");
                case 404, 460 -> new NotFound();
                default -> {
                    log.warn("IMEI servisi hata döndü: HTTP {}, kod {}, {}", status, code, message);
                    yield new ImeiLookupException("IMEI servisi yanıt vermedi" + (message != null ? ": " + message : "."));
                }
            };
        } catch (IOException e) {
            log.warn("IMEI servisine ulaşılamadı: {}", e.toString());
            throw new ImeiLookupException("IMEI servisine ulaşılamadı; internet bağlantısını kontrol edin.");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static JsonObject parse(String body) {
        try {
            JsonElement el = JsonParser.parseString(body);
            return el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String text(JsonObject obj, String field) {
        JsonElement el = obj.get(field);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return null;
        String s = el.getAsString().trim();
        return s.isEmpty() ? null : s;
    }

    /** Servis bu IMEI'yi tanımıyor; hata değil, boş sonuç. */
    private static final class NotFound extends RuntimeException {
        NotFound() {
            super(null, null, false, false);
        }
    }

    /** Kullanıcıya gösterilebilecek çevrimiçi sorgu hatası. */
    public static final class ImeiLookupException extends RuntimeException {
        public ImeiLookupException(String message) {
            super(message);
        }
    }

    /** Gelecekten (CompletionException sarmalı açılarak) kullanıcıya gösterilecek mesaj; bilinmeyen hatada {@code null}. */
    public static String userMessage(Throwable ex) {
        Throwable t = ex;
        while (t instanceof CompletionException && t.getCause() != null) t = t.getCause();
        return t instanceof ImeiLookupException ? t.getMessage() : null;
    }
}
