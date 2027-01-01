package tr.cabro.servicio.database.repository;

import org.jdbi.v3.core.mapper.reflect.BeanMapper;
import org.jdbi.v3.sqlobject.SqlObject;
import org.jdbi.v3.sqlobject.config.RegisterBeanMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindBean;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.statement.GetGeneratedKeys;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import tr.cabro.servicio.database.filter.ColumnFilterValue;
import tr.cabro.servicio.database.filter.SqlWhereBuilder;
import tr.cabro.servicio.model.Supplier;
import tr.cabro.servicio.model.dto.PageResult;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@RegisterBeanMapper(Supplier.class)
public interface SupplierRepository extends SqlObject {

    @SqlUpdate("INSERT INTO suppliers (name, business_name, tax_number, tax_office, email, phone, address, note, role, created_at, updated_at) " +
            "VALUES (:name, :businessName, :taxNumber, :taxOffice, :email, :phone, :address, :note, :role, :createdAt, :updatedAt)")
    @GetGeneratedKeys
    Long insert(@BindBean Supplier supplier);

    @SqlUpdate("UPDATE suppliers SET name=:name, business_name=:businessName, tax_number=:taxNumber, " +
            "tax_office=:taxOffice, email=:email, phone=:phone, address=:address, note=:note, role=:role, updated_at=:updatedAt WHERE id=:id")
    void update(@BindBean Supplier supplier);

    // --- SOFT DELETE İŞLEMLERİ ---
    @SqlUpdate("UPDATE suppliers SET is_deleted = 1, updated_at = CURRENT_TIMESTAMP WHERE id = :id")
    void delete(@Bind("id") Long id);

    @SqlUpdate("UPDATE suppliers SET is_deleted = 1, updated_at = CURRENT_TIMESTAMP WHERE id IN (<ids>)")
    void deleteByIds(@BindList("ids") List<Long> ids);

    // --- SEÇME (SELECT) İŞLEMLERİ ---
    // SELECT * yerine performansı ve güvenilirliği artırmak için kolon isimlerini açıkça yazmak kurumsal bir best-practice'dir.
    @SqlQuery("SELECT id, name, business_name, tax_number, tax_office, email, phone, address, note, role, is_deleted, created_at, updated_at FROM suppliers WHERE id = :id AND is_deleted = 0")
    Optional<Supplier> findById(@Bind("id") Long id);

    @SqlQuery("SELECT id, name, business_name, tax_number, tax_office, email, phone, address, note, role, is_deleted, created_at, updated_at FROM suppliers WHERE id IN (<ids>) AND is_deleted = 0")
    List<Supplier> findByIds(@BindList("ids") List<Long> ids);

    @SqlQuery("SELECT id, name, business_name, tax_number, tax_office, email, phone, address, note, role, is_deleted, created_at, updated_at FROM suppliers WHERE is_deleted = 0 ORDER BY name")
    List<Supplier> findAll();

    // UI tarafındaki arama panellerinde kullanmanız için kullanışlı bir search metodu
    @SqlQuery("SELECT id, name, business_name, tax_number, tax_office, email, phone, address, note, role, is_deleted, created_at, updated_at FROM suppliers WHERE is_deleted = 0 AND " +
            "(LOWER(name) LIKE LOWER(:search) OR LOWER(business_name) LIKE LOWER(:search) OR LOWER(tax_number) LIKE LOWER(:search) OR LOWER(phone) LIKE LOWER(:search)) " +
            "ORDER BY name")
    List<Supplier> search(@Bind("search") String searchTerm);

    // =========================================================================
    // TABLO BAŞLIĞI FİLTRESİ + SAYFALAMA — dinamik WHERE (SqlWhereBuilder), JDBI SqlObject default metot.
    // =========================================================================

    default PageResult<Supplier> searchFilteredPaged(String searchTerm, Map<String, ColumnFilterValue> filters,
                                                      int page, int pageSize) {
        return searchFilteredPaged(searchTerm, filters, page, pageSize, null);
    }

    /** Sıralama anahtarları ({@link #SORTS}) sabit bir beyaz listedir; SQL parçası kullanıcıdan gelmez. */
    java.util.Map<String, String> SORTS = java.util.Map.of("NEWEST", "created_at DESC", "NAME", "name COLLATE NOCASE ASC");

    default PageResult<Supplier> searchFilteredPaged(String searchTerm, Map<String, ColumnFilterValue> filters,
                                                      int page, int pageSize, String sortKey) {
        SqlWhereBuilder.Result where = SqlWhereBuilder.build(filters);
        String likeTerm = (searchTerm != null && !searchTerm.isBlank()) ? "%" + searchTerm.trim() + "%" : null;

        StringBuilder whereClause = new StringBuilder("WHERE is_deleted = 0").append(where.getWhereFragment());
        if (likeTerm != null) {
            whereClause.append(" AND (LOWER(name) LIKE LOWER(:search) OR LOWER(business_name) LIKE LOWER(:search) OR LOWER(tax_number) LIKE LOWER(:search) OR LOWER(phone) LIKE LOWER(:search))");
        }

        Map<String, Object> countParams = new HashMap<>(where.getParams());
        if (likeTerm != null) countParams.put("search", likeTerm);

        Map<String, Object> params = new HashMap<>(countParams);
        params.put("limit", pageSize);
        params.put("offset", (page - 1) * pageSize);

        String listSql = "SELECT id, name, business_name, tax_number, tax_office, email, phone, address, note, role, is_deleted, created_at, updated_at FROM suppliers " +
                whereClause + " ORDER BY " + SORTS.getOrDefault(sortKey == null ? "NEWEST" : sortKey, SORTS.get("NEWEST")) + ", id DESC LIMIT :limit OFFSET :offset";
        String countSql = "SELECT COUNT(*) FROM suppliers " + whereClause;

        List<Supplier> items = getHandle().createQuery(listSql).bindMap(params).map(BeanMapper.of(Supplier.class)).list();
        long total = getHandle().createQuery(countSql).bindMap(countParams).mapTo(Long.class).one();
        return new PageResult<>(items, page, pageSize, total);
    }
}