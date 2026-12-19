package tr.cabro.servicio.application;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tr.cabro.servicio.application.panels.setting.SettingsConnectionPanel;
import tr.cabro.servicio.settings.AppSettings;

import javax.swing.*;
import java.awt.*;
import java.io.File;

import static org.assertj.core.api.Assertions.assertThat;

/** Ayarlar &gt; Veritabanı sayfası pencere açmadan kurulabilmeli (metin anahtarları, ikonlar, yerleşim). */
class SettingsConnectionPanelTest {

    @TempDir
    File dir;

    @Test
    void sayfaYerelModdaKurulur() throws Exception {
        System.setProperty("java.awt.headless", "true");
        AppSettings.init(dir);
        SwingUtilities.invokeAndWait(() -> {
            SettingsConnectionPanel panel = new SettingsConnectionPanel();
            panel.setSize(900, 700);
            panel.doLayout();
            assertThat(panel.getComponentCount()).isPositive();
            assertThat(texts(panel)).noneMatch(t -> t.startsWith("!") && t.endsWith("!"));
        });
    }

    private static java.util.List<String> texts(Container c) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (Component child : c.getComponents()) {
            if (child instanceof JLabel l && l.getText() != null) out.add(l.getText());
            if (child instanceof AbstractButton b && b.getText() != null) out.add(b.getText());
            if (child instanceof javax.swing.text.JTextComponent t && t.getText() != null) out.add(t.getText());
            if (child instanceof Container cc) out.addAll(texts(cc));
        }
        return out;
    }
}
