package tr.cabro.servicio.database.argument;

import org.jdbi.v3.core.argument.Argument;
import org.jdbi.v3.core.argument.ArgumentFactory;
import org.jdbi.v3.core.config.ConfigRegistry;

import java.lang.reflect.Type;
import java.sql.Types;
import java.util.Optional;
import java.util.function.Function;

/**
 * {@code boolean} / {@code Boolean} değerlerini her iki veritabanında da tamsayı (0/1) olarak bağlar. Şemada
 * mantıksal sütunlar {@code INTEGER}; PostgreSQL {@code setBoolean}'ı tamsayı sütununa kabul etmez, SQLite için
 * zaten 0/1 yazılıyordu — davranış değişmez. İlkel {@code boolean} parametreleri de kapsanır; Jdbi'nin
 * yerleşik fabrikası onları {@code setBoolean} ile bağladığı için bu fabrika "hazırlanabilir" (Preparable)
 * olmalı: öncelik ancak böyle alınır.
 */
public class BooleanArgumentFactory implements ArgumentFactory.Preparable {

    @Override
    public Optional<Function<Object, Argument>> prepare(Type type, ConfigRegistry config) {
        if (type != boolean.class && type != Boolean.class) return Optional.empty();
        return Optional.of(value -> value == null
                ? (position, statement, ctx) -> statement.setNull(position, Types.INTEGER)
                : (position, statement, ctx) -> statement.setInt(position, ((Boolean) value) ? 1 : 0));
    }
}
