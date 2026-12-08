package tr.cabro.servicio.application.component;

import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.util.UIScale;

import javax.swing.*;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;

/**
 * IntelliJ'deki "genişletilebilir metin alanı": tek satırlık alanın sağında (temizle düğmesinin
 * yanında) bir genişlet düğmesi durur. Düğmeye ya da alanda Shift+Enter'a basınca alanın tam
 * üstünde, aynı genişlikte, kelime kaydırmalı çok satırlı bir düzenleyici açılır; uzun yazının
 * tamamı bir bakışta görünür ve düzenlenir.
 * <p>
 * Değer yine tek satırdır (veritabanı, PDF ve fişler değişmez): düzenleyicide Enter yeni satır
 * açmaz, düzenleyiciyi kapatıp metni alana yazar; yapıştırılan satır sonları boşluğa çevrilir.
 * Kapatma: Enter, Shift+Enter, daralt düğmesi ya da dışarı tıklamak metni uygular; Esc vazgeçer.
 * <p>
 * Kullanım: {@code Inputs.expandable(field)}.
 */
public final class ExpandableField {

    private static final int ROWS = 8;
    private static final int BUTTON_INSET = 8;
    private static final String EXPAND_ICON = "icons/maximize-2.svg";
    private static final String COLLAPSE_ICON = "icons/minimize-2.svg";

    private final JTextField field;
    private final JPopupMenu popup = new JPopupMenu();
    private final JTextArea area = FormKit.textArea(ROWS);
    private final JScrollPane scroll = FormKit.areaScroll(area);
    private final JButton collapse = iconButton(COLLAPSE_ICON, "Daralt (Shift+Enter)");
    /** Esc ile kapatıldıysa metin alana yazılmaz. */
    private boolean cancelled;

    private ExpandableField(JTextField field) {
        this.field = field;

        // Düzenleyici, odaklı çok satırlı alanın kendisi gibi görünür (10px köşe, vurgu renginde
        // çerçeve); daralt düğmesi IntelliJ'deki gibi sağ üst köşede, yazı onun altına girmez.
        area.setFont(field.getFont());
        Insets margin = area.getMargin();
        area.setMargin(new Insets(margin.top, margin.left, margin.bottom,
                margin.right + collapse.getPreferredSize().width + UIScale.scale(BUTTON_INSET)));
        collapse.addActionListener(e -> close(true));

        JPanel content = new JPanel(null) {
            @Override public boolean isOptimizedDrawingEnabled() { return false; }
            @Override public void doLayout() {
                scroll.setBounds(0, 0, getWidth(), getHeight());
                // Daralt düğmesi sağ üstte, kenardan sabit payla; dikeyde alanın ilk satırı hizasında
                // (genişlet düğmesinin durduğu yükseklik). Genişlet düğmesinin konumuna bağlanmaz:
                // alanda yazı varken temizle (x) düğmesi onu sola iter.
                Dimension b = collapse.getPreferredSize();
                int x = getWidth() - b.width - UIScale.scale(BUTTON_INSET);
                int y = Math.max(UIScale.scale(2), (field.getHeight() - b.height) / 2);
                collapse.setBounds(x, y, b.width, b.height);
            }
        };
        content.setOpaque(false);
        content.add(collapse);
        content.add(scroll);

        // Menü kabuğu (çerçeve, iç boşluk, gölge) kalkar; yalnızca alanın büyümüş hâli görünür.
        popup.setLayout(new BorderLayout());
        popup.setBorder(BorderFactory.createEmptyBorder());
        popup.putClientProperty(FlatClientProperties.POPUP_DROP_SHADOW_PAINTED, false);
        popup.add(content);

        popup.addPopupMenuListener(new PopupMenuListener() {
            @Override public void popupMenuWillBecomeVisible(PopupMenuEvent e) { }
            @Override public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {
                if (!cancelled) apply();
            }
            @Override public void popupMenuCanceled(PopupMenuEvent e) { }
        });

        InputMap im = area.getInputMap(JComponent.WHEN_FOCUSED);
        ActionMap am = area.getActionMap();
        bind(im, am, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "expandable.apply", () -> close(true));
        bind(im, am, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK), "expandable.apply", null);
        bind(im, am, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "expandable.cancel", () -> close(false));

        JButton expand = iconButton(EXPAND_ICON, "Genişlet (Shift+Enter)");
        expand.addActionListener(e -> open());
        field.putClientProperty(FlatClientProperties.TEXT_FIELD_TRAILING_COMPONENT, expand);

        bind(field.getInputMap(JComponent.WHEN_FOCUSED), field.getActionMap(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK), "expandable.open", this::open);
    }

    /** Alana genişlet düğmesini ve Shift+Enter kısayolunu ekler. */
    public static <T extends JTextField> T install(T field) {
        new ExpandableField(field);
        return field;
    }

    /**
     * Açılır menü (BasicPopupMenuUI) açıldığı anda odağın kimde olduğunu hatırlar ve kapanınca odağı
     * ona geri verir. Düzenleyici, odak başka bir alandayken düğmeyle açılırsa kapanışta odak o alana
     * atlar. Bu yüzden önce odak bu alana alınır, menü ancak alan odağı aldıktan sonra açılır;
     * böylece hangi yolla kapanırsa kapansın odak bu alana döner.
     */
    private void open() {
        if (!field.isEnabled() || !field.isShowing() || popup.isVisible()) return;
        if (field.isFocusOwner()) {
            show();
            return;
        }
        FocusAdapter showOnFocus = new FocusAdapter() {
            @Override public void focusGained(FocusEvent e) {
                field.removeFocusListener(this);
                show();
            }
        };
        field.addFocusListener(showOnFocus);
        if (!field.requestFocusInWindow()) {
            field.removeFocusListener(showOnFocus);
            show();
        }
    }

    private void show() {
        if (!field.isShowing() || popup.isVisible()) return;
        cancelled = false;
        area.setEditable(field.isEditable());
        area.setText(field.getText());
        area.setCaretPosition(Math.min(field.getCaretPosition(), area.getDocument().getLength()));

        // Alanın tam üstünde, aynı genişlikte açılır; köşelerden görünen menü zemini alanın
        // arkasındaki zeminle aynı olsun ki yuvarlak köşeler kare görünmesin.
        int height = Math.max(field.getHeight(), scroll.getPreferredSize().height);
        popup.setPopupSize(field.getWidth(), height);
        popup.setBackground(backgroundBehind(field));
        popup.show(field, 0, 0);
        SwingUtilities.invokeLater(area::requestFocusInWindow);
    }

    /** Düzenleyiciyi kapatır; odağı menü, açılmadan önce aldığı bu alana kendisi geri verir (bkz. open). */
    private void close(boolean applyText) {
        cancelled = !applyText;
        popup.setVisible(false);
    }

    private void apply() {
        if (!field.isEditable()) return;
        // Değer tek satır: satır sonu ve sekmeler boşluğa çevrilir.
        String text = area.getText().replaceAll("[\\r\\n\\t]+", " ").strip();
        if (!text.equals(field.getText())) field.setText(text);
    }

    private static Color backgroundBehind(Component c) {
        for (Component p = c.getParent(); p != null; p = p.getParent()) {
            if (p.isOpaque()) return p.getBackground();
        }
        return UIManager.getColor("Panel.background");
    }

    private static JButton iconButton(String icon, String tooltip) {
        JButton button = new JButton(Inputs.fieldIcon(icon));
        button.setToolTipText(tooltip);
        button.setFocusable(false);
        button.putClientProperty(FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON);
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return button;
    }

    /** {@code action} null ise yalnızca tuş eşlenir, eylem aynı adla önceden kaydedilmiş olmalıdır. */
    private static void bind(InputMap im, ActionMap am, KeyStroke key, String name, Runnable action) {
        im.put(key, name);
        if (action == null) return;
        am.put(name, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                action.run();
            }
        });
    }
}
