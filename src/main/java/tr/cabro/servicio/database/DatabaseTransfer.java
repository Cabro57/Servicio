package tr.cabro.servicio.database;

import lombok.extern.slf4j.Slf4j;

import javax.sql.DataSource;
import java.io.File;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Veritabanı aktarımı: yerel (SQLite) ↔ uzak (PostgreSQL), iki yönde de aynı kodla (spec §5.1).
 * <p>
 * Tek transaction'da, tablo sırası FK bağımlılığından türetilerek ve {@value #BATCH}'lük partilerle
 * kopyalar; satırlar belleğe toplu yüklenmez. Her hata (ya da doğrulama farkı) hedefi geri alır.
 * <ul>
 *   <li><b>Stok çift sayımı:</b> stok hareketleri eklenirken tetikleyici seviyeleri ve
 *       {@code stock_quantity}'yi ikinci kez artırır. Bu yüzden seviye tabloları genel kopyaya alınmaz;
 *       hareketlerden sonra silinip kaynaktan birebir yazılır ve {@code stock_quantity} değerleri
 *       kaynaktan üzerine yazılır. Sonunda iki tarafın stok toplamları karşılaştırılır.</li>
 *   <li><b>Kimlik sayaçları:</b> PostgreSQL hedefte {@code setval} ile {@code MAX(id)}'ye ilerletilir.</li>
 *   <li><b>Hedefi boşaltma:</b> PostgreSQL'de {@code TRUNCATE ... CASCADE} (TRUNCATE yetkisi gerekir,
 *       yoksa anlaşılır hata); SQLite'ta {@code DELETE}.</li>
 *   <li><b>Görseller ve anahtar:</b> {@link Options#dataFolder()} verilirse logo/profil fotoğrafları ve
 *       cihaz erişim anahtarı da taşınır (yerel→uzak: yükle ve yayımla; uzak→yerel: indir ve benimse).</li>
 * </ul>
 * Şema sürümleri iki tarafta eşit olmalıdır; hedefi önce migrate etmek çağıranın işidir.
 */
@Slf4j
public final class DatabaseTransfer {

    public static final int BATCH = 500;

    /** Aktarılmayan tablolar: Flyway kaydı ve yalnızca PostgreSQL'e özgü tablolar. */
    private static final Set<String> EXCLUDED = Set.of("flyway_schema_history", "app_secrets", "app_files");

    /** Tetikleyiciyle türetilen tablolar: genel kopyada yok, hareketlerden sonra kaynaktan yazılır. */
    private static final Map<String, String> DERIVED_ITEMS = Map.of(
            "part_stock_levels", "parts", "product_stock_levels", "products");

    /** Hareketleri değiştirilemeyen tablolar (SQLite hedefte DELETE tetikleyiciye takılır). */
    private static final Set<String> IMMUTABLE = Set.of("stock_movements", "product_stock_movements");

    /** "Hedef boş mu" denetiminin baktığı iş tabloları (varsayılan kayıtlar eklenmiş tablolara bakılmaz). */
    private static final List<String> CORE = List.of(
            "customers", "devices", "work_orders", "sales", "payments", "parts", "products", "suppliers", "users");

    public enum Phase { CHECK, WIPE, COPY, STOCK, SEQUENCES, VERIFY, FILES }

    /** İlerleme bildirimi; arayüz Aşama 6'da bağlanır. Çağrılar aktarımı yapan thread'dedir (EDT değil). */
    public interface Progress {
        Progress NONE = new Progress() {};

        default void phase(Phase phase) {}

        /** @param done şimdiye kadar kopyalanan satır, @param total tablodaki satır */
        default void table(String table, long done, long total) {}
    }

    /**
     * @param overwrite  true → hedefte veri olsa bile boşaltılıp üzerine yazılır (kullanıcı onayı çağıranda alınır)
     * @param dataFolder görsellerin ve anahtar dosyasının bulunduğu veri klasörü; {@code null} → görsel/anahtar taşınmaz
     *                   (yedek kopya zip'i anahtarı kendisi taşır)
     */
    public record Options(boolean overwrite, File dataFolder) {}

    public record Result(Map<String, Long> rows, int files) {
        public long totalRows() {
            return rows.values().stream().mapToLong(Long::longValue).sum();
        }
    }

    private DatabaseTransfer() {
    }

    public static Result run(DataSource source, SqlDialect sourceDialect, DataSource target, SqlDialect targetDialect,
                             Options options, Progress progress) {
        if (sourceDialect == targetDialect) throw new IllegalArgumentException("Kaynak ve hedef lehçe aynı olamaz.");
        Progress p = progress != null ? progress : Progress.NONE;
        try (Connection src = source.getConnection(); Connection tgt = target.getConnection()) {
            try {
                src.setAutoCommit(false);
                if (sourceDialect == SqlDialect.POSTGRESQL) {
                    src.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
                    src.setReadOnly(true);
                }
                tgt.setAutoCommit(false);
                Result result = new Transfer(src, tgt, sourceDialect, targetDialect, options, p).execute();
                tgt.commit();
                return result;
            } catch (Throwable t) {
                rollbackQuietly(tgt);
                throw t;
            } finally {
                rollbackQuietly(src);
            }
        } catch (TransferException e) {
            throw e;
        } catch (SQLException | java.io.IOException e) {
            log.error("Veritabanı aktarımı başarısız", e);
            throw new TransferException(e, "transfer.error.failed", rootMessage(e));
        }
    }

    private static void rollbackQuietly(Connection c) {
        try {
            c.rollback();
        } catch (SQLException ignored) {
            // bağlantı zaten kapanmış olabilir
        }
    }

    private static String rootMessage(Throwable t) {
        while (t.getCause() != null && t.getCause() != t) t = t.getCause();
        return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
    }

    // ======================================================================================================

    private static final class Transfer {
        private final Connection src;
        private final Connection tgt;
        private final SqlDialect srcDialect;
        private final SqlDialect tgtDialect;
        private final Options options;
        private final Progress progress;

        /** Tablo → sütun adı → JDBC türü (PostgreSQL tarafının metadata'sı; SQLite'ınki güvenilir değil). */
        private final Map<String, Map<String, Integer>> columns = new LinkedHashMap<>();
        private final Map<String, Long> copied = new LinkedHashMap<>();

        Transfer(Connection src, Connection tgt, SqlDialect srcDialect, SqlDialect tgtDialect, Options options, Progress progress) {
            this.src = src;
            this.tgt = tgt;
            this.srcDialect = srcDialect;
            this.tgtDialect = tgtDialect;
            this.options = options;
            this.progress = progress;
        }

        Result execute() throws SQLException, java.io.IOException {
            progress.phase(Phase.CHECK);
            checkVersions();
            List<String> order = loadTables();
            if (!options.overwrite() && targetHasData()) throw new TransferException("transfer.error.targetNotEmpty");

            progress.phase(Phase.WIPE);
            wipe(order);

            progress.phase(Phase.COPY);
            for (String table : order) copyTable(table, true);

            progress.phase(Phase.STOCK);
            rebuildStock();

            if (tgtDialect == SqlDialect.POSTGRESQL) {
                progress.phase(Phase.SEQUENCES);
                advanceSequences(order);
            }

            progress.phase(Phase.VERIFY);
            verify(order);

            int files = 0;
            if (options.dataFolder() != null) {
                progress.phase(Phase.FILES);
                files = transferFiles();
            }
            return new Result(new LinkedHashMap<>(copied), files);
        }

        // ---------------------------------------------------------------- ön koşullar

        private void checkVersions() throws SQLException {
            Integer a = schemaVersion(src);
            Integer b = schemaVersion(tgt);
            if (a == null || b == null || !a.equals(b)) {
                throw new TransferException("transfer.error.versionMismatch", a, b);
            }
        }

        private static Integer schemaVersion(Connection c) throws SQLException {
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT MAX(CAST(version AS INTEGER)) FROM flyway_schema_history "
                         + "WHERE success = TRUE AND version IS NOT NULL")) {
                if (!rs.next()) return null;
                String v = rs.getString(1);
                return v == null ? null : Integer.valueOf(v);
            }
        }

        /** Aktarılacak tabloları FK sırasına dizer ve sütun bilgilerini toplar. */
        private List<String> loadTables() throws SQLException {
            Connection pgSide = srcDialect == SqlDialect.POSTGRESQL ? src : tgt;
            Set<String> srcTables = tables(src);
            Set<String> tgtTables = tables(tgt);
            Set<String> common = new TreeSet<>(tgtTables);
            common.retainAll(srcTables);
            if (!common.equals(new TreeSet<>(tgtTables)) || !common.equals(new TreeSet<>(srcTables))) {
                Set<String> diff = new TreeSet<>(srcTables);
                diff.addAll(tgtTables);
                diff.removeAll(common);
                throw new TransferException("transfer.error.tableMismatch", String.join(", ", diff));
            }

            for (String table : common) columns.put(table, columnsOf(pgSide, table));
            for (String derived : DERIVED_ITEMS.keySet()) {
                if (!columns.containsKey(derived)) throw new TransferException("transfer.error.tableMismatch", derived);
            }

            // Topolojik sıra: bağımlı olunan tablo önce. Kendine referans (sales.parent_sale_id) kenar sayılmaz;
            // satırlar id sırasıyla okunduğundan üst kayıt önce gelir.
            Map<String, Set<String>> deps = new TreeMap<>();
            for (String table : common) deps.put(table, new TreeSet<>(parents(tgt, table)));
            List<String> order = new ArrayList<>();
            Set<String> done = new LinkedHashSet<>();
            while (done.size() < deps.size()) {
                boolean progressMade = false;
                for (Map.Entry<String, Set<String>> e : deps.entrySet()) {
                    if (done.contains(e.getKey())) continue;
                    if (done.containsAll(e.getValue())) {
                        done.add(e.getKey());
                        order.add(e.getKey());
                        progressMade = true;
                    }
                }
                if (!progressMade) throw new TransferException("transfer.error.cycle");
            }
            return order;
        }

        private Set<String> tables(Connection c) throws SQLException {
            Set<String> out = new TreeSet<>();
            DatabaseMetaData md = c.getMetaData();
            boolean isPg = (c == src ? srcDialect : tgtDialect) == SqlDialect.POSTGRESQL;
            try (ResultSet rs = md.getTables(null, isPg ? c.getSchema() : null, "%", new String[]{"TABLE"})) {
                while (rs.next()) {
                    String name = rs.getString("TABLE_NAME");
                    if (!EXCLUDED.contains(name) && !name.startsWith("sqlite_")) out.add(name);
                }
            }
            return out;
        }

        private Map<String, Integer> columnsOf(Connection c, String table) throws SQLException {
            Map<String, Integer> out = new LinkedHashMap<>();
            boolean isPg = (c == src ? srcDialect : tgtDialect) == SqlDialect.POSTGRESQL;
            try (ResultSet rs = c.getMetaData().getColumns(null, isPg ? c.getSchema() : null, table, "%")) {
                while (rs.next()) out.put(rs.getString("COLUMN_NAME"), rs.getInt("DATA_TYPE"));
            }
            return out;
        }

        private Set<String> parents(Connection c, String table) throws SQLException {
            Set<String> out = new TreeSet<>();
            boolean isPg = (c == src ? srcDialect : tgtDialect) == SqlDialect.POSTGRESQL;
            try (ResultSet rs = c.getMetaData().getImportedKeys(null, isPg ? c.getSchema() : null, table)) {
                while (rs.next()) {
                    String parent = rs.getString("PKTABLE_NAME");
                    if (!parent.equals(table) && !EXCLUDED.contains(parent)) out.add(parent);
                }
            }
            return out;
        }

        private boolean targetHasData() throws SQLException {
            for (String table : CORE) {
                if (columns.containsKey(table) && count(tgt, table) > 0) return true;
            }
            return false;
        }

        // ---------------------------------------------------------------- boşaltma

        private void wipe(List<String> order) throws SQLException {
            if (tgtDialect == SqlDialect.POSTGRESQL) {
                List<String> quoted = new ArrayList<>();
                for (String t : order) quoted.add(quote(t));
                try (Statement st = tgt.createStatement()) {
                    st.execute("TRUNCATE TABLE " + String.join(", ", quoted) + " RESTART IDENTITY CASCADE");
                } catch (SQLException e) {
                    if ("42501".equals(e.getSQLState())) throw new TransferException(e, "transfer.error.truncateDenied");
                    throw e;
                }
                return;
            }
            // SQLite: bağımlıdan başlayarak. Hareket tablolarını tetikleyici sildirmez; boş olmalılar.
            for (int i = order.size() - 1; i >= 0; i--) {
                String table = order.get(i);
                long rows = count(tgt, table);
                if (rows == 0) continue;
                if (IMMUTABLE.contains(table)) throw new TransferException("transfer.error.movementsLocked");
                try (Statement st = tgt.createStatement()) {
                    st.executeUpdate("DELETE FROM " + quote(table));
                }
            }
        }

        // ---------------------------------------------------------------- kopya

        /**
         * @param skipDerived true → seviye tabloları genel kopyada atlanır (hareketlerden sonra {@link #rebuildStock})
         */
        private void copyTable(String table, boolean skipDerived) throws SQLException {
            if (skipDerived && DERIVED_ITEMS.containsKey(table)) return;
            Map<String, Integer> cols = columns.get(table);
            List<String> names = new ArrayList<>(cols.keySet());
            long total = count(src, table);
            progress.table(table, 0, total);

            StringBuilder select = new StringBuilder("SELECT ");
            StringBuilder insert = new StringBuilder("INSERT INTO " + quote(table) + " (");
            StringBuilder marks = new StringBuilder();
            for (int i = 0; i < names.size(); i++) {
                String q = quote(names.get(i));
                select.append(i > 0 ? ", " : "").append(q);
                insert.append(i > 0 ? ", " : "").append(q);
                marks.append(i > 0 ? ", ?" : "?");
            }
            select.append(" FROM ").append(quote(table));
            if (cols.containsKey("id")) select.append(" ORDER BY \"id\"");
            insert.append(") VALUES (").append(marks).append(")");

            long done = 0;
            try (Statement read = src.createStatement(); PreparedStatement write = tgt.prepareStatement(insert.toString())) {
                read.setFetchSize(BATCH);
                try (ResultSet rs = read.executeQuery(select.toString())) {
                    int pending = 0;
                    while (rs.next()) {
                        for (int i = 0; i < names.size(); i++) {
                            bind(write, i + 1, rs, i + 1, cols.get(names.get(i)));
                        }
                        write.addBatch();
                        done++;
                        if (++pending == BATCH) {
                            write.executeBatch();
                            pending = 0;
                            progress.table(table, done, total);
                        }
                    }
                    if (pending > 0) write.executeBatch();
                }
            }
            progress.table(table, done, total);
            copied.put(table, done);
        }

        /** Bir hücreyi kaynaktan okuyup hedef lehçeye uygun bağlar (bkz. sınıf yorumu: her şey metin olarak taşınır). */
        private void bind(PreparedStatement ps, int index, ResultSet rs, int column, int jdbcType) throws SQLException {
            switch (jdbcType) {
                case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB -> {
                    byte[] bytes = rs.getBytes(column);
                    if (bytes == null) ps.setNull(index, Types.NULL);
                    else ps.setBytes(index, bytes);
                }
                case Types.BIGINT, Types.INTEGER, Types.SMALLINT, Types.TINYINT -> {
                    // getString: sqlite-jdbc'nin getLong/wasNull tuzağına girmeden; "5" ve "5.0" ikisi de okunur
                    String s = rs.getString(column);
                    if (s == null) ps.setNull(index, Types.NULL);
                    else ps.setLong(index, asLong(s));
                }
                case Types.TIMESTAMP, Types.DATE, Types.TIME, Types.TIMESTAMP_WITH_TIMEZONE -> {
                    String s = rs.getString(column);
                    if (s == null) ps.setNull(index, Types.NULL);
                    else ps.setString(index, iso(s));
                }
                default -> {
                    String s = rs.getString(column);
                    if (s == null) ps.setNull(index, Types.NULL);
                    else ps.setString(index, s);
                }
            }
        }

        private static long asLong(String s) {
            String t = s.trim();
            try {
                return Long.parseLong(t);
            } catch (NumberFormatException e) {
                return new java.math.BigDecimal(t).longValue();
            }
        }

        /** "2026-12-01 10:00:00" (PostgreSQL ya da SQLite CURRENT_TIMESTAMP) → uygulamanın yazdığı 'T' ayraçlı biçim. */
        private static String iso(String s) {
            return s.length() > 10 && s.charAt(10) == ' ' ? s.substring(0, 10) + 'T' + s.substring(11) : s;
        }

        // ---------------------------------------------------------------- stok

        private void rebuildStock() throws SQLException {
            for (Map.Entry<String, String> e : DERIVED_ITEMS.entrySet()) {
                String levels = e.getKey();
                String items = e.getValue();
                try (Statement st = tgt.createStatement()) {
                    st.executeUpdate("DELETE FROM " + quote(levels)); // tetikleyicinin (çift) yazdıkları
                }
                copyTable(levels, false);

                // parts/products.stock_quantity: tetikleyici hareketlerle ikinci kez artırdı; kaynaktan birebir yaz.
                // Aynı anda kaynak ve hedef seviyeleri toplamları da doğrulanır (verify).
                try (Statement read = src.createStatement();
                     PreparedStatement write = tgt.prepareStatement("UPDATE " + quote(items) + " SET stock_quantity = ? WHERE id = ?")) {
                    read.setFetchSize(BATCH);
                    try (ResultSet rs = read.executeQuery("SELECT \"id\", \"stock_quantity\" FROM " + quote(items))) {
                        int pending = 0;
                        while (rs.next()) {
                            String qty = rs.getString(2);
                            if (qty == null) write.setNull(1, Types.NULL);
                            else write.setLong(1, asLong(qty));
                            write.setLong(2, asLong(rs.getString(1)));
                            write.addBatch();
                            if (++pending == BATCH) {
                                write.executeBatch();
                                pending = 0;
                            }
                        }
                        if (pending > 0) write.executeBatch();
                    }
                }
            }
        }

        private void advanceSequences(List<String> order) throws SQLException {
            for (String table : order) {
                if (!columns.get(table).containsKey("id")) continue;
                String sequence;
                try (PreparedStatement ps = tgt.prepareStatement("SELECT pg_get_serial_sequence(?, 'id')")) {
                    ps.setString(1, quote(table));
                    try (ResultSet rs = ps.executeQuery()) {
                        sequence = rs.next() ? rs.getString(1) : null;
                    }
                }
                if (sequence == null) continue;
                try (PreparedStatement ps = tgt.prepareStatement("SELECT setval(?, GREATEST((SELECT COALESCE(MAX(\"id\"), 0) FROM "
                        + quote(table) + "), 1), (SELECT COUNT(*) FROM " + quote(table) + ") > 0)")) {
                    ps.setString(1, sequence);
                    ps.execute();
                }
            }
        }

        // ---------------------------------------------------------------- doğrulama

        private void verify(List<String> order) throws SQLException {
            for (String table : order) {
                long a = count(src, table);
                long b = count(tgt, table);
                if (a != b) throw new TransferException("transfer.error.verify", table, a, b);
            }
            for (Map.Entry<String, String> e : DERIVED_ITEMS.entrySet()) {
                compareSum(e.getKey(), "quantity");
                compareSum(e.getValue(), "stock_quantity");
            }
        }

        private void compareSum(String table, String column) throws SQLException {
            String sql = "SELECT COALESCE(SUM(" + quote(column) + "), 0) FROM " + quote(table);
            String a = scalar(src, sql);
            String b = scalar(tgt, sql);
            if (!new java.math.BigDecimal(a).equals(new java.math.BigDecimal(b))
                    && new java.math.BigDecimal(a).compareTo(new java.math.BigDecimal(b)) != 0) {
                throw new TransferException("transfer.error.stockVerify", table + "." + column, a, b);
            }
        }

        // ---------------------------------------------------------------- görseller ve anahtar

        private int transferFiles() throws SQLException, java.io.IOException {
            File folder = options.dataFolder();
            int files = 0;
            if (tgtDialect == SqlDialect.POSTGRESQL) {
                // Yerel → uzak: veritabanında adı geçen görselleri yükle, anahtarı yayımla
                for (String[] ref : referencedImages()) {
                    File local = new File(new File(folder, ref[0]), ref[1]);
                    if (!RemoteFiles.isSafe(ref[0], ref[1])) continue;
                    if (!local.isFile()) {
                        log.warn("Aktarımda görsel bulunamadı, atlandı: {}/{}", ref[0], ref[1]);
                        continue;
                    }
                    RemoteFiles.upload(tgt, ref[0], ref[1], local);
                    files++;
                }
                RemoteSecrets.publish(tgt, folder);
            } else {
                // Uzak → yerel: sunucudaki tüm görselleri indir, anahtarı benimse
                for (String[] ref : RemoteFiles.listAll(src)) {
                    if (!RemoteFiles.isSafe(ref[0], ref[1])) continue;
                    if (RemoteFiles.download(src, ref[0], ref[1], new File(new File(folder, ref[0]), ref[1]))) files++;
                }
                RemoteSecrets.adopt(src, folder);
            }
            return files;
        }

        /** Kaynak veritabanında adı geçen (klasör, dosya adı) çiftleri. */
        private List<String[]> referencedImages() throws SQLException {
            List<String[]> out = new ArrayList<>();
            addImages(out, RemoteFiles.LOGOS, "business_profile", "logo_path");
            addImages(out, RemoteFiles.LOGOS, "users", "logo_path");
            addImages(out, RemoteFiles.PROFILES, "users", "profile_picture");
            return out;
        }

        private void addImages(List<String[]> out, String dir, String table, String column) throws SQLException {
            if (!columns.containsKey(table) || !columns.get(table).containsKey(column)) return;
            try (Statement st = src.createStatement();
                 ResultSet rs = st.executeQuery("SELECT DISTINCT " + quote(column) + " FROM " + quote(table)
                         + " WHERE " + quote(column) + " IS NOT NULL")) {
                while (rs.next()) {
                    String name = rs.getString(1);
                    if (name != null && !name.isBlank()) out.add(new String[]{dir, name});
                }
            }
        }

        // ---------------------------------------------------------------- yardımcılar

        private static long count(Connection c, String table) throws SQLException {
            return Long.parseLong(scalar(c, "SELECT COUNT(*) FROM " + quote(table)));
        }

        private static String scalar(Connection c, String sql) throws SQLException {
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                rs.next();
                return rs.getString(1);
            }
        }
    }

    private static String quote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }
}
