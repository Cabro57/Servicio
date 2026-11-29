package tr.cabro.servicio.util;

import org.slf4j.LoggerFactory;

/**
 * Açılış adımlarının sürelerini toplar ve ana pencere görününce tek satırda günlüğe yazar.
 * <p>
 * ÖNEMLİ: Bu sınıf {@link tr.cabro.servicio.Launcher} içinde, logback konfigüre olmadan önce yüklenir.
 * Bu yüzden statik bir Logger alanı TUTMAZ; logger yalnızca {@link #finish} içinde, veri klasörü
 * belirlendikten çok sonra alınır (bkz. Launcher'daki sıralama notu).
 * <p>
 * Adımlar sırayla (başlatma iş parçacığı, ardından EDT) işaretlenir; her adımın süresi bir önceki
 * işaretten bu yana geçen süredir.
 */
public final class StartupTimer {

    private static final long START_NANOS = System.nanoTime();
    private static final long START_MILLIS = System.currentTimeMillis();

    private static final StringBuilder STEPS = new StringBuilder();
    private static long last = START_NANOS;
    private static boolean finished;

    private StartupTimer() {}

    /** Sınıfı yükleyip saati başlatır; {@code Launcher.main}'in ilk satırında çağrılır. */
    public static void begin() {
        // Saat, sınıf yüklenirken (statik alanlar) başlar.
    }

    /** Bir önceki işaretten bu yana geçen süreyi {@code step} adıyla kaydeder. */
    public static synchronized void mark(String step) {
        if (finished) return;
        long now = System.nanoTime();
        if (!STEPS.isEmpty()) STEPS.append(", ");
        STEPS.append(step).append(' ').append((now - last) / 1_000_000).append(" ms");
        last = now;
    }

    /** Son adımı işaretler ve özeti günlüğe yazar. Yalnızca ilk çağrı etkilidir. */
    public static synchronized void finish(String step) {
        if (finished) return;
        mark(step);
        finished = true;
        long total = (System.nanoTime() - START_NANOS) / 1_000_000;
        long jvmBoot = ProcessHandle.current().info().startInstant()
                .map(i -> Math.max(0, START_MILLIS - i.toEpochMilli()))
                .orElse(-1L);
        LoggerFactory.getLogger(StartupTimer.class).info(
                "Açılış süresi: {} ms (JVM başlangıcı ayrıca {} ms) — {}", total, jvmBoot, STEPS);
    }
}
