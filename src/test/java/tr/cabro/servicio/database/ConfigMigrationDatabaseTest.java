package tr.cabro.servicio.database;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import tr.cabro.servicio.model.enums.DatabaseMode;
import tr.cabro.servicio.settings.AppConfig;
import tr.cabro.servicio.settings.ConfigMigrations;

import static org.assertj.core.api.Assertions.assertThat;

/** Şema v2 → v3: mevcut ayarlar korunur, yeni database bloğu yerel modla gelir. */
class ConfigMigrationDatabaseTest {

    @Test
    void v2DosyaKorunurVeYerelModaGecer() {
        JsonObject root = JsonParser.parseString(
                "{\"schemaVersion\":2,\"ui\":{\"language\":\"en\"},\"tables\":{\"partPageSize\":25}}").getAsJsonObject();

        ConfigMigrations.Result result = ConfigMigrations.migrate(root, new Gson());

        assertThat(result.changed()).isTrue();
        AppConfig config = result.config();
        assertThat(config.getSchemaVersion()).isEqualTo(AppConfig.CURRENT_SCHEMA_VERSION);
        assertThat(config.getUi().getLanguage()).isEqualTo("en");
        assertThat(config.getTables().getPartPageSize()).isEqualTo(25);
        assertThat(config.getDatabase().getMode()).isEqualTo(DatabaseMode.LOCAL);
        assertThat(config.getDatabase().getPort()).isEqualTo(5432);
    }

    @Test
    void v3DosyaDegismez() {
        JsonObject root = JsonParser.parseString(
                "{\"schemaVersion\":3,\"database\":{\"mode\":\"REMOTE\",\"host\":\"sunucu\",\"port\":5433}}").getAsJsonObject();

        ConfigMigrations.Result result = ConfigMigrations.migrate(root, new Gson());

        assertThat(result.changed()).isFalse();
        assertThat(result.config().getDatabase().isRemote()).isTrue();
        assertThat(result.config().getDatabase().getHost()).isEqualTo("sunucu");
        assertThat(result.config().getDatabase().getPort()).isEqualTo(5433);
    }
}
