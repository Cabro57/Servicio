package tr.cabro.servicio.documents.print;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.common.PDRectangle;

import java.awt.print.PrinterException;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Linux'ta PDF'i CUPS'un {@code lp} komutuyla doğrudan yazıcı kuyruğuna verir.
 * <p>
 * Java'nın Linux yazdırma yolu sayfayı kendi PostScript'ine çevirip IPP ile gönderir; bu yol
 * CUPS 2.4+, sürücüsüz (IPP Everywhere) ve termal kuyruklarda hata verebiliyor. PDF görüntüleyiciler
 * PDF'i CUPS'a olduğu gibi verir, CUPS da kendi filtreleriyle yazıcının diline çevirir — burada da
 * aynısı yapılır. Kağıt boyu PDF'in ilk sayfasından alınır ve ölçekleme kapatılır; böylece termal
 * fiş içerik boyunda, A4 belge A4 olarak gerçek boyutta basılır.
 */
final class CupsPrinter {

    private static final long TIMEOUT_SECONDS = 30;
    private static final double PT_TO_MM = 25.4 / 72.0;

    /** {@code lp} komutunun tam yolu; bulunamadıysa boş dize. İlk kullanımda bir kez aranır. */
    private static volatile String lpPath;

    private CupsPrinter() {
    }

    /** {@code lp} komutu kurulu mu (cups-client paketi). */
    static boolean isAvailable() {
        return !lp().isEmpty();
    }

    private static String lp() {
        String cached = lpPath;
        if (cached == null) {
            cached = findOnPath("lp");
            lpPath = cached;
        }
        return cached;
    }

    /**
     * PDF'i verilen CUPS kuyruğuna gönderir. Her kopya ayrı iştir; termal yazıcıda her fiş ayrı kesilir.
     *
     * @param printer CUPS kuyruk adı (Java {@code PrintService} adıyla aynı)
     */
    static void print(File pdf, String printer, String jobName, int copies) throws IOException, PrinterException {
        String media = mediaOf(pdf);
        for (int i = 0; i < Math.max(1, copies); i++) {
            run(command(pdf, printer, jobName, media));
        }
    }

    private static List<String> command(File pdf, String printer, String jobName, String media) {
        List<String> cmd = new ArrayList<>();
        cmd.add(lp());
        if (printer != null && !printer.isBlank()) {
            cmd.add("-d");
            cmd.add(printer);
        }
        if (jobName != null && !jobName.isBlank()) {
            cmd.add("-t");
            cmd.add(jobName);
        }
        if (media != null) {
            cmd.add("-o");
            cmd.add("media=" + media);
        }
        // Eski (fit-to-page) ve yeni (print-scaling) cups-filters için ölçeklemeyi kapat.
        cmd.add("-o");
        cmd.add("print-scaling=none");
        cmd.add("-o");
        cmd.add("nofit-to-page");
        cmd.add("--");
        cmd.add(pdf.getAbsolutePath());
        return cmd;
    }

    private static void run(List<String> cmd) throws IOException, PrinterException {
        Process process = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        try {
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new PrinterException("Yazıcı kuyruğu " + TIMEOUT_SECONDS + " sn içinde yanıt vermedi (lp).");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new PrinterException("Yazdırma kesildi.");
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        if (process.exitValue() != 0) {
            throw new PrinterException(output.isEmpty() ? "lp çıkış kodu " + process.exitValue() : output);
        }
    }

    /** İlk sayfanın boyu: A4'e çok yakınsa {@code A4}, değilse {@code Custom.GxYmm}; okunamazsa {@code null}. */
    private static String mediaOf(File pdf) {
        try (PDDocument document = Loader.loadPDF(pdf)) {
            if (document.getNumberOfPages() == 0) return null;
            PDRectangle box = document.getPage(0).getMediaBox();
            double w = box.getWidth() * PT_TO_MM;
            double h = box.getHeight() * PT_TO_MM;
            if (Math.abs(w - 210) < 1 && Math.abs(h - 297) < 1) return "A4";
            return String.format(Locale.ROOT, "Custom.%.1fx%.1fmm", w, h);
        } catch (IOException ex) {
            return null;
        }
    }

    private static String findOnPath(String name) {
        String path = System.getenv("PATH");
        List<String> dirs = new ArrayList<>(List.of("/usr/bin", "/bin", "/usr/local/bin"));
        if (path != null) dirs.addAll(0, List.of(path.split(File.pathSeparator)));
        for (String dir : dirs) {
            if (dir.isEmpty()) continue;
            File file = new File(dir, name);
            if (file.isFile() && file.canExecute()) return file.getAbsolutePath();
        }
        return "";
    }
}
