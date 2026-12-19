package tr.cabro.servicio.application.panels.setting;

import com.formdev.flatlaf.FlatClientProperties;
import lombok.extern.slf4j.Slf4j;
import net.miginfocom.swing.MigLayout;
import tr.cabro.servicio.Servicio;
import tr.cabro.servicio.application.component.FormKit;
import tr.cabro.servicio.application.component.MessageModal;
import tr.cabro.servicio.application.component.MessageModal.Tone;
import tr.cabro.servicio.application.component.Inputs;
import tr.cabro.servicio.application.utils.Ikon;
import tr.cabro.servicio.database.DatabaseManager;
import tr.cabro.servicio.database.DatabaseModeSwitcher;
import tr.cabro.servicio.database.DatabaseModeSwitcher.Probe;
import tr.cabro.servicio.database.DatabaseModeSwitcher.TableState;
import tr.cabro.servicio.database.DatabaseTransfer;
import tr.cabro.servicio.database.RemoteDatabase;
import tr.cabro.servicio.database.RemoteDatabaseException;
import tr.cabro.servicio.database.SqlDialect;
import tr.cabro.servicio.i18n.Messages;
import tr.cabro.servicio.model.enums.DatabaseMode;
import tr.cabro.servicio.service.DbExecutor;
import tr.cabro.servicio.service.exception.ValidationException;
import tr.cabro.servicio.settings.AppConfig;
import tr.cabro.servicio.settings.AppSettings;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.concurrent.CompletionException;

/**
 * Ayarlar &gt; Sistem &gt; Veritabanı: verinin yerelde mi (SQLite) yoksa dükkândaki bir PostgreSQL
 * sunucusunda mı tutulduğu. Bağlantı denemesi, uzak moda geçiş (isteğe bağlı aktarımla) ve yerel moda
 * dönüş buradan yapılır. Mod değişikliği uygulama yeniden açılınca etkinleşir.
 * <p>
 * Bağlantı denemesi, aktarım ve yedek işleri {@link DbExecutor} üzerinde çalışır; EDT'de yalnızca
 * pencereler ve metinler güncellenir.
 */
@Slf4j
public class SettingsConnectionPanel extends JPanel {

    private final boolean remote = SqlDialect.current() == SqlDialect.POSTGRESQL;
    private final AppConfig.Database stored = AppSettings.get().getDatabase();

    private final JTextField host = new JTextField();
    private final JSpinner port = new JSpinner(new SpinnerNumberModel(AppConfig.Database.DEFAULT_PORT, 1, 65535, 1));
    private final JTextField database = new JTextField();
    private final JTextField user = new JTextField();
    private final JPasswordField password = new JPasswordField();
    private final JComboBox<String> sslMode = new JComboBox<>(
            RemoteDatabase.SSL_MODES.stream().sorted().toArray(String[]::new));

    private final JButton testButton = new JButton(Messages.get("settings.database.test"));
    private final JButton switchButton = Inputs.primary(new JButton());
    private final JLabel result = new JLabel();
    private final JLabel pending = new JLabel();

    public SettingsConnectionPanel() {
        setLayout(new MigLayout("fill, insets 0", "[grow, fill]", "[top]"));
        setOpaque(false);
        add(createPage());
        load();
    }

    // ------------------------------------------------------------------ sayfa

    private JPanel createPage() {
        JPanel page = SettingsKit.page();

        // --- Durum ---
        JPanel status = SettingsKit.stack();
        JLabel mode = new JLabel(remote
                ? Messages.get("settings.database.mode.remote", stored.getHost(), String.valueOf(stored.getPort()), stored.getDatabase())
                : Messages.get("settings.database.mode.local"));
        mode.setIcon(new Ikon(remote ? "icons/cloud-backup.svg" : "icons/database.svg", 18, "Label.foreground"));
        mode.setIconTextGap(10);
        mode.putClientProperty(FlatClientProperties.STYLE, "font: bold +1");
        status.add(mode);
        status.add(SettingsKit.wrappingNote(Messages.get(remote
                ? "settings.database.mode.remote.hint" : "settings.database.mode.local.hint")), "wmin 0");
        pending.setIcon(new Ikon("icons/triangle-alert.svg", 14, "Servicio.warningColor"));
        pending.setIconTextGap(6);
        pending.putClientProperty(FlatClientProperties.STYLE, "foreground: $Servicio.warningColor");
        pending.setVisible(false);
        status.add(pending, "wmin 0");
        SettingsKit.section(page, Messages.get("settings.database.section.status"),
                Messages.get("settings.database.section.status.hint"), status);

        // --- Bağlantı ---
        JPanel rows = SettingsKit.rows();
        rows.add(SettingsKit.label(Messages.get("settings.database.host")));
        rows.add(host, SettingsKit.FIELD);
        rows.add(SettingsKit.label(Messages.get("settings.database.port")));
        rows.add(port, "w 90!");
        rows.add(SettingsKit.label(Messages.get("settings.database.name")));
        rows.add(database, SettingsKit.FIELD);
        rows.add(SettingsKit.label(Messages.get("settings.database.user")));
        rows.add(user, SettingsKit.FIELD);
        rows.add(SettingsKit.label(Messages.get("settings.database.password")));
        rows.add(password, SettingsKit.FIELD);
        rows.add(SettingsKit.label(Messages.get("settings.database.ssl")));
        rows.add(sslMode, "w 160!");
        rows.add(SettingsKit.wrappingNote(Messages.get("settings.database.ssl.hint")), "skip, wmin 0, wmax 380");

        result.setIconTextGap(6);
        JPanel actions = new JPanel(new MigLayout("insets 0, gap 8", "[][]", "[center]"));
        actions.setOpaque(false);
        actions.add(testButton);
        actions.add(switchButton);
        rows.add(actions, "skip, gaptop 6");
        rows.add(result, "skip, wmin 0, wmax 380");
        SettingsKit.section(page, Messages.get("settings.database.section.connection"),
                Messages.get("settings.database.section.connection.hint"), rows);

        // --- Güvenlik ---
        JPanel security = SettingsKit.stack();
        security.add(SettingsKit.wrappingNote(Messages.get("settings.database.security.network")), "wmin 0");
        security.add(SettingsKit.wrappingNote(Messages.get("settings.database.security.keys")), "wmin 0");
        SettingsKit.section(page, Messages.get("settings.database.section.security"),
                Messages.get("settings.database.section.security.hint"), security);

        testButton.addActionListener(e -> test());
        switchButton.setText(Messages.get(remote ? "settings.database.toLocal" : "settings.database.toRemote"));
        switchButton.addActionListener(e -> {
            if (remote) startReturnToLocal();
            else startSwitchToRemote();
        });
        return page;
    }

    private void load() {
        host.setText(stored.getHost());
        port.setValue(stored.getPort());
        database.setText(stored.getDatabase());
        user.setText(stored.getUser());
        password.setText(remote || !stored.isRemote() ? safePassword() : "");
        sslMode.setSelectedItem(stored.getSslMode());

        // Çalışırken bağlantı alanları değiştirilmez: mod değişikliği yeniden başlatmayla etkinleşir.
        for (JComponent c : Arrays.asList(host, port, database, user, password, sslMode)) c.setEnabled(!remote);
        if (stored.isRemote() != remote) {
            // Mod değişti ama uygulama henüz yeniden açılmadı: yeni geçişler başlatılamaz.
            pending.setText(Messages.get("settings.database.pending"));
            pending.setVisible(true);
            switchButton.setEnabled(false);
            testButton.setEnabled(false);
        }
    }

    private String safePassword() {
        try {
            return stored.password();
        } catch (RuntimeException e) {
            return "";
        }
    }

    // ------------------------------------------------------------------ bağlantı testi

    /** Alanlardan bağlantı ayarı kurar; geçersizse hata gösterip null döner. */
    private AppConfig.Database readConfig() {
        if (remote) return stored;
        String h = host.getText().trim();
        String u = user.getText().trim();
        String db = database.getText().trim();
        if (h.isEmpty() || u.isEmpty() || db.isEmpty()) {
            showResult(false, Messages.get("settings.database.error.missing"));
            return null;
        }
        AppConfig.Database cfg = new AppConfig.Database();
        cfg.setMode(DatabaseMode.REMOTE);
        cfg.setHost(h);
        cfg.setPort((Integer) port.getValue());
        cfg.setDatabase(db);
        cfg.setUser(u);
        cfg.setPassword(new String(password.getPassword()));
        cfg.setSslMode((String) sslMode.getSelectedItem());
        return cfg;
    }

    private void test() {
        AppConfig.Database cfg = readConfig();
        if (cfg == null) return;
        probe(cfg, probe -> showResult(!probe.serverIsNewer() && probe.state() != TableState.FOREIGN, describe(probe)));
    }

    /** Bağlantıyı arka planda dener (en çok 10 sn); sonuç EDT'de {@code onProbe}'a, hata sonuç satırına gider. */
    private void probe(AppConfig.Database cfg, java.util.function.Consumer<Probe> onProbe) {
        setBusy(true);
        showNeutral(Messages.get("settings.database.testing"));
        DbExecutor.supply(() -> DatabaseModeSwitcher.probe(cfg)).whenComplete((p, ex) -> SwingUtilities.invokeLater(() -> {
            setBusy(false);
            if (ex != null) {
                showResult(false, messageOf(ex));
            } else {
                onProbe.accept(p);
            }
        }));
    }

    private String describe(Probe p) {
        if (p.state() == TableState.FOREIGN) return Messages.get("settings.database.result.foreign");
        if (p.serverIsNewer()) return Messages.get("settings.database.result.tooNew", p.schemaVersion(), p.bundledVersion());
        String content = Messages.get(switch (p.state()) {
            case EMPTY -> "settings.database.result.empty";
            default -> p.hasData() ? "settings.database.result.hasData" : "settings.database.result.noData";
        });
        String schema = p.schemaVersion() == null ? "—" : "V" + p.schemaVersion();
        return Messages.get("settings.database.result.ok", p.serverVersion(), schema, content);
    }

    // ------------------------------------------------------------------ yerel → uzak

    private void startSwitchToRemote() {
        AppConfig.Database cfg = readConfig();
        if (cfg == null) return;
        probe(cfg, p -> {
            if (p.state() == TableState.FOREIGN || p.serverIsNewer()) {
                showResult(false, describe(p));
                return;
            }
            showResult(true, describe(p));
            showSwitchToRemoteDialog(cfg, p);
        });
    }

    private void showSwitchToRemoteDialog(AppConfig.Database cfg, Probe p) {
        SettingsDialog d = new SettingsDialog(Messages.get("settings.database.toRemote.title"), 520);
        d.lead(Messages.get("settings.database.toRemote.lead", cfg.getHost()));

        JRadioButton transfer = new JRadioButton();
        JRadioButton useServer = new JRadioButton(Messages.get("settings.database.choice.useServer"));
        ButtonGroup group = new ButtonGroup();
        group.add(transfer);
        group.add(useServer);
        JPanel body = d.body();

        boolean serverHasData = p.state() == TableState.SERVICIO && p.hasData();
        if (serverHasData) {
            transfer.setText(Messages.get("settings.database.choice.overwrite"));
            useServer.setSelected(true);
            body.add(SettingsKit.check(useServer, Messages.get("settings.database.choice.useServer.hint")), "span 2");
            body.add(SettingsKit.check(transfer, Messages.get("settings.database.choice.overwrite.hint")), "span 2, gaptop 6");
        } else {
            transfer.setText(Messages.get("settings.database.choice.transfer"));
            transfer.setSelected(true);
            body.add(SettingsKit.check(transfer, Messages.get("settings.database.choice.transfer.hint")), "span 2");
            if (p.state() == TableState.SERVICIO) {
                useServer.setText(Messages.get("settings.database.choice.useEmptyServer"));
                body.add(SettingsKit.check(useServer, Messages.get("settings.database.choice.useEmptyServer.hint")), "span 2, gaptop 6");
            }
        }
        body.add(SettingsKit.wrappingNote(Messages.get("settings.database.toRemote.backupNote")), "span 2, gaptop 10, wmin 0");

        d.primary(Messages.get("settings.database.toRemote.go"), false, () -> {
            boolean doTransfer = transfer.isSelected();
            boolean overwrite = doTransfer && serverHasData;
            if (overwrite) {
                MessageModal.of(Tone.DANGER, Messages.get("settings.database.overwrite.title"),
                                Messages.get("settings.database.overwrite.message", cfg.getHost(), cfg.getDatabase()))
                        .primary(Messages.get("settings.database.overwrite.confirm"), () -> {
                            d.close();
                            runSwitchToRemote(cfg, true, true);
                        }).show(this);
            } else {
                d.close();
                runSwitchToRemote(cfg, doTransfer, false);
            }
        });
        d.show(this, null);
    }

    private void runSwitchToRemote(AppConfig.Database cfg, boolean transfer, boolean overwrite) {
        runJob("settings.database.job.toRemote", progress -> DatabaseModeSwitcher.switchToRemote(cfg, transfer, overwrite, progress));
    }

    // ------------------------------------------------------------------ uzak → yerel

    private void startReturnToLocal() {
        boolean localExists = DatabaseManager.databaseFile().exists();
        SettingsDialog d = new SettingsDialog(Messages.get("settings.database.toLocal.title"), 520);
        d.lead(Messages.get("settings.database.toLocal.lead"));

        JRadioButton download = new JRadioButton(Messages.get("settings.database.choice.download"));
        JRadioButton keepLocal = new JRadioButton(Messages.get("settings.database.choice.keepLocal"));
        ButtonGroup group = new ButtonGroup();
        group.add(download);
        group.add(keepLocal);
        download.setSelected(true);
        JPanel body = d.body();
        body.add(SettingsKit.check(download, Messages.get(localExists
                ? "settings.database.choice.download.hint" : "settings.database.choice.download.hintNoLocal")), "span 2");
        if (localExists) {
            body.add(SettingsKit.check(keepLocal, Messages.get("settings.database.choice.keepLocal.hint")), "span 2, gaptop 6");
        }

        d.primary(Messages.get("settings.database.toLocal.go"), false, () -> {
            boolean doDownload = download.isSelected() || !localExists;
            if (doDownload && localExists) {
                MessageModal.of(Tone.DANGER, Messages.get("settings.database.replaceLocal.title"),
                                Messages.get("settings.database.replaceLocal.message"))
                        .primary(Messages.get("settings.database.replaceLocal.confirm"), () -> {
                            d.close();
                            runSwitchToLocal(true);
                        }).show(this);
            } else {
                d.close();
                runSwitchToLocal(doDownload);
            }
        });
        d.show(this, null);
    }

    private void runSwitchToLocal(boolean download) {
        runJob("settings.database.job.toLocal", progress -> DatabaseModeSwitcher.switchToLocal(download, progress));
    }

    // ------------------------------------------------------------------ iş çalıştırma

    @FunctionalInterface
    private interface Job {
        void run(DatabaseTransfer.Progress progress) throws IOException;
    }

    /** İşi ilerleme penceresiyle ve EDT dışında çalıştırır; bitince yeniden başlatma uyarısını ya da hatayı gösterir. */
    private void runJob(String titleKey, Job job) {
        setBusy(true);
        TransferProgressModal modal = new TransferProgressModal(Messages.get(titleKey));
        modal.show(this);
        DatabaseTransfer.Progress progress = modal.progress();
        DbExecutor.run(() -> {
            try {
                job.run(progress);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }).whenComplete((v, ex) -> SwingUtilities.invokeLater(() -> {
            modal.close();
            setBusy(false);
            if (ex != null) {
                log.error("Veritabanı modu değiştirilemedi", ex);
                MessageModal.of(Tone.ERROR, Messages.get("dialog.error.title"),
                        Messages.get("settings.database.error.generic", messageOf(ex))).single().show(this);
            } else {
                showRestartNeeded();
            }
        }));
    }

    private void showRestartNeeded() {
        pending.setText(Messages.get("settings.database.pending"));
        pending.setVisible(true);
        switchButton.setEnabled(false);
        testButton.setEnabled(false);
        MessageModal.of(Tone.INFO, Messages.get("settings.database.restart.title"),
                        Messages.get("settings.database.restart.message"))
                .secondary(Messages.get("settings.database.restart.later"), null)
                .primary(Messages.get("settings.database.restart.now"), () -> Servicio.getInstance().shutdown())
                .show(this);
    }

    // ------------------------------------------------------------------ yardımcılar

    private void setBusy(boolean busy) {
        testButton.setEnabled(!busy);
        switchButton.setEnabled(!busy);
    }

    private void showNeutral(String text) {
        result.setIcon(new Ikon("icons/clock.svg", 14, "Label.disabledForeground"));
        result.setText(wrap(text));
    }

    private void showResult(boolean ok, String text) {
        result.setIcon(new Ikon(ok ? "icons/circle-check.svg" : "icons/circle-alert.svg", 14,
                ok ? "Servicio.successColor" : "Servicio.dangerColor"));
        result.setText(wrap(text));
    }

    /** JLabel kendi başına satır kırmaz; HTML ile sütun genişliğine sığdırılır. */
    private static String wrap(String text) {
        return "<html><div style='width:340px'>" + text.replace("&", "&amp;").replace("<", "&lt;").replace("\n", "<br>")
                + "</div></html>";
    }

    /** Kullanıcıya gösterilecek ileti: bilinen hatalar kendi (i18n) iletisiyle, diğerleri genel iletiyle. */
    private static String messageOf(Throwable ex) {
        Throwable t = ex;
        while ((t instanceof CompletionException || t instanceof UncheckedIOException) && t.getCause() != null) t = t.getCause();
        if (t instanceof ValidationException || t instanceof RemoteDatabaseException) return t.getMessage();
        return Messages.get("settings.database.error.unexpected");
    }
}
