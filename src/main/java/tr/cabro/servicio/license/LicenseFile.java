package tr.cabro.servicio.license;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;

/** Bu bilgisayara ait lisans bilgisi, veri klasöründeki {@code license.json}. */
final class LicenseFile {

    private static final Logger log = LoggerFactory.getLogger(LicenseFile.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /**
     * @param token     yenileme anahtarı; deneme ve elle yüklenen belgede null
     * @param firstDay  uygulamanın ilk açıldığı gün
     * @param latestDay görülen en ileri gün; saat geri alınırsa bu kullanılır
     */
    record Content(SignedLicense license, String token, LocalDate firstDay, LocalDate latestDay) {
    }

    private record Json(SignedLicense license, String token, String firstDay, String latestDay) {
    }

    private final Path path;

    LicenseFile(Path path) {
        this.path = path;
    }

    boolean exists() {
        return Files.exists(path);
    }

    /** Dosya yoksa ya da bozuksa bugün başlayan boş içerik döner. */
    Content load(LocalDate today) {
        if (Files.exists(path)) {
            try {
                Json json = GSON.fromJson(Files.readString(path), Json.class);
                return new Content(json.license(), json.token(), LocalDate.parse(json.firstDay()), LocalDate.parse(json.latestDay()));
            } catch (IOException | RuntimeException e) {
                log.warn("Lisans dosyası okunamadı, yeniden oluşturulacak: {}", e.toString());
            }
        }
        return new Content(null, null, today, today);
    }

    void save(Content c) throws IOException {
        Path temp = path.resolveSibling(path.getFileName() + ".tmp");
        Files.writeString(temp, GSON.toJson(new Json(c.license(), c.token(), c.firstDay().toString(), c.latestDay().toString())));
        try {
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
