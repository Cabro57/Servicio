package tr.cabro.servicio.database;

import tr.cabro.servicio.license.LicenseReadOnlyException;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Lisans salt okunurken Jdbi'ın kullandığı bağlantıdan yazan SQL geçmesini engeller.
 * <p>
 * Denetim ekranlarda değil tek noktadadır: yeni eklenen bir ekran ya da sorgu kendiliğinden kapsanır.
 * Flyway, yedekleme, geri yükleme ve veritabanı aktarımı bağlantıyı Jdbi'dan almadığı için etkilenmez.
 */
final class WriteGuard {

    private static final Pattern COMMENTS = Pattern.compile("/\\*.*?\\*/|--[^\\n]*", Pattern.DOTALL);
    private static final Set<String> READS = Set.of("SELECT", "VALUES", "EXPLAIN", "SHOW", "SET", "BEGIN", "COMMIT", "ROLLBACK",
            "SAVEPOINT", "RELEASE");
    private static final Pattern WRITE_IN_CTE = Pattern.compile("\\b(INSERT\\s+INTO|UPDATE|DELETE\\s+FROM|MERGE\\s+INTO)\\b");
    /** Giriş/PIN ve lisans kodu her zaman yazılabilmeli; yoksa uygulama açılamaz ya da lisans girilemez. */
    private static final Pattern ALLOWED_TABLE = Pattern.compile("(INSERT\\s+(OR\\s+\\w+\\s+)?INTO|UPDATE|DELETE\\s+FROM)\\s+(USERS|APP_SETTINGS)\\b.*",
            Pattern.DOTALL);
    /** Teslim edilen cihazın PIN/şifresini silme sözü lisanstan bağımsız tutulur. */
    private static final Pattern PURGE = Pattern.compile("UPDATE\\s+DEVICE_ACCESS_CREDENTIALS\\s+SET\\s+SECRET_ENCRYPTED\\s*=\\s*NULL\\b.*",
            Pattern.DOTALL);

    private WriteGuard() {
    }

    static boolean blocks(String sql) {
        String s = COMMENTS.matcher(sql).replaceAll(" ").replaceFirst("^[\\s(]+", "").strip().toUpperCase(Locale.ROOT);
        String keyword = s.split("[^A-Z]", 2)[0];
        if (READS.contains(keyword) || s.isEmpty()) return false;
        if (keyword.equals("WITH")) return WRITE_IN_CTE.matcher(s).find();
        return !ALLOWED_TABLE.matcher(s).matches() && !PURGE.matcher(s).matches();
    }

    static Connection readOnly(Connection connection) {
        return proxy(Connection.class, connection);
    }

    /** SQL metni alan bütün JDBC çağrıları (prepareStatement, execute, addBatch…) metni ilk parametrede taşır. */
    private static <T> T proxy(Class<T> type, T target) {
        return type.cast(Proxy.newProxyInstance(WriteGuard.class.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            if (args != null && args.length > 0 && args[0] instanceof String sql && takesSql(method.getName()) && blocks(sql)) {
                throw new LicenseReadOnlyException();
            }
            Object result;
            try {
                result = method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
            return method.getName().equals("createStatement") ? proxy(Statement.class, (Statement) result) : result;
        }));
    }

    private static boolean takesSql(String method) {
        return method.startsWith("prepare") || method.startsWith("execute") || method.equals("addBatch");
    }
}
