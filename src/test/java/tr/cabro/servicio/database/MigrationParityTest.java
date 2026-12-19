package tr.cabro.servicio.database;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** İki lehçenin migration klasörlerinin sürüm numaraları hep aynı kalmalı (spec §4.2, §11). */
class MigrationParityTest {

    private static final Pattern FILE = Pattern.compile("V(\\d+)__.+\\.sql");

    private static int highest(String dir) throws URISyntaxException {
        File folder = new File(MigrationParityTest.class.getClassLoader().getResource(dir).toURI());
        return Arrays.stream(folder.list())
                .map(FILE::matcher).filter(Matcher::matches)
                .mapToInt(m -> Integer.parseInt(m.group(1))).max().orElseThrow();
    }

    @Test
    void enYuksekSurumlerEsit() throws Exception {
        assertThat(highest(SqlDialect.POSTGRESQL.migrationDir())).isEqualTo(highest(SqlDialect.SQLITE.migrationDir()));
    }

    @Test
    void postgresKlasorundekiHerSurumSqliteTarafindaVar() throws Exception {
        File pg = new File(getClass().getClassLoader().getResource(SqlDialect.POSTGRESQL.migrationDir()).toURI());
        File sqlite = new File(getClass().getClassLoader().getResource(SqlDialect.SQLITE.migrationDir()).toURI());
        for (String f : pg.list()) {
            Matcher m = FILE.matcher(f);
            assertThat(m.matches()).as(f).isTrue();
            String prefix = "V" + m.group(1) + "__";
            assertThat(Arrays.stream(sqlite.list()).anyMatch(x -> x.startsWith(prefix))).as(prefix).isTrue();
        }
    }
}
