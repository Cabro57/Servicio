package tr.cabro.servicio.application.utils;

import tr.cabro.servicio.Servicio;
import tr.cabro.servicio.application.component.LicenseText;
import tr.cabro.servicio.application.component.MessageModal;
import tr.cabro.servicio.application.component.MessageModal.Tone;
import tr.cabro.servicio.application.system.FormManager;
import tr.cabro.servicio.license.LicenseManager;
import tr.cabro.servicio.license.LicenseStatus;

import java.awt.Component;

/**
 * Kayıt formu açılmadan önce lisansa bakar: operatör formu doldurduktan sonra değil, başta öğrensin.
 * Asıl engel veritabanı katmanındadır; bu yalnızca nedenini zamanında söyler.
 */
public final class LicenseGate {

    private LicenseGate() {
    }

    /** Yeni kayıt açılabiliyorsa eylemi çalıştırır, açılamıyorsa nedenini gösterir. */
    public static void run(Component owner, Runnable action) {
        LicenseManager license = Servicio.getInstance().getLicenseManager();
        LicenseStatus status = license.status();
        if (status.writable()) {
            action.run();
            return;
        }
        LicenseText text = LicenseText.of(status);
        MessageModal.of(Tone.WARNING, text.title(), text.detail())
                .primary("Lisansı aç", () -> FormManager.showSettings("Sistem/Lisans"))
                .show(owner);
    }
}
