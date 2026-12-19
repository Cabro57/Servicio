package tr.cabro.servicio.database;

/**
 * Sunucuya bağlanıldı ama veritabanı bu uygulamayla kullanılamaz; yeniden denemek sonucu değiştirmez
 * (veritabanı değişmedikçe ya da uygulama güncellenmedikçe).
 */
public class RemoteDatabaseRejectedException extends RemoteDatabaseException {

    public enum Reason {
        /** Boş olmayan ve Servicio'ya ait olmayan bir veritabanı. */
        NOT_SERVICIO,
        /** Sunucudaki şema bu uygulamadan daha yeni. */
        SCHEMA_TOO_NEW
    }

    private final Reason reason;

    public RemoteDatabaseRejectedException(Reason reason, String message) {
        super(message, null);
        this.reason = reason;
    }

    public Reason getReason() {
        return reason;
    }
}
