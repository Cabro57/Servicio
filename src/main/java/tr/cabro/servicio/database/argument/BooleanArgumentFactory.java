package tr.cabro.servicio.database.argument;

import org.jdbi.v3.core.argument.AbstractArgumentFactory;
import org.jdbi.v3.core.argument.Argument;
import org.jdbi.v3.core.config.ConfigRegistry;

import java.sql.Types;

/**
 * {@code Boolean} değerlerini her iki veritabanında da tamsayı (0/1) olarak bağlar. Şemada mantıksal
 * sütunlar {@code INTEGER}; PostgreSQL {@code setBoolean}'ı tamsayı sütununa kabul etmez, SQLite için
 * zaten 0/1 yazılıyordu — davranış değişmez.
 */
public class BooleanArgumentFactory extends AbstractArgumentFactory<Boolean> {

    public BooleanArgumentFactory() {
        super(Types.INTEGER);
    }

    @Override
    protected Argument build(Boolean value, ConfigRegistry config) {
        return (position, statement, ctx) -> statement.setInt(position, value ? 1 : 0);
    }
}
