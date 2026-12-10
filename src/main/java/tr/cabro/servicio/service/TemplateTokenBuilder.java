package tr.cabro.servicio.service;

import tr.cabro.servicio.model.Customer;
import tr.cabro.servicio.model.Device;
import tr.cabro.servicio.model.Business;
import tr.cabro.servicio.model.User;
import tr.cabro.servicio.model.WorkOrder;
import tr.cabro.servicio.i18n.DateFormats;
import tr.cabro.servicio.util.Format;
import tr.cabro.servicio.util.PhoneHelper;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

/** İş emri + işletme profili verilerinden şablon (belge/WhatsApp) yer tutucu değerlerini üretir. */
public final class TemplateTokenBuilder {

    private TemplateTokenBuilder() {
    }

    public static Map<String, String> fromWorkOrder(WorkOrder wo, Business shop) {
        Map<String, String> t = new HashMap<>();
        Customer c = wo.getCustomer();
        Device d = wo.getDevice();

        t.put("musteri_adi", c != null ? c.getFullName() : "-");
        t.put("musteri_telefon", c != null && c.getPhoneNumber1() != null ? PhoneHelper.formatForDisplay(c.getPhoneNumber1()) : "-");
        t.put("cihaz_bilgisi", d != null ? d.getDisplayName() : "-");
        t.put("cihaz_marka", d != null && d.getBrand() != null ? d.getBrand().getName() : "-");
        t.put("cihaz_model", d != null && d.getModel() != null ? d.getModel() : "-");
        t.put("cihaz_seri_no", d != null && d.getSerialNo() != null ? d.getSerialNo() : "-");
        t.put("servis_no", "SRV-" + wo.getId());
        t.put("ariza_aciklamasi", wo.getReportedFault() != null ? wo.getReportedFault() : "-");
        t.put("servis_durumu", wo.getServiceStatus() != null ? wo.getServiceStatus().getDisplayName() : "-");
        t.put("toplam_tutar", Format.formatPrice(wo.getTotalServiceAmount()));
        t.put("odenen_tutar", Format.formatPrice(wo.getTotalPaid()));
        t.put("kalan_tutar", Format.formatPrice(wo.getRemainingAmount()));
        t.put("teslim_alma_tarihi", wo.getReceivedAt() != null ? formatDate(wo.getReceivedAt()) : "-");
        t.put("tamir_baslama_tarihi", wo.getRepairStartedAt() != null ? formatDate(wo.getRepairStartedAt()) : "-");
        t.put("hazir_tarihi", wo.getReadyAt() != null ? formatDate(wo.getReadyAt()) : "-");
        t.put("teslim_tarihi", wo.getDeliveryDate() != null ? formatDate(wo.getDeliveryDate()) : "-");
        t.put("bugunun_tarihi", formatDate(LocalDate.now()));
        t.put("isletme_adi", shop != null && shop.getBusinessName() != null ? shop.getBusinessName() : "-");
        t.put("isletme_telefon", shop != null && shop.getPhoneNumber() != null ? PhoneHelper.formatForDisplay(shop.getPhoneNumber()) : "-");
        t.put("isletme_adres", shop != null && shop.getAddress() != null ? shop.getAddress() : "-");
        putBusinessExtras(t, shop, "-");

        return t;
    }

    /** V28 ile eklenen işletme alanları; boşsa {@code empty} yazılır. */
    public static void putBusinessExtras(Map<String, String> t, Business shop, String empty) {
        t.put("isletme_telefon2", shop != null && notBlank(shop.getPhoneNumber2()) ? PhoneHelper.formatForDisplay(shop.getPhoneNumber2()) : empty);
        t.put("isletme_eposta", shop != null && notBlank(shop.getEmail()) ? shop.getEmail() : empty);
        t.put("isletme_web", shop != null && notBlank(shop.getWebsite()) ? shop.getWebsite() : empty);
        t.put("iban", shop != null && notBlank(shop.getIban()) ? Business.formatIban(shop.getIban()) : empty);
        t.put("banka", shop != null && notBlank(shop.getBankName()) ? shop.getBankName() : empty);
        t.put("hesap_sahibi", shop != null && notBlank(shop.getAccountHolder()) ? shop.getAccountHolder() : empty);
        t.put("calisma_saatleri", shop != null && notBlank(shop.getWorkingHours()) ? shop.getWorkingHours() : empty);
    }

    /** WhatsApp şablon metni Türkçe olduğundan ay adı arayüz dilinden bağımsız Türkçe yazılır. */
    private static String formatDate(java.time.temporal.TemporalAccessor value) {
        return DateFormats.documentDate().format(value);
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
