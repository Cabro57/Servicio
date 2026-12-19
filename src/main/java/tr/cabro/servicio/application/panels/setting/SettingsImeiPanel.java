package tr.cabro.servicio.application.panels.setting;

import lombok.extern.slf4j.Slf4j;
import com.formdev.flatlaf.FlatClientProperties;
import net.miginfocom.swing.MigLayout;
import tr.cabro.servicio.Servicio;
import tr.cabro.servicio.application.utils.Ikon;
import tr.cabro.servicio.service.AppSettingService;
import tr.cabro.servicio.service.ServiceManager;
import tr.cabro.servicio.service.imei.ImeiLookupService;

import javax.swing.*;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.math.RoundingMode;

/**
 * Ayarlar &gt; Sistem &gt; IMEI Sorgusu: IMEI'den marka/model bulmanın nasıl çalıştığı ve çevrimiçi
 * sorgu (imeidb.xyz) için API anahtarı. Anahtar işletmeye aittir ({@code app_settings}).
 */
@Slf4j
public class SettingsImeiPanel extends JPanel {

    private final AppSettingService settings = ServiceManager.getAppSettingService();
    private final JPasswordField keyField = new JPasswordField();
    private final JButton checkButton = new JButton("Denetle", new Ikon("icons/search.svg", 14));
    private final JLabel checkResult = SettingsKit.note(" ");

    public SettingsImeiPanel() {
        setLayout(new MigLayout("fill, insets 0", "[grow, fill]", "[top]"));
        setOpaque(false);
        add(createPage());
    }

    private JPanel createPage() {
        JPanel page = SettingsKit.page();

        JPanel how = SettingsKit.stack();
        how.add(SettingsKit.wrappingNote(
                "IMEI'nin ilk 8 hanesi (TAC) cihazın modelini belirler. Sistemde olmayan bir IMEI okutulduğunda "
                        + "önce aynı TAC'li, daha önce kaydedilmiş bir cihaz aranır; bulunursa tür, marka ve model oradan "
                        + "dolar. Bu ücretsizdir ve internet gerektirmez; her yeni modeli bir kez elle girmeniz yeterli."), "wmin 0");
        how.add(SettingsKit.wrappingNote(
                "Aşağıya bir API anahtarı girerseniz, kendi kayıtlarınızda olmayan modeller imeidb.xyz'e sorulur. "
                        + "Servis sorgu başına ücretlidir (ön ödemeli bakiye). Aynı model oturum boyunca ikinci kez sorulmaz; "
                        + "cihaz kaydedildikten sonra da yerel kayıttan bulunur."), "wmin 0");
        SettingsKit.section(page, "Nasıl çalışır", "Model alanı boşsa form doldurulur; yazdığınız bilgi ezilmez.", how);

        keyField.setText(settings.getImeiApiKey());
        keyField.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "Boş: yalnızca kendi kayıtlarınız");
        keyField.putClientProperty(FlatClientProperties.STYLE, "showRevealButton: true");
        keyField.getAccessibleContext().setAccessibleName("imeidb.xyz API anahtarı");
        keyField.addActionListener(e -> saveKey());
        keyField.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                saveKey();
            }
        });
        checkButton.addActionListener(e -> checkKey());

        JPanel rows = SettingsKit.rows();
        rows.add(SettingsKit.label("API anahtarı"));
        JPanel keyRow = new JPanel(new MigLayout("insets 0, gap 8, fillx", "[grow, fill][]", "[center]"));
        keyRow.setOpaque(false);
        keyRow.add(keyField, "wmax 380");
        keyRow.add(checkButton);
        rows.add(keyRow, "growx");
        rows.add(new JLabel());
        rows.add(checkResult, "wmin 0");
        SettingsKit.section(page, "Çevrimiçi sorgu",
                "imeidb.xyz hesabınızdaki gizli anahtar. Anahtar adreste değil istek başlığında gönderilir.", rows);
        return page;
    }

    private String currentKey() {
        return new String(keyField.getPassword()).trim();
    }

    private void saveKey() {
        String key = currentKey();
        if (key.equals(settings.getImeiApiKey())) return;
        settings.setImeiApiKey(key);
        checkResult.setText(" ");
        SettingsKit.saved(this);
    }

    private void checkKey() {
        saveKey();
        String key = currentKey();
        if (key.isEmpty()) {
            showResult("Anahtar girilmedi; yalnızca kendi kayıtlarınıza bakılır.", "$Label.disabledForeground");
            return;
        }
        checkButton.setEnabled(false);
        showResult("Denetleniyor…", "$Label.disabledForeground");
        ServiceManager.getImeiLookupService().balance(key).whenComplete((balance, ex) -> SwingUtilities.invokeLater(() -> {
            checkButton.setEnabled(true);
            if (ex == null) {
                showResult("Anahtar geçerli · kalan bakiye " + balance.setScale(2, RoundingMode.HALF_UP).toPlainString() + " USD",
                        "$Servicio.successColor");
            } else {
                String reason = ImeiLookupService.userMessage(ex);
                if (reason == null) log.error("IMEI anahtarı denetlenemedi", ex);
                showResult(reason != null ? reason : "Anahtar denetlenemedi.", "$Servicio.dangerColor");
            }
        }));
    }

    private void showResult(String text, String colorKey) {
        checkResult.setText(text);
        checkResult.putClientProperty(FlatClientProperties.STYLE, "font: -1; foreground: " + colorKey);
    }
}
