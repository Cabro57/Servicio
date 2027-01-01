package tr.cabro.servicio.database.repository;

import org.jdbi.v3.sqlobject.config.RegisterBeanMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindBean;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.statement.GetGeneratedKeys;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import tr.cabro.servicio.model.WorkOrderNote;

import java.util.List;
import java.util.Optional;

@RegisterBeanMapper(WorkOrderNote.class)
public interface ServiceNoteRepository {

    @SqlUpdate("INSERT INTO work_order_notes (service_id, technician_id, note, created_at) " +
            "VALUES (:serviceId, :technicianId, :note, :createdAt)")
    @GetGeneratedKeys
    Long insert(@BindBean WorkOrderNote note);

    // Bir servise ait tüm notları kronolojik olarak (en yeni en üstte) getirir
    @SqlQuery("SELECT * FROM work_order_notes WHERE service_id = :serviceId ORDER BY created_at DESC, id DESC")
    List<WorkOrderNote> findByServiceId(@Bind("serviceId") Long serviceId);

    // Liste ekranlarında her servis için ayrı sorgu atmamak için toplu sürüm.
    @SqlQuery("SELECT * FROM work_order_notes WHERE service_id IN (<serviceIds>) ORDER BY created_at DESC, id DESC")
    List<WorkOrderNote> findByServiceIds(@BindList("serviceIds") List<Long> serviceIds);

    @SqlQuery("SELECT service_id FROM work_order_notes WHERE id = :id")
    Optional<Long> findServiceId(@Bind("id") Long id);

    // Yanlış yazılan bir notu silmek için
    @SqlUpdate("DELETE FROM work_order_notes WHERE id = :id")
    void delete(@Bind("id") Long id);
}