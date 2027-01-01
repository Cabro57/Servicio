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
import tr.cabro.servicio.model.WorkOrder;
import tr.cabro.servicio.model.dto.ChartDataDto;
import tr.cabro.servicio.model.dto.PageResult;
import tr.cabro.servicio.model.enums.ServiceStatus;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

// Okumalar v_work_orders view'ından yapılır: durum tarihleri (teslim alma, teslim vb.) geçmişten
// türetilip WorkOrder alanlarına eşlenir. Yazmalar work_orders tablosuna gider.
@RegisterBeanMapper(WorkOrder.class)
public interface WorkOrderRepository extends SqlObject {

    @SqlUpdate("INSERT INTO work_orders (customer_id, device_id, technician_id, reported_fault, " +
            "urgency_status, service_status, warranty_end_date, created_at, updated_at) " +
            "VALUES (:customerId, :deviceId, :technicianId, :reportedFault, " +
            ":urgencyStatus, :serviceStatus, :warrantyEndDate, :createdAt, :updatedAt)")
    @GetGeneratedKeys
    Long insert(@BindBean WorkOrder workOrder);

    @SqlUpdate("UPDATE work_orders SET " +
            "customer_id=:customerId, device_id=:deviceId, technician_id=:technicianId, " +
            "reported_fault=:reportedFault, updated_at=:updatedAt " +
            "WHERE id=:id")
    void update(@BindBean WorkOrder workOrder);

    // Durum tarihleri work_order_status_history'de tutulur (bkz. WorkOrderStatusHistoryRepository);
    // burada yalnızca mevcut durum güncellenir — liste filtreleri ve sayaçlar bu sütunu kullanır.
    @SqlUpdate("UPDATE work_orders SET service_status=:status, updated_at=:updatedAt WHERE id=:id")
    void updateStatus(@Bind("id") Long id,
                      @Bind("status") ServiceStatus status,
                      @Bind("updatedAt") LocalDateTime updatedAt);

    @SqlQuery("SELECT service_status FROM work_orders WHERE id = :id")
    Optional<ServiceStatus> findStatus(@Bind("id") Long id);

    @SqlUpdate("UPDATE work_orders SET detected_fault=:detectedFault, updated_at=:updatedAt WHERE id=:id")
    void updateDetectedFault(@Bind("id") Long id,
                             @Bind("detectedFault") String detectedFault,
                             @Bind("updatedAt") LocalDateTime updatedAt);

    @SqlQuery("SELECT * FROM v_work_orders WHERE id = :id")
    Optional<WorkOrder> findById(@Bind("id") Long id);

    @SqlUpdate("DELETE FROM work_orders WHERE id = :id")
    void delete(@Bind("id") Long id);

    @SqlQuery("SELECT * FROM v_work_orders ORDER BY received_at DESC, id DESC")
    List<WorkOrder> findAll();

    @SqlQuery("SELECT * FROM v_work_orders WHERE customer_id = :customerId ORDER BY received_at DESC, id DESC")
    List<WorkOrder> findByCustomerId(@Bind("customerId") Long customerId);

    @SqlQuery("SELECT * FROM v_work_orders WHERE device_id = :deviceId ORDER BY received_at DESC, id DESC")
    List<WorkOrder> findByDeviceId(@Bind("deviceId") Long deviceId);

    @SqlQuery("SELECT DISTINCT wo.* FROM v_work_orders wo " +
            "INNER JOIN work_order_items woi ON woi.service_id = wo.id " +
            "WHERE woi.part_id = :partId ORDER BY wo.received_at DESC, wo.id DESC")
    List<WorkOrder> findByPartId(@Bind("partId") Long partId);

    @SqlQuery("SELECT * FROM v_work_orders WHERE service_status IN (<statuses>) ORDER BY received_at DESC, id DESC")
    List<WorkOrder> findByStatuses(@BindList("statuses") List<ServiceStatus> statuses);

    @SqlQuery("SELECT * FROM v_work_orders WHERE service_status NOT IN (<statuses>) ORDER BY received_at DESC, id DESC")
    List<WorkOrder> findByStatusesExcluded(@BindList("statuses") List<ServiceStatus> statuses);

    // Arama alanı sadece şikayet/notlarla sınırlı DEĞİL: müşteri adı/telefonu, cihaz marka/model/seri no
    // ve kayıt ID'si de kapsanmalı — sayfalama öncesi client-side arama tüm kolonları tarıyordu, bu kapsamı korur.
    String SEARCH_SELECT = "SELECT s.* ";
    String SEARCH_FROM = "FROM v_work_orders s " +
            "LEFT JOIN customers c ON c.id = s.customer_id " +
            "LEFT JOIN devices d ON d.id = s.device_id " +
            "LEFT JOIN device_brands db ON db.id = d.brand_id " +
            "LEFT JOIN device_types dt ON dt.id = d.device_type_id ";
    String SEARCH_WHERE = "WHERE (" +
            "LOWER(CAST(s.id AS TEXT)) LIKE LOWER(:search) " +
            "OR LOWER(s.reported_fault) LIKE LOWER(:search) " +
            "OR LOWER(c.first_name) LIKE LOWER(:search) OR LOWER(c.last_name) LIKE LOWER(:search) OR LOWER(c.business_name) LIKE LOWER(:search) OR LOWER(c.phone_number_1) LIKE LOWER(:search) " +
            "OR LOWER(db.name) LIKE LOWER(:search) OR LOWER(dt.name) LIKE LOWER(:search) OR LOWER(d.model) LIKE LOWER(:search) OR LOWER(d.serial_no) LIKE LOWER(:search) " +
            "OR EXISTS (SELECT 1 FROM work_order_notes sn WHERE sn.service_id = s.id AND LOWER(sn.note) LIKE LOWER(:search))" +
            ") ";

    @SqlQuery(SEARCH_SELECT + SEARCH_FROM + SEARCH_WHERE + "ORDER BY s.received_at DESC, s.id DESC")
    List<WorkOrder> search(@Bind("search") String searchTerm);

    // =========================================================================
    // SAYFALAMA (LIMIT/OFFSET) — DB-tabanlı liste ekranları ve dashboard için
    // =========================================================================

    @SqlQuery("SELECT * FROM v_work_orders ORDER BY received_at DESC, id DESC LIMIT :limit OFFSET :offset")
    List<WorkOrder> findAllPaged(@Bind("limit") int limit, @Bind("offset") int offset);

    @SqlQuery("SELECT COUNT(*) FROM work_orders")
    long countAll();

    @SqlQuery(SEARCH_SELECT + SEARCH_FROM + SEARCH_WHERE + "ORDER BY s.received_at DESC, s.id DESC LIMIT :limit OFFSET :offset")
    List<WorkOrder> searchPaged(@Bind("search") String searchTerm, @Bind("limit") int limit, @Bind("offset") int offset);

    @SqlQuery("SELECT COUNT(*) " + SEARCH_FROM + SEARCH_WHERE)
    long countSearch(@Bind("search") String searchTerm);

    @SqlQuery(SEARCH_SELECT + SEARCH_FROM + SEARCH_WHERE + "AND s.service_status IN (<statuses>) ORDER BY s.received_at DESC, s.id DESC LIMIT :limit OFFSET :offset")
    List<WorkOrder> searchPagedByStatuses(@Bind("search") String searchTerm, @BindList("statuses") List<ServiceStatus> statuses,
                                          @Bind("limit") int limit, @Bind("offset") int offset);

    @SqlQuery("SELECT COUNT(*) " + SEARCH_FROM + SEARCH_WHERE + "AND s.service_status IN (<statuses>)")
    long countSearchByStatuses(@Bind("search") String searchTerm, @BindList("statuses") List<ServiceStatus> statuses);

    @SqlQuery(SEARCH_SELECT + SEARCH_FROM + SEARCH_WHERE + "AND s.service_status NOT IN (<statuses>) ORDER BY s.received_at DESC, s.id DESC LIMIT :limit OFFSET :offset")
    List<WorkOrder> searchPagedByStatusesExcluded(@Bind("search") String searchTerm, @BindList("statuses") List<ServiceStatus> statuses,
                                                   @Bind("limit") int limit, @Bind("offset") int offset);

    @SqlQuery("SELECT COUNT(*) " + SEARCH_FROM + SEARCH_WHERE + "AND s.service_status NOT IN (<statuses>)")
    long countSearchByStatusesExcluded(@Bind("search") String searchTerm, @BindList("statuses") List<ServiceStatus> statuses);

    @SqlQuery("SELECT * FROM v_work_orders WHERE service_status IN (<statuses>) ORDER BY received_at DESC, id DESC LIMIT :limit OFFSET :offset")
    List<WorkOrder> findByStatusesPaged(@BindList("statuses") List<ServiceStatus> statuses,
                                        @Bind("limit") int limit, @Bind("offset") int offset);

    @SqlQuery("SELECT COUNT(*) FROM work_orders WHERE service_status IN (<statuses>)")
    long countByStatuses(@BindList("statuses") List<ServiceStatus> statuses);

    @SqlQuery("SELECT * FROM v_work_orders WHERE service_status NOT IN (<statuses>) ORDER BY received_at DESC, id DESC LIMIT :limit OFFSET :offset")
    List<WorkOrder> findByStatusesExcludedPaged(@BindList("statuses") List<ServiceStatus> statuses,
                                                 @Bind("limit") int limit, @Bind("offset") int offset);

    @SqlQuery("SELECT COUNT(*) FROM work_orders WHERE service_status NOT IN (<statuses>)")
    long countByStatusesExcluded(@BindList("statuses") List<ServiceStatus> statuses);

    // Ana sayfadaki servis hattı: açık (teslim/iade edilmemiş) iş emirlerinin duruma göre adetleri.
    // label = service_status (enum name), value = adet.
    @RegisterBeanMapper(ChartDataDto.class)
    @SqlQuery("SELECT service_status AS label, COUNT(*) AS value FROM work_orders " +
            "WHERE service_status NOT IN ('DELIVERED', 'RETURN') GROUP BY service_status")
    List<ChartDataDto> countOpenGroupedByStatus();

    @SqlQuery("SELECT COUNT(*) FROM v_work_orders WHERE received_at >= :start AND received_at < :end")
    long countReceivedBetween(@Bind("start") LocalDateTime start, @Bind("end") LocalDateTime end);

    // "Bekleyen Tahsilatlar": kalan tutar > 0 olan iş emirleri. Kalan tutar v_document_balances
    // view'ından gelir (bkz. V19 migration) — belge toplamı - o belgeye tahsis edilmiş ödeme toplamı.
    @SqlQuery("SELECT wo.* FROM v_work_orders wo " +
            "JOIN v_document_balances vb ON vb.document_type = 'WORK_ORDER' AND vb.document_id = wo.id " +
            "WHERE vb.remaining_amount > 0 " +
            "ORDER BY wo.received_at DESC, wo.id DESC LIMIT :limit OFFSET :offset")
    List<WorkOrder> findWithDebtPaged(@Bind("limit") int limit, @Bind("offset") int offset);

    @SqlQuery("SELECT COUNT(*) FROM work_orders wo " +
            "JOIN v_document_balances vb ON vb.document_type = 'WORK_ORDER' AND vb.document_id = wo.id " +
            "WHERE vb.remaining_amount > 0")
    long countWithDebt();

    // =========================================================================
    // TABLO BAŞLIĞI FİLTRESİ — dinamik WHERE (SqlWhereBuilder), JDBI SqlObject default metot.
    // Kolon adları ColumnDef.enumFilter/dateRangeFilter çağrılarında sabit tanımlı (FormWorkOrders),
    // kullanıcıdan gelmez; değerler her zaman bind parametresi (bkz. SqlWhereBuilder).
    // =========================================================================

    /** Servis listesinin sıralama seçenekleri; SQL parçası sabittir, kullanıcıdan gelmez. */
    enum Sort {
        NEWEST("s.received_at DESC"),
        OLDEST("s.received_at ASC, s.id ASC"),
        LONGEST_IN_STATUS("COALESCE(s.status_changed_at, s.received_at) ASC"),
        RECENT_ACTIVITY("COALESCE(s.status_changed_at, s.updated_at, s.received_at) DESC"),
        REMAINING_DESC("(SELECT COALESCE(vb.remaining_amount, 0) FROM v_document_balances vb "
                + "WHERE vb.document_type = 'WORK_ORDER' AND vb.document_id = s.id) DESC, s.received_at DESC"),
        CUSTOMER("c.first_name COLLATE NOCASE ASC, c.last_name COLLATE NOCASE ASC, s.received_at DESC");

        final String orderBy;

        Sort(String orderBy) {
            this.orderBy = orderBy;
        }
    }

    /** Ödeme durumu süzgeci; belge toplamı/kalanı v_document_balances'tan gelir (kalemi olmayan iş = ücret yok). */
    enum PayFilter {
        ALL(null),
        PAID("(bal.total > 0 AND bal.remaining <= 0)"),
        PARTIAL("(bal.total > 0 AND bal.remaining > 0 AND bal.remaining < bal.total)"),
        UNPAID("(bal.total > 0 AND bal.remaining >= bal.total)"),
        FREE("(bal.total = 0)");

        final String sql;

        PayFilter(String sql) {
            this.sql = sql;
        }
    }

    default PageResult<WorkOrder> searchFilteredPaged(String searchTerm, Map<String, ColumnFilterValue> filters,
                                                       int page, int pageSize) {
        return searchFilteredPaged(searchTerm, filters, page, pageSize, Sort.NEWEST, PayFilter.ALL);
    }

    default PageResult<WorkOrder> searchFilteredPaged(String searchTerm, Map<String, ColumnFilterValue> filters,
                                                       int page, int pageSize, Sort sort, PayFilter pay) {
        SqlWhereBuilder.Result where = SqlWhereBuilder.build(filters);
        String from = SEARCH_FROM;
        String whereClause = SEARCH_WHERE + where.getWhereFragment();
        if (pay != null && pay.sql != null) {
            from += "LEFT JOIN (SELECT document_id, COALESCE(total_amount, 0) AS total, COALESCE(remaining_amount, 0) AS remaining "
                    + "FROM v_document_balances WHERE document_type = 'WORK_ORDER') bal ON bal.document_id = s.id ";
            // Kalemi olmayan iş görünümde hiç yer almayabilir: bal.* NULL ise toplam 0 sayılır.
            String fixed = pay.sql.replace("bal.total", "COALESCE(bal.total, 0)").replace("bal.remaining", "COALESCE(bal.remaining, 0)");
            whereClause += "AND " + fixed + " ";
        }

        Map<String, Object> countParams = new HashMap<>(where.getParams());
        countParams.put("search", (searchTerm != null && !searchTerm.isBlank()) ? "%" + searchTerm.trim() + "%" : "%");

        Map<String, Object> params = new HashMap<>(countParams);
        params.put("limit", pageSize);
        params.put("offset", (page - 1) * pageSize);

        String listSql = SEARCH_SELECT + from + whereClause + " ORDER BY " + (sort != null ? sort : Sort.NEWEST).orderBy + ", s.id DESC LIMIT :limit OFFSET :offset";
        String countSql = "SELECT COUNT(*) " + from + whereClause;

        List<WorkOrder> items = getHandle().createQuery(listSql).bindMap(params).map(BeanMapper.of(WorkOrder.class)).list();
        long total = getHandle().createQuery(countSql).bindMap(countParams).mapTo(Long.class).one();
        return new PageResult<>(items, page, pageSize, total);
    }
}