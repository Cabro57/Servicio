package tr.cabro.servicio.license;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;

/**
 * İmzası doğrulanmış lisans içeriği. Tarihlerin kendisi de geçerli gündür.
 *
 * @param seats        null = sınırsız
 * @param expiresAt    null = süresiz
 * @param updatesUntil null = güncelleme hakkı sınırsız
 * @param leaseUntil   sunucuya ulaşılamazsa belgenin geçerli kaldığı son gün
 */
public record LicenseDocument(Status status, String licenseId, String business, String plan, Type type, Integer seats,
                              String machine, Instant issuedAt, LocalDate expiresAt, LocalDate updatesUntil,
                              LocalDate leaseUntil, int graceDays) {

    /** RELEASED: bu bilgisayar lisanstan çıkarıldı. */
    public enum Status { ACTIVE, REVOKED, RELEASED }

    public enum Type { TRIAL, SUBSCRIPTION, PERPETUAL }

    private static final int VERSION = 1;

    /** Lisans süresi ile çevrimdışı süreden önce biteni. */
    public LocalDate validUntil() {
        return expiresAt != null && expiresAt.isBefore(leaseUntil) ? expiresAt : leaseUntil;
    }

    /** Bu tarihte yayınlanan sürüm kurulabilir mi? */
    public boolean coversUpdate(LocalDate releasedOn) {
        return updatesUntil == null || !releasedOn.isAfter(updatesUntil);
    }

    static LicenseDocument parse(byte[] payload) throws LicenseException {
        try {
            JsonObject o = JsonParser.parseString(new String(payload, StandardCharsets.UTF_8)).getAsJsonObject();
            if (o.get("v").getAsInt() != VERSION) throw new IllegalArgumentException("belge sürümü " + o.get("v"));
            String seats = text(o, "seats");
            return new LicenseDocument(Status.valueOf(required(o, "status")), required(o, "licenseId"),
                    text(o, "business"), required(o, "plan"), Type.valueOf(required(o, "type")),
                    seats == null ? null : Integer.valueOf(seats), required(o, "machine"),
                    Instant.parse(required(o, "issuedAt")), date(o, "expiresAt"), date(o, "updatesUntil"),
                    LocalDate.parse(required(o, "leaseUntil")), o.get("graceDays").getAsInt());
        } catch (RuntimeException e) {
            throw new LicenseException(LicenseException.Code.INVALID_DOCUMENT, "Lisans belgesi okunamadı: " + e.getMessage(),
                    java.util.List.of(), e);
        }
    }

    private static String text(JsonObject o, String name) {
        JsonElement value = o.get(name);
        return value == null || value.isJsonNull() ? null : value.getAsString();
    }

    private static String required(JsonObject o, String name) {
        String value = text(o, name);
        if (value == null) throw new IllegalArgumentException(name + " yok");
        return value;
    }

    private static LocalDate date(JsonObject o, String name) {
        String value = text(o, name);
        return value == null ? null : LocalDate.parse(value);
    }
}
