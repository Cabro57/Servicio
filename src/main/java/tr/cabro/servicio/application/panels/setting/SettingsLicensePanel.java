package tr.cabro.servicio.application.panels.setting;

import com.formdev.flatlaf.FlatClientProperties;
import lombok.extern.slf4j.Slf4j;
import net.miginfocom.swing.MigLayout;
import tr.cabro.servicio.Servicio;
import tr.cabro.servicio.application.component.LicenseText;
import tr.cabro.servicio.application.component.MessageModal;
import tr.cabro.servicio.application.component.MessageModal.Tone;
import tr.cabro.servicio.application.component.detail.DetailKit;
import tr.cabro.servicio.application.utils.Ikon;
import tr.cabro.servicio.i18n.DateFormats;
import tr.cabro.servicio.license.LicenseDocument;
import tr.cabro.servicio.license.LicenseException;
import tr.cabro.servicio.license.LicenseManager;
import tr.cabro.servicio.license.LicenseStatus;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * Ayarlar &gt; Sistem &gt; Lisans: lisansın durumu, kod girişi ve internetsiz bilgisayar için lisans dosyası.
 */
@Slf4j
public class SettingsLicensePanel extends JPanel implements SettingsModal.HeaderActions {

    private final LicenseManager license;
    private final Runnable listener = this::render;

    private final JButton checkNow = SettingsKit.headerButton("Şimdi denetle", "icons/refresh-cw.svg");
    private final JLabel statusLine = new JLabel();
    private final JTextArea statusDetail = SettingsKit.wrappingNote("");
    private final JPanel facts = SettingsKit.rows();
    private final JTextField codeField = new JTextField();
    private final JButton activate = DetailKit.primaryButton("Etkinleştir", null, this::activate);
    private final JTextArea result = SettingsKit.wrappingNote("");
    private final JButton importFile = DetailKit.secondaryButton("Lisans dosyası yükle", "icons/folder.svg", this::chooseFile);
    private final JTextArea importResult = SettingsKit.wrappingNote("");

    public SettingsLicensePanel() {
        this(Servicio.getInstance().getLicenseManager());
    }

    public SettingsLicensePanel(LicenseManager license) {
        this.license = license;
        setLayout(new MigLayout("fill, insets 0", "[grow, fill]", "[top]"));
        setOpaque(false);
        add(createPage());
        checkNow.addActionListener(e -> run(result, "Denetleniyor…", "Lisans bilgisi yenilendi.", () -> license.refresh()));
        render();
    }

    @Override
    public List<JComponent> headerActions() {
        return List.of(checkNow);
    }

    private JPanel createPage() {
        JPanel page = SettingsKit.page();

        statusLine.setIconTextGap(8);
        JPanel status = SettingsKit.stack();
        status.add(statusLine);
        status.add(statusDetail, "gaptop -4, gapleft 24, wmin 0");
        status.add(facts, "gaptop 6");
        SettingsKit.section(page, "Durum", "Bu bilgisayarın lisansı.", status);

        codeField.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "SRV-XXXXX-XXXXX-XXXXX-XXXXX-XXXXX");
        codeField.getAccessibleContext().setAccessibleName("Lisans kodu");
        codeField.addActionListener(e -> activate());
        JPanel codeRow = new JPanel(new MigLayout("insets 0, gap 8", "[grow, fill, 200:380:380][]", "[center]"));
        codeRow.setOpaque(false);
        codeRow.add(codeField);
        codeRow.add(activate);
        JPanel code = SettingsKit.stack();
        code.add(codeRow);
        code.add(result, "wmin 0");
        code.add(SettingsKit.wrappingNote("Sunucuya yalnızca lisans kodu, bilgisayarın adı, cihaz kodu ve Servicio sürümü gönderilir. "
                + "Müşteri ve servis kayıtlarınız gönderilmez."), "wmin 0");
        SettingsKit.section(page, "Lisans kodu", "Kod işletmenindir; ortak veritabanındaki diğer bilgisayarlar da kullanır.", code);

        JButton copy = DetailKit.secondaryButton("Cihaz kodunu kopyala", null, this::copyMachineCode);
        JPanel buttons = new JPanel(new MigLayout("insets 0, gap 8", "[][]", "[center]"));
        buttons.setOpaque(false);
        buttons.add(copy);
        buttons.add(importFile);
        JPanel offline = SettingsKit.stack();
        offline.add(SettingsKit.wrappingNote("Cihaz kodunu satıcınıza gönderin, size vereceği dosyayı buradan yükleyin."), "wmin 0");
        offline.add(buttons);
        offline.add(importResult, "wmin 0");
        SettingsKit.section(page, "İnternetsiz bilgisayar", "Bu bilgisayar internete hiç bağlanmıyorsa.", offline);
        show(result, null, null);
        show(importResult, null, null);
        return page;
    }

    // ------------------------------------------------------------------ eylemler

    private void activate() {
        String code = codeField.getText().trim();
        if (code.isEmpty()) {
            show(result, "Lisans kodunu yazın.", "Servicio.dangerColor");
            codeField.requestFocusInWindow();
            return;
        }
        run(result, "Etkinleştiriliyor…", "Lisans etkinleştirildi.", () -> {
            LicenseStatus status = license.activate(code);
            SwingUtilities.invokeLater(() -> codeField.setText(""));
            return status;
        });
    }

    private void chooseFile() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Lisans dosyası seç");
        chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("Lisans dosyası (*.lisans)", "lisans"));
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        run(importResult, "Yükleniyor…", "Lisans dosyası yüklendi.", () -> license.importFile(chooser.getSelectedFile().toPath()));
    }

    private void copyMachineCode() {
        work(() -> {
            String code = license.machineCode();
            SwingUtilities.invokeLater(() -> {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(code), null);
                show(importResult, "Cihaz kodu kopyalandı.", "Servicio.successColor");
            });
        }, importResult);
    }

    private void run(JTextArea target, String busy, String done, Callable<LicenseStatus> action) {
        setBusy(true);
        show(target, busy, "Label.disabledForeground");
        work(() -> {
            action.call();
            SwingUtilities.invokeLater(() -> show(target, done, "Servicio.successColor"));
        }, target);
    }

    private interface Work {
        void run() throws Exception;
    }

    private void work(Work work, JTextArea target) {
        Thread thread = new Thread(() -> {
            try {
                work.run();
            } catch (LicenseException e) {
                log.info("Lisans işlemi başarısız ({}): {}", e.code, e.getMessage());
                SwingUtilities.invokeLater(() -> {
                    show(target, LicenseText.error(e), "Servicio.dangerColor");
                    if (e.code == LicenseException.Code.SEATS_FULL && !e.machines.isEmpty()) askMachine(e.machines);
                });
            } catch (Exception e) {
                log.error("Lisans işlemi tamamlanamadı", e);
                SwingUtilities.invokeLater(() -> show(target, "İşlem tamamlanamadı. Ayrıntılar log dosyasında.", "Servicio.dangerColor"));
            } finally {
                SwingUtilities.invokeLater(() -> setBusy(false));
            }
        }, "lisans-islem");
        thread.setDaemon(true);
        thread.start();
    }

    /** Bilgisayar sınırı dolu: hangisi çıkarılsın? */
    private void askMachine(List<LicenseException.Machine> machines) {
        String typed = codeField.getText().trim();
        String code = typed.isEmpty() ? license.savedCode() : typed;
        JPanel list = new JPanel(new MigLayout("wrap, insets 0, gapy 6", "[grow, fill]"));
        list.setOpaque(false);
        ButtonGroup group = new ButtonGroup();
        for (LicenseException.Machine m : machines) {
            String seen = DateFormats.shortDate().format(LocalDate.ofInstant(m.lastSeenAt(), ZoneId.systemDefault()));
            JRadioButton option = new JRadioButton((m.name().isBlank() ? "Adsız bilgisayar" : m.name()) + "   ·   son kullanım " + seen);
            option.setActionCommand(m.activationId());
            group.add(option);
            list.add(option);
        }
        group.getElements().nextElement().setSelected(true);
        MessageModal.of(Tone.WARNING, "Bilgisayar sınırı dolu",
                        "Bu bilgisayarı eklemek için birini lisanstan çıkarın. Çıkarılan bilgisayarda yeni kayıt yapılamaz. "
                                + "30 günde en fazla 2 bilgisayar çıkarabilirsiniz.")
                .extra(list)
                .primary("Çıkar ve etkinleştir", () -> {
                    String machine = group.getSelection().getActionCommand();
                    run(result, "Etkinleştiriliyor…", "Lisans etkinleştirildi.", () -> {
                        license.removeMachine(code, machine);
                        return license.activate(code);
                    });
                })
                .show(this);
    }

    // ------------------------------------------------------------------ durum

    private void render() {
        LicenseStatus status = license.status();
        LicenseText text = LicenseText.of(status);
        statusLine.setText(text.title());
        statusLine.setIcon(new Ikon(text.icon(), 16, text.color()));
        statusLine.putClientProperty(FlatClientProperties.STYLE, "font: bold +1; foreground: $" + text.color());
        statusDetail.setText(text.detail());

        facts.removeAll();
        LicenseDocument d = status.document();
        if (d != null) {
            if (d.business() != null) fact("İşletme", d.business());
            fact("Paket", d.plan());
            if (d.type() != LicenseDocument.Type.TRIAL) {
                fact("Bilgisayar", d.seats() == null ? "Sınırsız" : "En fazla " + d.seats());
                fact("Güncelleme hakkı", d.updatesUntil() == null ? "Sınırsız" : DateFormats.shortDate().format(d.updatesUntil()) + " gününe kadar");
            }
        }
        facts.setVisible(d != null);
        revalidate();
        repaint();
    }

    private void fact(String name, String value) {
        facts.add(SettingsKit.label(name));
        JLabel label = new JLabel(value);
        label.putClientProperty(FlatClientProperties.STYLE, "font: bold");
        facts.add(label, "wmin 0");
    }

    private void setBusy(boolean busy) {
        for (JComponent c : List.of(checkNow, activate, codeField, importFile)) c.setEnabled(!busy);
    }

    private static void show(JTextArea target, String text, String colorKey) {
        target.setText(text == null ? "" : text);
        target.setVisible(text != null);
        if (colorKey != null) target.putClientProperty(FlatClientProperties.STYLE, "foreground: $" + colorKey);
        if (target.getParent() != null) target.getParent().revalidate();
    }

    @Override
    public void addNotify() {
        super.addNotify();
        license.addListener(listener);
        render();
    }

    @Override
    public void removeNotify() {
        license.removeListener(listener);
        super.removeNotify();
    }
}
