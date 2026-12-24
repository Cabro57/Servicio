package tr.cabro.servicio.license;

import java.time.Instant;
import java.util.List;

/** Lisans işlemlerinin beklenen hataları; arayüz mesajını {@link #code} belirler. */
public class LicenseException extends Exception {

    public enum Code {
        // Sunucunun döndürdüğü kodlar
        INVALID_CODE, REVOKED, EXPIRED, SEATS_FULL, NOT_ACTIVATED, RELEASE_LIMIT, TRIAL_UNAVAILABLE,
        /** Sunucuya ulaşılamadı ya da anlaşılmayan bir yanıt geldi. */
        UNREACHABLE,
        /** Belge bozuk, imzası geçersiz ya da bu sürümün tanımadığı biçimde. */
        INVALID_DOCUMENT,
        /** Belge başka bir bilgisayar için üretilmiş. */
        OTHER_MACHINE,
        /** Elde daha yeni bir belge var. */
        OLD_DOCUMENT
    }

    /** Bilgisayar sınırı doluyken lisansta kayıtlı bilgisayarlar. */
    public record Machine(String activationId, String name, Instant lastSeenAt) {
    }

    public final Code code;
    public final transient List<Machine> machines;

    public LicenseException(Code code, String message) {
        this(code, message, List.of(), null);
    }

    public LicenseException(Code code, String message, List<Machine> machines, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.machines = machines;
    }
}
