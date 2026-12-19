package tr.cabro.servicio.application.panels.setting;

import com.formdev.flatlaf.FlatClientProperties;
import net.miginfocom.swing.MigLayout;
import raven.modal.ModalDialog;
import raven.modal.component.Modal;
import raven.modal.option.Option;
import tr.cabro.servicio.application.system.AppModal;
import tr.cabro.servicio.database.DatabaseTransfer;
import tr.cabro.servicio.i18n.Messages;

import javax.swing.*;
import java.awt.*;
import java.text.NumberFormat;

/**
 * Veritabanı aktarımının ilerleme penceresi: aşama adı, tablo adı ve satır sayısı. İş sürerken
 * kapatılamaz (Esc ve arka plan tıklaması kapalı, başlıkta kapatma düğmesi yok); iş bitince
 * {@link #close()} ile kapatılır.
 */
final class TransferProgressModal extends Modal {

    private static final int WIDTH = 440;
    private static int sequence;

    private final String modalId = "transfer-progress-" + (++sequence);
    private final JLabel phase = new JLabel(" ");
    private final JLabel table = new JLabel(" ");
    private final JProgressBar bar = new JProgressBar(0, 100);

    TransferProgressModal(String title) {
        setLayout(new MigLayout("wrap, insets 22 24 20 24, fillx, gap 0, width " + WIDTH + "!", "[grow, fill]"));
        JLabel titleLabel = new JLabel(title);
        titleLabel.putClientProperty(FlatClientProperties.STYLE, "font: bold +3");
        phase.putClientProperty(FlatClientProperties.STYLE, "font: bold");
        table.putClientProperty(FlatClientProperties.STYLE, "font: -1; foreground: $Label.disabledForeground");
        bar.setIndeterminate(true);
        bar.putClientProperty(FlatClientProperties.STYLE, "arc: 6");

        add(titleLabel, "wmin 0");
        add(phase, "gaptop 14, wmin 0");
        add(bar, "gaptop 8, h 8!");
        add(table, "gaptop 6, wmin 0");
        JLabel note = new JLabel(Messages.get("transfer.progress.note"));
        note.putClientProperty(FlatClientProperties.STYLE, "font: -1; foreground: $Label.disabledForeground");
        add(note, "gaptop 14, wmin 0");
    }

    void show(Component parent) {
        Option option = ModalDialog.createOption();
        option.setCloseOnPressedEscape(false);
        option.setBackgroundClickType(Option.BackgroundClickType.NONE);
        AppModal.showModal(parent, this, option, modalId);
    }

    void close() {
        AppModal.closeModal(modalId);
    }

    /** Aktarımın bildirimlerini pencereye yansıtır; çağrılar iş thread'inden gelir, güncelleme EDT'de yapılır. */
    DatabaseTransfer.Progress progress() {
        return new DatabaseTransfer.Progress() {
            @Override
            public void phase(DatabaseTransfer.Phase p) {
                SwingUtilities.invokeLater(() -> {
                    phase.setText(Messages.get("transfer.phase." + p.name()));
                    table.setText(" ");
                    bar.setIndeterminate(true);
                });
            }

            @Override
            public void table(String name, long done, long total) {
                SwingUtilities.invokeLater(() -> {
                    NumberFormat nf = NumberFormat.getIntegerInstance();
                    table.setText(Messages.get("transfer.progress.table", name, nf.format(done), nf.format(total)));
                    bar.setIndeterminate(false);
                    bar.setValue(total <= 0 ? 100 : (int) Math.min(100, done * 100 / total));
                });
            }
        };
    }
}
