package tr.cabro.servicio.license;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * Uygulamanın lisans durumu.
 *
 * @param until    bu durumun geçerli olduğu son gün; salt okunurda null
 * @param daysLeft {@code until} gününe kalan gün, son gün 0
 * @param document eldeki belge; hiç belge yoksa null
 */
public record LicenseStatus(State state, Reason reason, LocalDate until, long daysLeft, LicenseDocument document) {

    public enum State {
        /** Henüz belge yok: ne kod girildi ne de deneme sunucudan alınabildi. Uygulama tam çalışır. */
        PENDING,
        TRIAL, ACTIVE,
        /** Süre bitti, ek süre sürüyor. Uygulama tam çalışır. */
        GRACE,
        READ_ONLY
    }

    /** Ek süre ya da salt okunur olmanın nedeni. */
    public enum Reason { NONE, EXPIRED, OFFLINE, REVOKED, RELEASED, NO_LICENSE }

    /** İlk açılışta sunucuya ulaşılamazsa dükkân bu kadar gün belgesiz çalışır. */
    static final int PENDING_DAYS = 14;
    private static final int OFFLINE_WARNING_DAYS = 7;

    static LicenseStatus of(LicenseDocument document, LocalDate firstDay, LocalDate today) {
        if (document == null) {
            LocalDate last = firstDay.plusDays(PENDING_DAYS);
            return today.isAfter(last) ? readOnly(Reason.NO_LICENSE, null) : until(State.PENDING, Reason.NONE, last, today, null);
        }
        if (document.status() == LicenseDocument.Status.REVOKED) return readOnly(Reason.REVOKED, document);
        if (document.status() == LicenseDocument.Status.RELEASED) return readOnly(Reason.RELEASED, document);

        LocalDate end = document.validUntil();
        if (!today.isAfter(end)) {
            boolean trial = document.type() == LicenseDocument.Type.TRIAL;
            return until(trial ? State.TRIAL : State.ACTIVE, Reason.NONE, end, today, document);
        }
        Reason reason = end.equals(document.expiresAt()) ? Reason.EXPIRED : Reason.OFFLINE;
        LocalDate graceEnd = end.plusDays(document.graceDays());
        return today.isAfter(graceEnd) ? readOnly(reason, document) : until(State.GRACE, reason, graceEnd, today, document);
    }

    public boolean writable() {
        return state != State.READ_ONLY;
    }

    /** Lisans sürüyor ama belge uzun süredir yenilenemedi: internet bağlantısı istenmeli. */
    public boolean needsConnection() {
        return state == State.ACTIVE && daysLeft <= OFFLINE_WARNING_DAYS && !until.equals(document.expiresAt());
    }

    private static LicenseStatus until(State state, Reason reason, LocalDate last, LocalDate today, LicenseDocument document) {
        return new LicenseStatus(state, reason, last, ChronoUnit.DAYS.between(today, last), document);
    }

    private static LicenseStatus readOnly(Reason reason, LicenseDocument document) {
        return new LicenseStatus(State.READ_ONLY, reason, null, 0, document);
    }
}
