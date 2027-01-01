package tr.cabro.servicio.database.repository;

import org.jdbi.v3.sqlobject.SqlObject;
import org.jdbi.v3.sqlobject.config.RegisterBeanMapper;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindBean;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.statement.GetGeneratedKeys;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import tr.cabro.servicio.database.filter.ColumnFilterValue;
import tr.cabro.servicio.database.filter.SqlWhereBuilder;
import tr.cabro.servicio.database.mapper.DeviceRowMapper;
import tr.cabro.servicio.model.Device;
import tr.cabro.servicio.model.dto.PageResult;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@RegisterRowMapper(DeviceRowMapper.class)
public interface DeviceRepository extends SqlObject {

    @SqlUpdate("INSERT INTO devices (device_type_id, brand_id, model, serial_no, accessory, created_at) " +
            "VALUES (:deviceType.id, :brand.id, :model, :serialNo, :accessory, :createdAt)")
    @GetGeneratedKeys
    Long insert(@BindBean Device device);

    @SqlUpdate("UPDATE devices SET device_type_id=:deviceType.id, brand_id=:brand.id, model=:model, " +
            "serial_no=:serialNo, accessory=:accessory WHERE id=:id")
    void update(@BindBean Device device);

    /** Dükkân cihazı işareti; genel {@link #update} bu kolona dokunmaz (servis kaydı cihazı güncellerken işaret silinmesin). */
    @SqlUpdate("UPDATE devices SET is_loaner = :loaner, updated_at = CURRENT_TIMESTAMP WHERE id = :id")
    void setLoaner(@Bind("id") Long id, @Bind("loaner") boolean loaner);

    @SqlUpdate("DELETE FROM devices WHERE id = :id")
    void delete(@Bind("id") Long id);

    // ÖNEMLİ: Alias isimleri unique olmalı
    String BASE_SELECT = "SELECT " +
            "d.id, d.model, d.serial_no, d.accessory, " +
            "d.created_at, d.is_deleted, d.updated_at, d.is_loaner, " +
            // Açık emanet (en fazla bir tane): yönü ve kimde olduğu.
            "(SELECT l.direction FROM device_loans l WHERE l.device_id = d.id AND l.returned_at IS NULL AND l.is_deleted = 0) AS open_loan_direction, " +
            "(SELECT COALESCE(NULLIF(TRIM(c.business_name), ''), TRIM(COALESCE(c.first_name, '') || ' ' || COALESCE(c.last_name, ''))) " +
            " FROM device_loans l JOIN customers c ON c.id = l.customer_id " +
            " WHERE l.device_id = d.id AND l.returned_at IS NULL AND l.is_deleted = 0) AS open_loan_party, " +
            "dt.id AS device_type_id, " +
            "dt.name AS device_type_name, " +
            "db.id AS device_brand_id, " +
            "db.name AS device_brand_name " +
            "FROM devices d " +
            "JOIN device_types dt ON d.device_type_id = dt.id " +
            "JOIN device_brands db ON d.brand_id = db.id ";

    @SqlQuery(BASE_SELECT + "WHERE d.id = :id")
    Optional<Device> findById(@Bind("id") Long id);

    @SqlQuery(BASE_SELECT + "WHERE d.id IN (<ids>) AND d.is_deleted = 0")
    List<Device> findByIds(@BindList("ids") List<Long> ids);

    @SqlQuery(BASE_SELECT + "WHERE d.serial_no = :serialNo")
    Optional<Device> findBySerialNo(@Bind("serialNo") String serialNo);

    /**
     * Aynı TAC'li (IMEI'nin ilk 8 hanesi = model kodu) en son kaydedilmiş, modeli dolu cihaz.
     * Yeni bir IMEI okutulduğunda tür/marka/modeli dükkânın kendi geçmişinden önermek için.
     */
    @SqlQuery(BASE_SELECT + "WHERE substr(d.serial_no, 1, 8) = :tac AND length(d.serial_no) = 15 " +
            "AND d.is_deleted = 0 AND d.model IS NOT NULL AND TRIM(d.model) <> '' " +
            "ORDER BY d.created_at DESC, d.id DESC LIMIT 1")
    Optional<Device> findLatestByTac(@Bind("tac") String tac);

    @SqlQuery(BASE_SELECT + "ORDER BY d.created_at DESC, d.id DESC")
    List<Device> findAll();

    @SqlQuery(BASE_SELECT + "WHERE LOWER(db.name) LIKE LOWER(:search) OR LOWER(d.model) LIKE LOWER(:search) OR LOWER(d.serial_no) LIKE LOWER(:search) " +
            "ORDER BY d.created_at DESC, d.id DESC")
    List<Device> search(@Bind("search") String searchTerm);

    // Bir müşterinin daha önce servise getirdiği cihazlar — devices tablosunda customer_id yok,
    // ilişki work_orders üzerinden kuruluyor (bkz. V7 migration notu).
    @SqlQuery(BASE_SELECT + "WHERE d.id IN (SELECT wo.device_id FROM work_orders wo WHERE wo.customer_id = :customerId) " +
            "AND d.is_deleted = 0 ORDER BY d.created_at DESC, d.id DESC")
    List<Device> findByCustomerId(@Bind("customerId") Long customerId);

    // =========================================================================
    // GEÇİCİ: devices.password -> device_access_credentials taşıma desteği.
    // V15 migration'da devices.password kolonu düşürüldüğünde bu metot, LegacyPassword
    // sınıfı ve clearPassword de kaldırılacak (bkz. DeviceAccessCredentialService.migrateLegacyDevicePasswords).
    // Device modelinde artık password alanı olmadığı için ayrı bir hafif DTO kullanılıyor.
    // =========================================================================

    @RegisterBeanMapper(LegacyPassword.class)
    @SqlQuery("SELECT id, password FROM devices WHERE password IS NOT NULL AND password <> ''")
    List<LegacyPassword> findLegacyPasswords();

    @SqlUpdate("UPDATE devices SET password = NULL WHERE id = :id")
    void clearPassword(@Bind("id") Long id);

    class LegacyPassword {
        private Long id;
        private String password;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
    }

    // =========================================================================
    // TABLO BAŞLIĞI FİLTRESİ + SAYFALAMA — dinamik WHERE (SqlWhereBuilder), JDBI SqlObject default metot.
    // =========================================================================

    default PageResult<Device> searchFilteredPaged(String searchTerm, Map<String, ColumnFilterValue> filters,
                                                    int page, int pageSize) {
        return searchFilteredPaged(searchTerm, filters, page, pageSize, null);
    }

    /** Sıralama anahtarları ({@link #SORTS}) sabit bir beyaz listedir; SQL parçası kullanıcıdan gelmez. */
    java.util.Map<String, String> SORTS = java.util.Map.of("NEWEST", "d.created_at DESC", "NAME", "db.name COLLATE NOCASE ASC, d.model COLLATE NOCASE ASC", "OLDEST", "d.created_at ASC");

    default PageResult<Device> searchFilteredPaged(String searchTerm, Map<String, ColumnFilterValue> filters,
                                                    int page, int pageSize, String sortKey) {
        SqlWhereBuilder.Result where = SqlWhereBuilder.build(filters);
        String likeTerm = (searchTerm != null && !searchTerm.isBlank()) ? "%" + searchTerm.trim() + "%" : null;

        StringBuilder whereClause = new StringBuilder("WHERE 1=1").append(where.getWhereFragment());
        if (likeTerm != null) {
            whereClause.append(" AND (LOWER(db.name) LIKE LOWER(:search) OR LOWER(d.model) LIKE LOWER(:search) OR LOWER(d.serial_no) LIKE LOWER(:search))");
        }

        Map<String, Object> countParams = new HashMap<>(where.getParams());
        if (likeTerm != null) countParams.put("search", likeTerm);

        Map<String, Object> params = new HashMap<>(countParams);
        params.put("limit", pageSize);
        params.put("offset", (page - 1) * pageSize);

        String listSql = BASE_SELECT + whereClause + " ORDER BY " + SORTS.getOrDefault(sortKey == null ? "NEWEST" : sortKey, SORTS.get("NEWEST")) + " LIMIT :limit OFFSET :offset";
        String countSql = "SELECT COUNT(*) FROM devices d " +
                "JOIN device_types dt ON d.device_type_id = dt.id " +
                "JOIN device_brands db ON d.brand_id = db.id " + whereClause;

        List<Device> items = getHandle().createQuery(listSql).bindMap(params).map(new DeviceRowMapper()).list();
        long total = getHandle().createQuery(countSql).bindMap(countParams).mapTo(Long.class).one();
        return new PageResult<>(items, page, pageSize, total);
    }
}