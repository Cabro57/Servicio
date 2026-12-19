package tr.cabro.servicio.i18n;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** Veritabanı modu ekranlarının metinleri hem Türkçe hem İngilizce dosyada bulunmalı. */
class DatabaseModeMessagesTest {

    private static final String[] PREFIXES = {"settings.database.", "startup.database.", "statusbar.database.",
            "transfer.progress.", "transfer.phase.", "transfer.error."};

    private static Properties load(String name) throws Exception {
        Properties p = new Properties();
        try (InputStream in = DatabaseModeMessagesTest.class.getResourceAsStream("/i18n/" + name);
             InputStreamReader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        return p;
    }

    private static Set<String> keys(Properties p) {
        return p.stringPropertyNames().stream()
                .filter(k -> java.util.Arrays.stream(PREFIXES).anyMatch(k::startsWith))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    @Test
    void turkceVeIngilizceAnahtarlarAyni() throws Exception {
        Properties tr = load("messages.properties");
        Properties en = load("messages_en.properties");
        assertThat(keys(tr)).isNotEmpty().isEqualTo(keys(en));
    }

    @Test
    void ayniAnahtarlarAyniYerTutucularaSahip() throws Exception {
        Properties tr = load("messages.properties");
        Properties en = load("messages_en.properties");
        for (String k : keys(tr)) {
            assertThat(placeholders(en.getProperty(k))).as(k).isEqualTo(placeholders(tr.getProperty(k)));
        }
    }

    private static Set<String> placeholders(String text) {
        Set<String> found = new TreeSet<>();
        var m = java.util.regex.Pattern.compile("\\{\\d+}").matcher(text);
        while (m.find()) found.add(m.group());
        return found;
    }
}
