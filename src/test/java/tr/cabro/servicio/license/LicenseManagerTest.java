package tr.cabro.servicio.license;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tr.cabro.servicio.license.LicenseException.Code;
import tr.cabro.servicio.license.LicenseStatus.Reason;
import tr.cabro.servicio.license.LicenseStatus.State;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

class LicenseManagerTest {

    private static final ZoneId ZONE = ZoneId.of("Europe/Istanbul");
    private static final LocalDate DAY = LocalDate.of(2027, 1, 10);
    private static final String MACHINE = "a".repeat(64);
    private static final KeyPair KEY = pair(), OTHER_KEY = pair();

    /** Sahte sunucu yanıtı. */
    private record Reply(int status, String body) {
    }

    @TempDir Path folder;
    private final Map<String, Reply> replies = new ConcurrentHashMap<>();
    private final List<String> requests = java.util.Collections.synchronizedList(new ArrayList<>());
    private HttpServer server;
    private Instant now;
    private String code = "";
    private boolean machineReadable = true;

    @BeforeEach
    void start() throws IOException {
        day(DAY);
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requests.add(path + " " + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            Reply reply = replies.getOrDefault(path, new Reply(502, "<html>Bad gateway</html>"));
            byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(reply.status(), body.length == 0 ? -1 : body.length);
            if (body.length > 0) exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    // ------------------------------------------------------------ belge

    @Test
    void activationIsVerifiedStoredAndSurvivesRestartOffline() throws Exception {
        reply("/v1/activate", 200, activated(doc()));
        LicenseStatus status = manager().activate(" SRV-1 ");
        assertEquals(State.ACTIVE, status.state());
        assertEquals("Mavi Devre", status.document().business());
        assertEquals("SRV-1", code);
        assertTrue(requests.getFirst().contains("\"code\":\"SRV-1\"") && requests.getFirst().contains(MACHINE)
                && requests.getFirst().contains("Tezgâh"));

        server.stop(0);
        LicenseManager restarted = manager();
        assertEquals(State.ACTIVE, restarted.status().state());
        assertCode(Code.UNREACHABLE, () -> restarted.refresh(false));
        assertEquals(State.ACTIVE, restarted.status().state());
    }

    @Test
    void tamperedForeignAndUnknownDocumentsAreRejected() throws Exception {
        LicenseManager manager = manager();
        String good = doc().signed();
        String changed = Base64.getEncoder().encodeToString(doc().expires("2099-01-01").json().getBytes(StandardCharsets.UTF_8));
        assertCode(Code.INVALID_DOCUMENT, () -> manager.importFile(file(good.replaceFirst("\"payload\":\"[^\"]+", "\"payload\":\"" + changed))));
        assertCode(Code.INVALID_DOCUMENT, () -> manager.importFile(file(sign(doc().json(), OTHER_KEY))));
        assertCode(Code.INVALID_DOCUMENT, () -> manager.importFile(file(sign(doc().json().replace("\"v\":1", "\"v\":2"), KEY))));
        assertCode(Code.INVALID_DOCUMENT, () -> manager.importFile(file(sign(doc().json().replace("ACTIVE", "YENI"), KEY))));
        for (String broken : new String[]{"", "{}", "[]", "bozuk", "{\"payload\":\"%%\",\"signature\":\"x\"}", "{\"payload\":\"e30=\",\"signature\":\"AAAA\"}"})
            assertCode(Code.INVALID_DOCUMENT, () -> manager.importFile(file(broken)));
        assertCode(Code.OTHER_MACHINE, () -> manager.importFile(file(doc().machine("b".repeat(64)).signed())));
        assertEquals(State.PENDING, manager.status().state());
        assertEquals(State.ACTIVE, manager.importFile(file(good)).state());
    }

    @Test
    void licenseFileCopiedFromAnotherComputerIsIgnored() throws Exception {
        manager().importFile(file(doc().signed()));
        machineReadable = false; // kimlik okunamıyorsa eldeki lisans düşmez
        assertEquals(State.ACTIVE, manager().status().state());
        LicenseManager other = new LicenseManager(folder, client(), verifier(), () -> "b".repeat(64), store(), "PC", clock());
        assertEquals(State.PENDING, other.status().state());
    }

    @Test
    void olderDocumentCannotReplaceNewerOne() throws Exception {
        LicenseManager manager = manager();
        manager.importFile(file(doc().status("REVOKED").issued(now.plusSeconds(60)).signed()));
        assertCode(Code.OLD_DOCUMENT, () -> manager.importFile(file(doc().signed())));
        assertEquals(Reason.REVOKED, manager.status().reason());
        assertFalse(manager.status().writable());
    }

    // ------------------------------------------------------------ süre sınırları

    @Test
    void expiryAndGraceBoundaries() throws Exception {
        LicenseManager manager = manager();
        manager.importFile(file(doc().expires("2027-01-20").lease("2027-02-09").signed()));
        assertState(manager, "2027-01-20", State.ACTIVE, Reason.NONE, 0);
        assertFalse(manager.status().needsConnection());
        assertState(manager, "2027-01-21", State.GRACE, Reason.EXPIRED, 13);
        assertState(manager, "2027-02-03", State.GRACE, Reason.EXPIRED, 0);
        assertTrue(manager.status().writable());
        assertState(manager, "2027-02-04", State.READ_ONLY, Reason.EXPIRED, 0);
    }

    @Test
    void offlineLeaseWarnsThenEntersGrace() throws Exception {
        LicenseManager manager = manager();
        manager.importFile(file(doc().expires(null).lease("2027-02-09").signed()));
        day(LocalDate.of(2027, 2, 1));
        assertFalse(manager.status().needsConnection());
        day(LocalDate.of(2027, 2, 2));
        assertTrue(manager.status().needsConnection());
        assertState(manager, "2027-02-10", State.GRACE, Reason.OFFLINE, 13);
        assertState(manager, "2027-02-24", State.READ_ONLY, Reason.OFFLINE, 0);
    }

    @Test
    void updateRightEndsOnItsLastDay() throws Exception {
        LicenseDocument d = verifier().verify(new com.google.gson.Gson().fromJson(doc().signed(), SignedLicense.class));
        assertTrue(d.coversUpdate(LocalDate.of(2028, 1, 10)));
        assertFalse(d.coversUpdate(LocalDate.of(2028, 1, 11)));
    }

    @Test
    void turningClockBackDoesNotExtendLicense() throws Exception {
        reply("/v1/activate", 200, activated(doc().expires("2027-01-20")));
        LicenseManager manager = manager();
        manager.activate("SRV-1");
        day(LocalDate.of(2027, 3, 1));
        assertCode(Code.UNREACHABLE, () -> manager.refresh(false)); // görülen gün kaydedilir
        day(DAY);
        assertEquals(State.READ_ONLY, manager.status().state());
        assertEquals(State.READ_ONLY, manager().status().state());
        manager.importFile(file(doc().expires("2027-01-20").signed())); // aynı belge saati sıfırlayamaz
        assertEquals(State.READ_ONLY, manager.status().state());
    }

    @Test
    void newDocumentRepairsClockOnceSetTooFarAhead() throws Exception {
        LicenseManager manager = manager();
        day(LocalDate.of(2037, 1, 1));
        assertCode(Code.UNREACHABLE, () -> manager.refresh(false));
        assertEquals(State.READ_ONLY, manager.status().state());
        day(DAY);
        reply("/v1/trial", 200, doc().type("TRIAL").signed());
        assertEquals(State.TRIAL, manager.refresh(false).state());
        assertEquals(State.TRIAL, manager().status().state());
    }

    // ------------------------------------------------------------ yenileme

    @Test
    void firstRunWorksWithoutServerForLimitedDays() throws Exception {
        LicenseManager manager = manager();
        assertCode(Code.UNREACHABLE, () -> manager.refresh(false));
        assertState(manager, "2027-01-24", State.PENDING, Reason.NONE, 0);
        day(LocalDate.of(2027, 1, 25));
        LicenseManager restarted = manager();
        assertEquals(Reason.NO_LICENSE, restarted.status().reason());
        assertFalse(restarted.status().writable());
    }

    @Test
    void trialIsRequestedOnceAndCarriesExistingInstallFlag() throws Exception {
        reply("/v1/trial", 200, doc().type("TRIAL").signed());
        LicenseManager manager = manager();
        assertEquals(State.TRIAL, manager.refresh(true).state());
        assertTrue(requests.getFirst().contains("\"existingInstall\":true"));
        manager.refresh(true);
        assertEquals(1, requests.size());
    }

    @Test
    void sharedCodeActivatesOtherComputersAndReplacesTrial() throws Exception {
        reply("/v1/trial", 200, doc().type("TRIAL").signed());
        LicenseManager manager = manager();
        manager.refresh(false);
        code = "SRV-1"; // başka bilgisayar kodu ortak veritabanına yazdı
        reply("/v1/activate", 409, "{\"error\":\"SEATS_FULL\",\"machines\":[{\"activationId\":\"id-1\",\"name\":null,\"lastSeenAt\":\"2027-01-09T08:00:00Z\"}]}");
        LicenseException full = assertThrows(LicenseException.class, () -> manager.refresh(false));
        assertEquals(Code.SEATS_FULL, full.code);
        assertEquals("id-1", full.machines.getFirst().activationId());
        assertEquals(State.TRIAL, manager.status().state());

        reply("/v1/deactivate", 204, "");
        manager.removeMachine(code, "id-1");
        reply("/v1/activate", 200, activated(doc().issued(now.plusSeconds(5))));
        assertEquals(State.ACTIVE, manager.refresh(false).state());
    }

    @Test
    void unusableSharedCodeStillAllowsTrial() throws Exception {
        code = "SRV-ESKI";
        reply("/v1/activate", 403, "{\"error\":\"REVOKED\",\"machines\":[]}");
        reply("/v1/trial", 200, doc().type("TRIAL").signed());
        assertEquals(State.TRIAL, manager().refresh(false).state());
    }

    @Test
    void onlySignedDocumentCanStopLicense() throws Exception {
        reply("/v1/activate", 200, activated(doc()));
        LicenseManager manager = manager();
        manager.activate("SRV-1");
        code = "";
        for (Reply bad : List.of(new Reply(403, "{\"error\":\"REVOKED\"}"), new Reply(403, "{\"error\":\"NOT_ACTIVATED\"}"),
                new Reply(500, "{}"), new Reply(429, ""), new Reply(200, "{}"), new Reply(200, "<html>"), new Reply(302, ""))) {
            replies.put("/v1/refresh", bad);
            assertThrows(LicenseException.class, () -> manager.refresh(false), bad.toString());
            assertEquals(State.ACTIVE, manager.status().state(), bad.toString());
        }
        reply("/v1/refresh", 200, doc().status("RELEASED").issued(now.plusSeconds(9)).signed());
        assertEquals(Reason.RELEASED, manager.refresh(false).reason());
        // Bilerek çıkarılan bilgisayar kayıtlı kodla kendiliğinden geri dönmez
        code = "SRV-1";
        int activations = count("/v1/activate");
        manager.refresh(false);
        assertEquals(activations, count("/v1/activate"));
    }

    @Test
    void lostTokenIsRecoveredWithSharedCode() throws Exception {
        reply("/v1/activate", 200, activated(doc()));
        LicenseManager manager = manager();
        manager.activate("SRV-1");
        reply("/v1/refresh", 403, "{\"error\":\"NOT_ACTIVATED\",\"machines\":[]}");
        reply("/v1/activate", 200, activated(doc().issued(now.plusSeconds(5))));
        assertEquals(State.ACTIVE, manager.refresh(false).state());
        assertEquals(2, count("/v1/activate"));
    }

    @Test
    void importedFileForSameLicenseKeepsOnlineRefresh() throws Exception {
        reply("/v1/activate", 200, activated(doc()));
        LicenseManager manager = manager();
        manager.activate("SRV-1");
        manager.importFile(file(doc().issued(now.plusSeconds(5)).signed()));
        reply("/v1/refresh", 200, doc().issued(now.plusSeconds(9)).signed());
        manager.refresh(false);
        assertTrue(requests.getLast().startsWith("/v1/refresh") && requests.getLast().contains("anahtar-1"));
    }

    @Test
    void statusDoesNotWaitForSlowServer() throws Exception {
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        server.createContext("/v1/trial", exchange -> {
            entered.countDown();
            try {
                release.await();
            } catch (InterruptedException ignored) {
            }
            exchange.close();
        });
        LicenseManager manager = manager();
        Thread refresh = new Thread(() -> assertThrows(LicenseException.class, () -> manager.refresh(false)));
        refresh.start();
        entered.await();
        try {
            assertTimeoutPreemptively(java.time.Duration.ofSeconds(1), manager::status);
        } finally {
            release.countDown();
            refresh.join();
        }
    }

    @Test
    void corruptFileStartsOverInsteadOfFailing() throws Exception {
        Files.writeString(folder.resolve("license.json"), "{yarım");
        assertEquals(State.PENDING, manager().status().state());
    }

    @Test
    void machineIdIsStableAndHidesRawValue() throws Exception {
        String id = MachineId.read();
        assertTrue(id.matches("[0-9a-f]{64}"));
        assertEquals(id, MachineId.read());
        // Sabit değer: hesap değişirse satılmış lisanslar bilgisayarı tanımaz
        assertEquals("bbedb0aadc017eac79573da31bff92a690272d940163bdbf0130c2e079943c11", MachineId.hash(" ABC-123\n"));
        assertThrows(IOException.class, () -> MachineId.hash(" "));
    }

    // ------------------------------------------------------------ yardımcılar

    private LicenseManager manager() {
        return new LicenseManager(folder, client(), verifier(), () -> {
            if (!machineReadable) throw new IOException("okunamadı");
            return MACHINE;
        }, store(), "Tezgâh", clock());
    }

    private LicenseClient client() {
        return new LicenseClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "2.20.0");
    }

    private static LicenseVerifier verifier() {
        String key = Base64.getEncoder().encodeToString(KEY.getPublic().getEncoded());
        return new LicenseVerifier(List.of(LicenseVerifier.PUBLIC_KEYS.getFirst(), key));
    }

    private LicenseManager.CodeStore store() {
        return new LicenseManager.CodeStore() {
            public String get() { return code; }
            public void set(String value) { code = value; }
        };
    }

    private Clock clock() {
        return new Clock() {
            public ZoneId getZone() { return ZONE; }
            public Clock withZone(ZoneId z) { return this; }
            public Instant instant() { return now; }
        };
    }

    private void day(LocalDate day) {
        now = day.atTime(12, 0).atZone(ZONE).toInstant();
    }

    private void assertState(LicenseManager manager, String day, State state, Reason reason, long daysLeft) {
        day(LocalDate.parse(day));
        LicenseStatus s = manager.status();
        assertEquals(List.of(state, reason, daysLeft), List.of(s.state(), s.reason(), s.daysLeft()), day);
    }

    private static void assertCode(Code expected, org.junit.jupiter.api.function.Executable action) {
        assertEquals(expected, assertThrows(LicenseException.class, action).code);
    }

    private void reply(String path, int status, String body) {
        replies.put(path, new Reply(status, body));
    }

    private int count(String path) {
        return (int) requests.stream().filter(r -> r.startsWith(path)).count();
    }

    private Path file(String text) throws IOException {
        return Files.writeString(folder.resolve("servicio.lisans"), text);
    }

    private String activated(Doc doc) {
        return "{\"token\":\"anahtar-1\",\"license\":" + doc.signed() + "}";
    }

    private Doc doc() {
        return new Doc("ACTIVE", "SUBSCRIPTION", MACHINE, DAY.atTime(12, 0).atZone(ZONE).toInstant(), "2028-01-10", "2027-02-09");
    }

    private record Doc(String status, String type, String machine, Instant issued, String expires, String lease) {
        Doc status(String v) { return new Doc(v, type, machine, issued, expires, lease); }
        Doc type(String v) { return new Doc(status, v, machine, issued, expires, lease); }
        Doc machine(String v) { return new Doc(status, type, v, issued, expires, lease); }
        Doc issued(Instant v) { return new Doc(status, type, machine, v, expires, lease); }
        Doc expires(String v) { return new Doc(status, type, machine, issued, v, lease); }
        Doc lease(String v) { return new Doc(status, type, machine, issued, expires, v); }

        String json() {
            return ("{\"v\":1,\"status\":\"%s\",\"licenseId\":\"L1\",\"business\":\"Mavi Devre\",\"plan\":\"Yıllık\",\"type\":\"%s\",\"seats\":3,"
                    + "\"machine\":\"%s\",\"issuedAt\":\"%s\",\"expiresAt\":%s,\"updatesUntil\":\"2028-01-10\",\"leaseUntil\":\"%s\",\"graceDays\":14,\"features\":[]}")
                    .formatted(status, type, machine, issued, expires == null ? "null" : "\"" + expires + "\"", lease);
        }

        String signed() {
            return sign(json(), KEY);
        }
    }

    private static String sign(String json, KeyPair key) {
        try {
            byte[] payload = json.getBytes(StandardCharsets.UTF_8);
            Signature s = Signature.getInstance("Ed25519");
            s.initSign(key.getPrivate());
            s.update(payload);
            Base64.Encoder b = Base64.getEncoder();
            return "{\"keyId\":\"test\",\"payload\":\"" + b.encodeToString(payload) + "\",\"signature\":\"" + b.encodeToString(s.sign()) + "\"}";
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static KeyPair pair() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
