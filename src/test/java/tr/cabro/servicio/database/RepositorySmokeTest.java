package tr.cabro.servicio.database;

import org.flywaydb.core.Flyway;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Repository duman testi (spec §9 madde 2): her repository'nin her metodu örnek veriyle SQLite'ta VE
 * PostgreSQL'de çalıştırılır; sonuç ya da hata durumu iki lehçede aynı olmalı. PostgreSQL'in daha katı
 * kuralları (GROUP BY, tip uyuşmazlığı, NULL sıralaması...) böyle yakalanır. Her çağrı geri alınan bir
 * transaction içinde yapılır; tohum veri değişmez.
 */
@EnabledIfEnvironmentVariable(named = "SERVICIO_PG_URL", matches = ".+")
class RepositorySmokeTest {

    private static Path tempDir;
    private static PostgresTestDb pgDb;
    private static Jdbi sqlite;
    private static Jdbi pg;

    @BeforeAll
    static void setUp() throws Exception {
        tempDir = Files.createTempDirectory("servicio-smoke");
        String sqliteUrl = "jdbc:sqlite:" + tempDir.resolve("smoke.db").toAbsolutePath() + "?foreign_keys=on";
        Flyway.configure().dataSource("jdbc:sqlite:" + tempDir.resolve("smoke.db").toAbsolutePath(), null, null)
                .locations("classpath:db/migration").baselineOnMigrate(true).load().migrate();
        sqlite = DatabaseManager.configureJdbi(Jdbi.create(() -> DriverManager.getConnection(sqliteUrl)), SqlDialect.SQLITE);

        pgDb = new PostgresTestDb();
        pgDb.migrate();
        pg = DatabaseManager.configureJdbi(Jdbi.create(() -> {
            Connection c = pgDb.connect();
            try (Statement st = c.createStatement()) {
                st.execute("SET TIME ZONE 'UTC'");
            }
            return c;
        }), SqlDialect.POSTGRESQL);

        String seed = Files.readString(Path.of(RepositorySmokeTest.class.getResource("/smoke-seed.sql").toURI()), StandardCharsets.UTF_8);
        for (Jdbi jdbi : List.of(sqlite, pg)) {
            jdbi.useHandle(h -> {
                for (String stmt : seed.split(";\\s*\\n")) {
                    String sql = stmt.replaceAll("(?m)^--.*$", "").trim();
                    if (!sql.isEmpty()) h.execute(sql);
                }
            });
        }
        // PostgreSQL kimlik sayaçları açık id'lerle eklenen tohum verinin ilerisine alınır (aktarımla aynı kural)
        pg.useHandle(h -> {
            List<String> tables = h.createQuery("SELECT table_name FROM information_schema.columns WHERE table_schema = 'public' "
                    + "AND column_name = 'id' AND is_identity = 'YES'").mapTo(String.class).list();
            for (String t : tables) {
                h.execute("SELECT setval(pg_get_serial_sequence('" + t + "', 'id'), COALESCE((SELECT MAX(id) FROM " + t + "), 1), "
                        + "(SELECT MAX(id) FROM " + t + ") IS NOT NULL)");
            }
        });
    }

    @AfterAll
    static void tearDown() throws Exception {
        if (pgDb != null) pgDb.close();
    }

    // ------------------------------------------------------------------ test

    @Test
    void herRepositoryMetoduIkiLehcedeAyniSonucuVerir() throws Exception {
        List<String> mismatches = new ArrayList<>();
        int total = 0, bothError = 0, withData = 0;
        for (Class<?> repo : repositories()) {
            for (Method m : repo.getDeclaredMethods()) {
              if (Modifier.isStatic(m.getModifiers()) || m.isSynthetic() || !Modifier.isPublic(m.getModifiers())) continue;
              for (Variant v : variants(repo, m)) {
                total++;
                String label = repo.getSimpleName() + "." + m.getName() + "(" + m.getParameterCount() + ")" + v.suffix;
                Object[] a1 = v.args, a2 = args(m);
                copyInto(a2, v.args);
                String r1 = run(sqlite, repo, m, a1);
                String r2 = run(pg, repo, m, a2);
                if (r1.startsWith("OK") && !r1.equals("OK []") && !r1.equals("OK None") && !r1.equals("OK null") && r1.equals(r2)) withData++;
                if (r1.startsWith("ERR") && r2.startsWith("ERR")) {
                    bothError++;
                    System.out.println("İKİ TARAFTA DA HATA: " + label + " | " + errKey(r1));
                }
                // Üretilen anahtarlar (kimlik sayaçları geri alınan çağrılarda ilerler) iki lehçede aynı olmak zorunda değil
                if (m.isAnnotationPresent(org.jdbi.v3.sqlobject.statement.GetGeneratedKeys.class)
                        && r1.startsWith("OK") && r2.startsWith("OK")) {
                    r2 = r1;
                }
                if (!r1.equals(r2) && !(r1.startsWith("ERR") && r2.startsWith("ERR"))) {
                    mismatches.add(label + "\n   SQLite: " + cut(r1) + "\n   PG    : " + cut(r2));
                }
                if (r1.startsWith("ERR") && r2.startsWith("ERR") && !errKey(r1).equals(errKey(r2))) {
                    mismatches.add(label + " [iki tarafta farklı hata]\n   SQLite: " + cut(r1) + "\n   PG    : " + cut(r2));
                }
              }
            }
        }
        System.out.println("DUMAN TESTİ: " + total + " çağrı, veri dönen ve iki lehçede aynı: " + withData + ", ikisinde de hata: " + bothError + ", fark: " + mismatches.size());
        assertThat(mismatches).as(String.join("\n", mismatches)).isEmpty();
    }

    private static String cut(String s) {
        return s.length() > 400 ? s.substring(0, 400) + "…" : s;
    }

    /** Hata sınıfı karşılaştırması için: yalnızca FK/UNIQUE/NOT NULL gibi veri hataları iki tarafta da çıkar, sözdizimi hataları çıkmaz. */
    private static String errKey(String err) {
        String low = err.toLowerCase(java.util.Locale.ROOT);
        if (low.contains("unique")) return "unique";
        if (low.contains("foreign key")) return "fk";
        if (low.contains("no such table") || low.contains("does not exist")) return "tablo yok"; // "a" tablo adı ile çağrılan ham metotlar
        if (low.contains("not null") || low.contains("null value") || low.contains("may not be null")) return "notnull";
        if (low.contains("check constraint")) return "check";
        if (low.contains("stok hareketleri")) return "stok";
        return err.length() > 80 ? err.substring(0, 80) : err;
    }

    // ------------------------------------------------------------------ çalıştırma

    private static String run(Jdbi jdbi, Class<?> repo, Method m, Object[] args) {
        return jdbi.withHandle(h -> {
            DatabaseManager.useDialectForTesting(jdbi == pg ? SqlDialect.POSTGRESQL : SqlDialect.SQLITE);
            h.begin();
            try {
                Object target = repo.isInterface() ? h.attach(repo) : repo.getConstructor(Jdbi.class).newInstance(jdbi);
                Object result = m.invoke(target, args);
                return "OK " + dump(result, 0);
            } catch (InvocationTargetException e) {
                Throwable t = e.getCause();
                while (t.getCause() != null && t.getCause() != t) t = t.getCause();
                return "ERR " + t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage()).replace('\n', ' ');
            } catch (Exception e) {
                return "ERR HARNESS " + e;
            } finally {
                try {
                    h.rollback();
                } catch (Exception ignored) {
                    // bağlantı zaten kapanmış olabilir
                }
            }
        });
    }

    private static List<Class<?>> repositories() throws Exception {
        File dir = new File(RepositorySmokeTest.class.getClassLoader().getResource("tr/cabro/servicio/database/repository").toURI());
        List<Class<?>> list = new ArrayList<>();
        for (String f : dir.list()) {
            if (!f.endsWith("Repository.class")) continue;
            if (f.equals("AppSettingRepository.class") && false) continue;
            list.add(Class.forName("tr.cabro.servicio.database.repository." + f.replace(".class", "")));
        }
        list.sort(Comparator.comparing(Class::getSimpleName));
        return list;
    }

    // ------------------------------------------------------------------ örnek argüman üretimi

    private record Variant(String suffix, Object[] args) {}

    /**
     * Bir metodun denenecek argüman kümeleri: enum parametresinin (Bucket, SortKey...) her sabiti; sayfalı arama
     * metotlarında SORTS beyaz listesinin her anahtarı; filtre haritası alan metotlarda ayrıca tarih/enum/kimlik
     * filtreli bir küme.
     */
    @SuppressWarnings("unchecked")
    private static List<Variant> variants(Class<?> repo, Method m) throws Exception {
        List<Variant> list = new ArrayList<>(List.of(new Variant("", args(m))));
        Class<?>[] types = m.getParameterTypes();
        for (int i = 0; i < types.length; i++) {
            if (!types[i].isEnum() || types[i].getEnumConstants().length > 12) continue;
            List<Variant> next = new ArrayList<>();
            for (Variant v : list) {
                for (Object c : types[i].getEnumConstants()) {
                    Object[] a = v.args.clone();
                    a[i] = c;
                    next.add(new Variant(v.suffix + "[" + c + "]", a));
                }
            }
            list = next;
            break;
        }
        if (m.getName().startsWith("searchFilteredPaged") && types.length > 0 && types[types.length - 1] == String.class) {
            Map<String, String> sorts;
            try {
                sorts = (Map<String, String>) repo.getField("SORTS").get(null);
            } catch (NoSuchFieldException e) {
                sorts = Map.of();
            }
            List<Variant> next = new ArrayList<>();
            for (Variant v : list) {
                for (Map.Entry<String, String> e : new TreeMap<>(sorts).entrySet()) {
                    Object[] a = v.args.clone();
                    a[types.length - 1] = e.getKey();
                    next.add(new Variant(v.suffix + "{" + e.getKey() + "}", a));
                }
            }
            if (!next.isEmpty()) list = next;
        }
        for (int i = 0; i < types.length; i++) {
            if (!Map.class.isAssignableFrom(types[i])) continue;
            Map<String, String> sorts;
            try {
                sorts = (Map<String, String>) repo.getField("SORTS").get(null);
            } catch (NoSuchFieldException e) {
                break;
            }
            String column = sorts.get("NEWEST").replaceAll("\\s+(DESC|ASC).*$", "").trim();
            boolean dateColumn = !column.contains("(");
            var dates = new tr.cabro.servicio.database.filter.ColumnFilterValue();
            dates.setDateFrom(LocalDate.of(2026, 11, 1));
            dates.setDateTo(LocalDate.of(2026, 12, 31));
            Map<String, tr.cabro.servicio.database.filter.ColumnFilterValue> filters = new java.util.LinkedHashMap<>();
            if (dateColumn) filters.put(column, dates);
            filters.put("view:x", tr.cabro.servicio.database.filter.ColumnFilterValue.condition("1 = 1"));
            Object[] a = args(m);
            a[i] = filters;
            list.add(new Variant("{filtreli}", a));
            break;
        }
        return list;
    }

    private static void copyInto(Object[] target, Object[] source) {
        System.arraycopy(source, 0, target, 0, source.length);
    }

    private static Object[] args(Method m) throws Exception {
        java.lang.reflect.Parameter[] ps = m.getParameters();
        Object[] out = new Object[ps.length];
        int dateParams = 0;
        for (int i = 0; i < ps.length; i++) {
            String name = ps[i].getName();
            org.jdbi.v3.sqlobject.customizer.Bind bind = ps[i].getAnnotation(org.jdbi.v3.sqlobject.customizer.Bind.class);
            if (bind != null && !bind.value().isEmpty()) name = bind.value();
            org.jdbi.v3.sqlobject.customizer.BindList bindList = ps[i].getAnnotation(org.jdbi.v3.sqlobject.customizer.BindList.class);
            if (bindList != null && !bindList.value().isEmpty()) name = bindList.value();
            out[i] = sample(ps[i].getType(), ps[i].getParameterizedType(), name, 0);
            // Tarih aralığı parametreleri (from, to): tohum verinin tamamını kapsasın
            if (ps[i].getType() == LocalDate.class) out[i] = dateParams++ == 0 ? LocalDate.of(2026, 11, 1) : LocalDate.of(2026, 12, 31);
        }
        return out;
    }

    private static Object sample(Class<?> t, Type g, String name, int depth) throws Exception {
        String n = name == null ? "" : name.toLowerCase();
        if (t == long.class || t == Long.class) return n.contains("offset") ? 0L : 1L;
        if (t == int.class || t == Integer.class) {
            if (n.contains("offset")) return 0;
            if (n.contains("limit") || n.contains("size")) return 10;
            return 1;
        }
        if (t == short.class || t == Short.class) return (short) 1;
        if (t == double.class || t == Double.class) return 1.5;
        if (t == float.class || t == Float.class) return 1.5f;
        if (t == boolean.class || t == Boolean.class) return false;
        if (t == String.class && (n.contains("date") || n.contains("from") || n.equals("to") || n.contains("cutoff"))) return "2026-12-01";
        if (t == String.class) return n.contains("search") || n.contains("term") || n.contains("query") ? "%a%" : "a";
        if (t == BigDecimal.class) return BigDecimal.ONE;
        if (t == LocalDate.class) return LocalDate.of(2026, 12, 1);
        if (t == LocalDateTime.class) return LocalDateTime.of(2026, 12, 1, 0, 0);
        if (t == Optional.class) return Optional.empty();
        if (t.isEnum()) return t.getEnumConstants()[0];
        if (Map.class.isAssignableFrom(t)) return new HashMap<>();
        if (Collection.class.isAssignableFrom(t)) {
            Class<?> elem = Object.class;
            if (g instanceof ParameterizedType pt && pt.getActualTypeArguments()[0] instanceof Class<?> c) elem = c;
            Object one = sample(elem, elem, "item", depth + 1);
            Collection<Object> c = Set.class.isAssignableFrom(t) ? new HashSet<>() : new ArrayList<>();
            if (one != null) c.add(one);
            return c;
        }
        if (t.isArray() || t.isInterface() || depth > 3) return null;
        // Bean: boş kurucu + setter'lar
        try {
            Object bean = t.getDeclaredConstructor().newInstance();
            for (Method s : t.getMethods()) {
                if (!s.getName().startsWith("set") || s.getParameterCount() != 1 || Modifier.isStatic(s.getModifiers())) continue;
                Class<?> pt = s.getParameterTypes()[0];
                Object v = sample(pt, s.getGenericParameterTypes()[0], s.getName().substring(3), depth + 1);
                if (v != null || !pt.isPrimitive()) s.invoke(bean, v);
            }
            return bean;
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ sonuç dökümü

    private static String dump(Object o, int depth) throws Exception {
        if (o == null) return "null";
        if (depth > 6) return "…";
        if (o instanceof BigDecimal b) return b.stripTrailingZeros().toPlainString();
        if (o instanceof Double || o instanceof Float) return String.format(java.util.Locale.ROOT, "%.6f", ((Number) o).doubleValue());
        if (o instanceof LocalDateTime t) return t.withNano(0).toString(); // PostgreSQL mikrosaniye saklar, SQLite saniye
        if (o instanceof CharSequence || o instanceof Number || o instanceof Boolean || o instanceof Enum<?>
                || o instanceof java.time.temporal.Temporal) return o.toString();
        if (o instanceof Optional<?> opt) return opt.isPresent() ? "Some(" + dump(opt.get(), depth + 1) + ")" : "None";
        if (o instanceof Map<?, ?> map) {
            Map<String, String> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) sorted.put(String.valueOf(e.getKey()), dump(e.getValue(), depth + 1));
            return sorted.toString();
        }
        if (o instanceof Collection<?> c) {
            List<String> parts = new ArrayList<>();
            for (Object x : c) parts.add(dump(x, depth + 1));
            return parts.toString();
        }
        if (o.getClass().isArray()) return "array";
        StringBuilder sb = new StringBuilder(o.getClass().getSimpleName()).append('{');
        for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) continue;
                f.setAccessible(true);
                sb.append(f.getName()).append('=').append(dump(f.get(o), depth + 1)).append(';');
            }
        }
        return sb.append('}').toString();
    }
}
