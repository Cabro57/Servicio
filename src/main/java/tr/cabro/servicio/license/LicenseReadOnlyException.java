package tr.cabro.servicio.license;

import tr.cabro.servicio.i18n.Messages;
import tr.cabro.servicio.service.exception.ValidationException;

/** Lisans salt okunurken yapılan kayıt girişimi. Mesajı kullanıcıya doğrudan gösterilir. */
public class LicenseReadOnlyException extends ValidationException {

    public LicenseReadOnlyException() {
        super(Messages.get("error.license.readOnly"));
    }
}
