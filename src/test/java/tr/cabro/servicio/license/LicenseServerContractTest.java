package tr.cabro.servicio.license;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Gerçek {@code servicio-license} sunucusuyla uyum. Yalnızca yerel deneme sunucusuna karşı çalıştırılır (deneme kaydı açar):
 * SERVICIO_LICENSE_URL, SERVICIO_LICENSE_KEY (sunucunun açık anahtarı), isteğe bağlı SERVICIO_LICENSE_CODE (1 bilgisayarlık).
 */
@EnabledIfEnvironmentVariable(named = "SERVICIO_LICENSE_URL", matches = "http://(localhost|127\\.0\\.0\\.1):.*")
class LicenseServerContractTest {

    @TempDir Path first;
    @TempDir Path second;

    @Test
    void trialThenActivationThenSeatLimit() throws Exception {
        LicenseManager manager = manager(first);
        assertEquals(LicenseStatus.State.TRIAL, manager.refresh(false).state());
        String code = System.getenv("SERVICIO_LICENSE_CODE");
        if (code == null) return;
        assertEquals(LicenseStatus.State.ACTIVE, manager.activate(code).state());
        assertEquals(LicenseStatus.State.ACTIVE, manager.refresh(false).state());

        LicenseManager other = manager(second);
        LicenseException full = assertThrows(LicenseException.class, () -> other.activate(code));
        assertEquals(LicenseException.Code.SEATS_FULL, full.code);
        assertEquals("Tezgâh", full.machines.getFirst().name());
        other.removeMachine(code, full.machines.getFirst().activationId());
        assertEquals(LicenseStatus.State.ACTIVE, other.activate(code).state());
        assertEquals(LicenseStatus.Reason.RELEASED, manager.refresh(false).reason());
    }

    private static LicenseManager manager(Path folder) {
        String machine = MachineIdForTest.random();
        String[] code = {""};
        return new LicenseManager(folder, new LicenseClient(URI.create(System.getenv("SERVICIO_LICENSE_URL")), "test"),
                new LicenseVerifier(List.of(System.getenv("SERVICIO_LICENSE_KEY"))), () -> machine, new LicenseManager.CodeStore() {
            public String get() { return code[0]; }
            public void set(String value) { code[0] = value; }
        }, "Tezgâh", Clock.systemDefaultZone());
    }

    private static final class MachineIdForTest {
        static String random() {
            try {
                return MachineId.hash(UUID.randomUUID().toString());
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
    }
}
