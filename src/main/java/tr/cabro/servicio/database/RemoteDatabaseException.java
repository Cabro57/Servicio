package tr.cabro.servicio.database;

/**
 * Uzak (PostgreSQL) veritabanı açılışında oluşan, kullanıcıya anlatılabilecek hataların kökü.
 * Açılış akışı bunu genel {@code RuntimeException}'dan AYRI yakalar: yığın izi yerine "Yeniden dene /
 * Yerel moda dön" seçenekleri sunulur. Mesajlar kullanıcıya gösterilecek Türkçe metindir.
 */
public abstract class RemoteDatabaseException extends RuntimeException {

    protected RemoteDatabaseException(String message, Throwable cause) {
        super(message, cause);
    }
}
