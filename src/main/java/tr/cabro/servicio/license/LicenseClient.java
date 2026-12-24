package tr.cabro.servicio.license;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Lisans sunucusunun uçları. Ağ işlemi yapar, EDT'de çağrılmaz. */
final class LicenseClient {

    static final URI SERVER = URI.create("https://lisans.silaelektronik.online");
    private static final int TIMEOUT_MS = 15_000;
    private static final int MAX_RESPONSE = 64 * 1024;

    /** @param token bu bilgisayarın yenileme anahtarı */
    record Activated(String token, SignedLicense license) {
    }

    private final URI server;
    private final String appVersion;
    private final Gson gson = new Gson();

    LicenseClient(URI server, String appVersion) {
        this.server = server;
        this.appVersion = appVersion;
    }

    Activated activate(String code, String machine, String machineName) throws LicenseException {
        JsonObject body = body("code", code, "machine", machine, "machineName", machineName, "appVersion", appVersion);
        return parsed(post("/v1/activate", body), Activated.class);
    }

    SignedLicense refresh(String token, String machine) throws LicenseException {
        return parsed(post("/v1/refresh", body("token", token, "machine", machine, "appVersion", appVersion)), SignedLicense.class);
    }

    SignedLicense trial(String machine, boolean existingInstall) throws LicenseException {
        JsonObject body = body("machine", machine, "appVersion", appVersion);
        body.addProperty("existingInstall", existingInstall);
        return parsed(post("/v1/trial", body), SignedLicense.class);
    }

    void deactivate(String code, String activationId) throws LicenseException {
        post("/v1/deactivate", body("code", code, "activationId", activationId));
    }

    private static JsonObject body(String... pairs) {
        JsonObject o = new JsonObject();
        for (int i = 0; i < pairs.length; i += 2) o.addProperty(pairs[i], pairs[i + 1]);
        return o;
    }

    private <T> T parsed(String json, Class<T> type) throws LicenseException {
        try {
            T value = gson.fromJson(json, type);
            if (value != null) return value;
        } catch (RuntimeException e) {
            throw unreachable("Lisans sunucusunun yanıtı okunamadı", e);
        }
        throw unreachable("Lisans sunucusu boş yanıt verdi", null);
    }

    private String post(String path, JsonObject body) throws LicenseException {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) server.resolve(path).toURL().openConnection();
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("User-Agent", "Servicio");
            connection.setDoOutput(true);
            byte[] bytes = gson.toJson(body).getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(bytes.length);
            connection.getOutputStream().write(bytes);
            int status = connection.getResponseCode();
            if (status >= 200 && status < 300) return read(connection.getInputStream());
            throw error(status, read(connection.getErrorStream()));
        } catch (IOException e) {
            throw unreachable("Lisans sunucusuna ulaşılamadı: " + e.getMessage(), e);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String read(InputStream stream) throws IOException {
        if (stream == null) return "";
        try (stream) {
            return new String(stream.readNBytes(MAX_RESPONSE), StandardCharsets.UTF_8);
        }
    }

    /** Tanınmayan yanıt (vekil sunucu sayfası, 5xx, 429) lisans hatası sayılmaz, sunucu yokmuş gibi davranılır. */
    private static LicenseException error(int status, String body) {
        try {
            JsonObject o = JsonParser.parseString(body).getAsJsonObject();
            LicenseException.Code code = LicenseException.Code.valueOf(o.get("error").getAsString());
            List<LicenseException.Machine> machines = new ArrayList<>();
            if (o.get("machines") instanceof JsonArray array) {
                for (JsonElement e : array) {
                    JsonObject m = e.getAsJsonObject();
                    JsonElement name = m.get("name");
                    machines.add(new LicenseException.Machine(m.get("activationId").getAsString(),
                            name == null || name.isJsonNull() ? "" : name.getAsString(), Instant.parse(m.get("lastSeenAt").getAsString())));
                }
            }
            return new LicenseException(code, "Lisans sunucusu: " + code, List.copyOf(machines), null);
        } catch (RuntimeException e) {
            return unreachable("Lisans sunucusu HTTP " + status + " döndürdü", null);
        }
    }

    private static LicenseException unreachable(String message, Throwable cause) {
        return new LicenseException(LicenseException.Code.UNREACHABLE, message, List.of(), cause);
    }
}
