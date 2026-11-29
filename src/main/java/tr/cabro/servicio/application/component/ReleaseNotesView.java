package tr.cabro.servicio.application.component;

import tr.cabro.servicio.util.DesktopHelper;

import javax.swing.*;
import javax.swing.event.HyperlinkEvent;
import javax.swing.text.html.HTMLDocument;
import javax.swing.text.html.HTMLEditorKit;
import java.awt.*;
import java.io.StringReader;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sürüm notunu (GitHub release açıklaması, Markdown) HTML olarak gösterir: "##"/"###" başlıklar,
 * "-"/"*" maddeler, **kalın**, `kod` ve bağlantılar. Önceden notlar düz metne indirgeniyordu;
 * alt başlıklar madde gibi görünüyor, kalın yazı ve bağlantılar kayboluyordu.
 * <p>
 * Renk ve yazı tipi her oluşturmada temadan okunur; metin HTML'e kaçışlanarak çevrilir, notun
 * içindeki ham HTML çalıştırılmaz. Yalnızca http(s) bağlantıları tıklanabilir, tarayıcıda açılır.
 */
public final class ReleaseNotesView extends JEditorPane {

    private static final Pattern LINK = Pattern.compile("\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)");
    private static final Pattern BOLD = Pattern.compile("\\*\\*(.+?)\\*\\*|__(.+?)__");
    private static final Pattern CODE = Pattern.compile("`([^`]+)`");
    /** Manşetin başındaki "Servicio v2.18.0 —" öneki (tire, en/em tire ya da iki nokta ile). */
    private static final Pattern VERSION_PREFIX =
            Pattern.compile("^(?i:servicio\\s+)?v?\\d+(\\.\\d+)*(-[\\w.]+)?\\s*([—–:-]\\s*|$)");
    private static final Pattern KIND = Pattern.compile("^\\[([^\\]]+)]\\s*(.+)$");
    private static final Locale TR = Locale.forLanguageTag("tr");
    /** Bölüm türü (küçük harf) → CSS sınıfı. Renk anlam taşır: yeni yeşil, iyileştirme mavi, düzeltme turuncu, önemli kırmızı. */
    private static final Map<String, String> KINDS = Map.of(
            "yeni", "new",
            "iyileştirme", "improved",
            "düzeltme", "fixed",
            "önemli", "important");

    public ReleaseNotesView(String markdown) {
        setEditable(false);
        setOpaque(false);
        setFocusable(false);
        setBorder(BorderFactory.createEmptyBorder());
        putClientProperty(HONOR_DISPLAY_PROPERTIES, true);
        setFont(UIManager.getFont("Label.font"));
        setForeground(UIManager.getColor("Label.foreground"));

        HTMLEditorKit kit = new HTMLEditorKit();
        setEditorKit(kit);
        // Kurallar belgenin kendi stil sayfasına yazılır; kit'in paylaşılan varsayılanı değişmez.
        HTMLDocument doc = (HTMLDocument) kit.createDefaultDocument();
        doc.getStyleSheet().addRule(css());
        try {
            kit.read(new StringReader("<html><body>" + toHtml(markdown) + "</body></html>"), doc, 0);
        } catch (Exception e) {
            // Okunamayan not boş görünür; modal yine çalışır.
        }
        setDocument(doc);
        addHyperlinkListener(e -> {
            if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED && e.getURL() != null) {
                DesktopHelper.browseUrl(e.getURL().toString());
            }
        });
    }

    /**
     * HTML görünümü yüksekliği genişliğe göre hesaplar; genişlik bilinmeden en uzun satır kadar
     * yayılır. Kapsayıcının genişliği verilip yükseklik o genişlikte kırılan metinden alınır.
     */
    @Override
    public Dimension getPreferredSize() {
        // Yerleşim bir kez genişlik verdiyse o kullanılır (kapsayıcının yerleşim boşlukları dahil doğru değer);
        // ilk geçişte kapsayıcının genişliğinden tahmin edilir, setBounds sonra düzeltir.
        Container parent = getParent();
        int width = getWidth() > 0 ? getWidth()
                : parent != null ? parent.getWidth() - parent.getInsets().left - parent.getInsets().right : 0;
        // Genişlik henüz bilinmiyorsa en uzun satır kadar yayılıp modalı genişletmesin.
        if (width <= 0) return new Dimension(1, super.getPreferredSize().height);
        setSize(width, Short.MAX_VALUE);
        return new Dimension(width, super.getPreferredSize().height);
    }

    /** Genişlik değişince yükseklik yeni genişlikte yeniden hesaplansın (ilk yerleşim, pencere boyu). */
    @Override
    public void setBounds(int x, int y, int width, int height) {
        int old = getWidth();
        super.setBounds(x, y, width, height);
        if (width != old) SwingUtilities.invokeLater(this::revalidate);
    }

    // ------------------------------------------------------------------ Markdown -> HTML

    /**
     * Şablon (bkz. {@code docs/SURUM_NOTU_SABLONU.md}):
     * <ul>
     *   <li>{@code ## Servicio v2.18.0 — Başlık}: sürüm öneki atılır (modal başlığı sürümü zaten
     *       söylüyor), kalan kısım notun manşeti olur.</li>
     *   <li>Manşetten sonraki ilk paragraf giriş paragrafıdır: tam renkte, diğer paragraflardan belirgin.</li>
     *   <li>{@code ### [Yeni] Bölüm}: köşeli parantezdeki tür ({@link #KINDS}) bölüm adının önünde
     *       renkli küçük etiket olur; GitHub'da düz metin olarak okunur.</li>
     *   <li>{@code > Not}: ardışık alıntı satırları soluk zeminli tek bir not kutusu olur.</li>
     * </ul>
     */
    static String toHtml(String markdown) {
        StringBuilder out = new StringBuilder();
        if (markdown == null) return "";
        boolean inList = false;
        boolean inNote = false;
        boolean first = true;
        boolean ledeOpen = false; // manşetten sonra, ilk paragraf henüz gelmedi
        // Dosyadan kopyalanan notun başındaki BOM, ilk satırın başlık olarak tanınmasını engellemesin.
        for (String raw : markdown.replace(String.valueOf((char) 0xFEFF), "").split("\\r?\\n")) {
            String line = raw.strip();
            boolean item = line.startsWith("- ") || line.startsWith("* ");
            boolean note = line.startsWith(">");
            if (!item && inList) {
                out.append("</ul>");
                inList = false;
            }
            if (!note && inNote) {
                out.append("</div>");
                inNote = false;
            }
            if (line.isEmpty()) continue;
            // Swing HTML çok sınıflı class="a b" eşleştirmez; ilk öğe "0" ekli ayrı sınıf alır (üst boşluk yok).
            String firstClass = first ? "0" : "";
            if (item) {
                if (!inList) {
                    out.append("<ul>");
                    inList = true;
                }
                out.append("<li>").append(inline(line.substring(2).strip())).append("</li>");
                ledeOpen = false;
            } else if (note) {
                if (!inNote) {
                    out.append("<div class=\"note").append(firstClass).append("\">");
                    inNote = true;
                } else {
                    out.append("<br>");
                }
                out.append(inline(line.substring(1).strip()));
                ledeOpen = false;
            } else if (line.startsWith("#")) {
                int level = 0;
                while (level < line.length() && line.charAt(level) == '#') level++;
                String text = line.substring(level).strip();
                if (level <= 2) {
                    String headline = VERSION_PREFIX.matcher(text).replaceFirst("").strip();
                    if (headline.isEmpty()) continue; // yalnızca sürüm yazıyorsa manşet yok
                    out.append("<h2 class=\"headline").append(firstClass).append("\">")
                            .append(inline(headline)).append("</h2>");
                    ledeOpen = true;
                } else {
                    out.append("<h3 class=\"section").append(firstClass).append("\">")
                            .append(sectionHeading(text)).append("</h3>");
                    ledeOpen = false;
                }
            } else {
                out.append("<p class=\"").append(ledeOpen ? "lede" : "body").append(firstClass).append("\">")
                        .append(inline(line)).append("</p>");
                ledeOpen = false;
            }
            first = false;
        }
        if (inList) out.append("</ul>");
        if (inNote) out.append("</div>");
        return out.toString();
    }

    /** "[Yeni] IMEI'den Marka ve Model" → renkli tür etiketi + bölüm adı. Bilinmeyen tür düz başlık kalır. */
    private static String sectionHeading(String text) {
        Matcher m = KIND.matcher(text);
        if (m.matches()) {
            String kind = KINDS.get(m.group(1).toLowerCase(TR));
            if (kind != null) {
                return "<span class=\"tag-" + kind + "\">" + m.group(1).toUpperCase(TR) + "</span>"
                        + "&nbsp;&nbsp;" + inline(m.group(2).strip());
            }
        }
        return inline(text);
    }

    private static String inline(String text) {
        String s = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        s = replace(CODE.matcher(s), m -> "<code>" + m.group(1) + "</code>");
        s = replace(LINK.matcher(s), m -> "<a href=\"" + m.group(2) + "\">" + m.group(1) + "</a>");
        s = replace(BOLD.matcher(s), m -> "<b>" + (m.group(1) != null ? m.group(1) : m.group(2)) + "</b>");
        return s;
    }

    private static String replace(Matcher m, java.util.function.Function<Matcher, String> f) {
        StringBuilder sb = new StringBuilder();
        while (m.find()) m.appendReplacement(sb, Matcher.quoteReplacement(f.apply(m)));
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * Tema renkleriyle stil. Hiyerarşi üç adım: manşet (büyük, kalın), giriş paragrafı (tam renk),
     * bölüm başlığı (kalın, önünde renkli tür etiketi); maddeler ve diğer paragraflar onların altında.
     * Başlığın üstündeki boşluk altındakinden geniştir, bölümler çizgiyle değil boşlukla ayrılır.
     * Renk yalnızca tür etiketinde ve bağlantıda; geri kalan her şey ön plan ya da soluk ön plan.
     */
    private static String css() {
        Font base = UIManager.getFont("Label.font");
        int size = base != null ? base.getSize() : 13;
        String fg = hex(UIManager.getColor("Label.foreground"));
        String muted = hex(UIManager.getColor("Label.disabledForeground"));
        String link = hex(UIManager.getColor("Component.linkColor"));
        String tint = hex(UIManager.getColor("Servicio.rowHoverBackground"));
        String tag = "; font-size: " + (size - 2) + "pt; font-weight: bold";
        // li sağ boşluğu: Swing'in liste görünümü madde girintisini satır genişliğinden tam düşmüyor,
        // uzun maddenin ilk satırı ~10px taşıp kesiliyordu.
        return "body { margin: 0; color: " + fg + "; }"
                + " h2.headline { font-size: " + (size + 3) + "pt; font-weight: bold; margin: 18px 0 6px 0; }"
                + " h2.headline0 { font-size: " + (size + 3) + "pt; font-weight: bold; margin: 0 0 6px 0; }"
                + " p.lede, p.lede0 { color: " + fg + "; margin: 0 0 4px 0; }"
                + " h3.section { font-size: " + size + "pt; font-weight: bold; margin: 14px 0 5px 0; }"
                + " h3.section0 { font-size: " + size + "pt; font-weight: bold; margin: 0 0 5px 0; }"
                + " span.tag-new { color: " + hex(UIManager.getColor("Servicio.successColor")) + tag + "; }"
                + " span.tag-improved { color: " + hex(UIManager.getColor("Servicio.infoColor")) + tag + "; }"
                + " span.tag-fixed { color: " + hex(UIManager.getColor("Servicio.warningColor")) + tag + "; }"
                + " span.tag-important { color: " + hex(UIManager.getColor("Servicio.dangerColor")) + tag + "; }"
                + " p.body, p.body0 { margin: 0 0 6px 0; color: " + muted + "; }"
                + " ul { margin: 0 0 2px 18px; }"
                + " li { margin: 0 12px 5px 0; }"
                // Not kutusu tam renk: soluk zemin üstünde soluk yazı açık temada okunmuyordu.
                + " div.note { background-color: " + tint + "; color: " + fg + "; padding: 8px 10px; margin: 14px 0 2px 0; }"
                + " div.note0 { background-color: " + tint + "; color: " + fg + "; padding: 8px 10px; margin: 0 0 2px 0; }"
                + " b { font-weight: bold; color: " + fg + "; }"
                + " code { font-family: monospace; background: " + tint + "; }"
                + " a { color: " + link + "; }";
    }

    private static String hex(Color c) {
        if (c == null) return "#808080";
        return String.format("#%02x%02x%02x", c.getRed(), c.getGreen(), c.getBlue());
    }
}
