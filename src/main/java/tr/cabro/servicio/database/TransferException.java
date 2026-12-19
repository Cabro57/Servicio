package tr.cabro.servicio.database;

import tr.cabro.servicio.i18n.Messages;
import tr.cabro.servicio.service.exception.ValidationException;

/**
 * Veritabanı aktarımı (yerel ↔ uzak) başarısız oldu. {@link ValidationException} alt sınıfıdır: mesaj
 * i18n anahtarından üretilir ve kullanıcıya doğrudan gösterilir. Aktarım tek transaction'dadır;
 * bu istisna fırlatıldığında hedef değişmemiştir.
 */
public class TransferException extends ValidationException {

    public TransferException(String messageKey, Object... args) {
        super(Messages.get(messageKey, args));
    }

    public TransferException(Throwable cause, String messageKey, Object... args) {
        super(Messages.get(messageKey, args));
        initCause(cause);
    }
}
