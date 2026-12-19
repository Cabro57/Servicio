package tr.cabro.servicio.service.exception;

import tr.cabro.servicio.database.SqlDialect;
import tr.cabro.servicio.i18n.Messages;

import java.sql.SQLException;
import java.util.Set;

/**
 * Kayıt, işlem sürerken başka bir bilgisayarda değişti (uzak veritabanı modu): kilit beklemesi
 * zaman aşımına uğradı, kilitlenme (deadlock) ya da serileştirme çakışması oldu, ya da kontrolden
 * sonra aynı benzersiz kayıt başka bir bilgisayarda eklendi.
 * <p>
 * Tüm ekranlar için tek ortak mesaj kullanılır ({@code error.concurrentChange}); ekranlara özel
 * metin yazılmaz. {@link ValidationException} alt sınıfıdır, bu yüzden mesaj kullanıcıya doğrudan gösterilir.
 */
public class ConcurrentChangeException extends ValidationException {

    /** serialization_failure, deadlock_detected, lock_not_available. */
    private static final Set<String> CONFLICT_STATES = Set.of("40001", "40P01", "55P03");
    private static final String UNIQUE_VIOLATION = "23505";

    public ConcurrentChangeException() {
        super(Messages.get("error.concurrentChange"));
    }

    public ConcurrentChangeException(Throwable cause) {
        this();
        initCause(cause);
    }

    /**
     * Hata zincirinde eş zamanlılık çakışması varsa {@link ConcurrentChangeException} döner, yoksa {@code null}.
     * Benzersiz kısıt ihlali yalnızca uzak modda çakışma sayılır: yerelde tek kullanıcı olduğundan
     * gerçek bir yinelenen kayıttır ve çağıranın kendi mesajı geçerlidir.
     */
    public static ConcurrentChangeException from(Throwable error, SqlDialect dialect) {
        if (dialect != SqlDialect.POSTGRESQL) return null;
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof ConcurrentChangeException c) return c;
            if (t instanceof SQLException sql) {
                String state = sql.getSQLState();
                if (state != null && (CONFLICT_STATES.contains(state) || UNIQUE_VIOLATION.equals(state))) {
                    return new ConcurrentChangeException(error);
                }
            }
            if (t.getCause() == t) break;
        }
        return null;
    }
}
