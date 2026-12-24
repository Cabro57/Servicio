package tr.cabro.servicio.license;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bilgisayarın lisans kodu: işletim sistemi makine kimliğinin uygulamaya özgü özeti. Ham kimlik dışarı verilmez.
 * Hesap değişirse satılmış bütün lisanslar bilgisayarı tanımaz; tuz ve yöntem sabit kalmalı.
 */
final class MachineId {

    private static final String SALT = "servicio-license-v1:";
    private static final Pattern GUID = Pattern.compile("MachineGuid\\s+REG_SZ\\s+(\\S+)");

    private MachineId() {
    }

    static String read() throws IOException {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        return hash(windows ? windowsId() : linuxId());
    }

    static String hash(String raw) throws IOException {
        String id = raw.trim().toLowerCase(Locale.ROOT);
        if (id.isEmpty()) throw new IOException("Makine kimliği boş");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((SALT + id).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static String windowsId() throws IOException {
        String root = System.getenv("SystemRoot");
        String reg = root == null ? "reg" : root + "\\System32\\reg.exe";
        Process process = new ProcessBuilder(reg, "query", "HKLM\\SOFTWARE\\Microsoft\\Cryptography", "/v", "MachineGuid", "/reg:64")
                .redirectErrorStream(true).start();
        process.getOutputStream().close();
        try {
            if (!process.waitFor(10, TimeUnit.SECONDS)) throw new IOException("reg.exe yanıt vermedi");
            // Çıktı birkaç satır, boru tamponuna sığar; süreç bittikten sonra okunabilir.
            Matcher m = GUID.matcher(new String(process.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1));
            if (!m.find()) throw new IOException("MachineGuid okunamadı");
            return m.group(1);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        } finally {
            process.destroyForcibly();
        }
    }

    private static String linuxId() throws IOException {
        Path systemd = Path.of("/etc/machine-id");
        return Files.readString(Files.isReadable(systemd) ? systemd : Path.of("/var/lib/dbus/machine-id"));
    }
}
