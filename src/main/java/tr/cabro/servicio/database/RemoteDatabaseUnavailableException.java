package tr.cabro.servicio.database;

/** Sunucuya ulaşılamadı ya da kimlik doğrulanamadı. Yeniden denemek anlamlıdır. */
public class RemoteDatabaseUnavailableException extends RemoteDatabaseException {

    public RemoteDatabaseUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
