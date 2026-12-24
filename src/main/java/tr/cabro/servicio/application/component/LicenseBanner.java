package tr.cabro.servicio.application.component;

import com.formdev.flatlaf.FlatClientProperties;
import net.miginfocom.swing.MigLayout;
import tr.cabro.servicio.application.component.detail.DetailKit;
import tr.cabro.servicio.application.system.FormManager;
import tr.cabro.servicio.application.utils.Ikon;
import tr.cabro.servicio.license.LicenseManager;

import javax.swing.*;

/**
 * Ana ekranın üstündeki lisans şeridi. Yalnızca yapılacak bir şey varken görünür (süre bitiyor, ek süre,
 * salt okunur); lisans düzelince kendiliğinden kaybolur.
 */
public class LicenseBanner extends JPanel {

    private static final int REFRESH_MS = 60_000;

    private final LicenseManager license;
    private final JLabel title = new JLabel();
    private final JLabel detail = new JLabel();
    private final Runnable listener = this::render;
    // Gün dönümünde durum belge değişmeden de ilerler
    private final Timer timer = new Timer(REFRESH_MS, e -> render());

    public LicenseBanner(LicenseManager license) {
        this.license = license;
        setLayout(new MigLayout("insets 6 14 6 8, fillx, gapx 12", "[][grow, fill][]", "[center]"));
        title.setIconTextGap(8);
        detail.setMinimumSize(new java.awt.Dimension(0, 0));
        add(title);
        add(detail, "wmin 0");
        add(DetailKit.secondaryButton("Lisans", null, () -> FormManager.showSettings("Sistem/Lisans")));
        render();
    }

    private void render() {
        LicenseText text = LicenseText.of(license.status());
        setVisible(text.notice());
        title.setText(text.title());
        title.setIcon(new Ikon(text.icon(), 16, text.color()));
        title.putClientProperty(FlatClientProperties.STYLE, "font: bold; foreground: $" + text.color());
        detail.setText(text.detail());
        detail.setToolTipText(text.detail());
        putClientProperty(FlatClientProperties.STYLE, "background: mix($" + text.color() + ",$Panel.background,10%)");
    }

    @Override
    public void addNotify() {
        super.addNotify();
        license.addListener(listener);
        timer.start();
        render();
    }

    @Override
    public void removeNotify() {
        timer.stop();
        license.removeListener(listener);
        super.removeNotify();
    }
}
