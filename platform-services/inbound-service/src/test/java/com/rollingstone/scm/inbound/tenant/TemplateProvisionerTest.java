package com.rollingstone.scm.inbound.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * The template copy is plain SQL, so Hibernate's schema validation never sees it: a column that does not exist only
 * fails when a new tenant is activated. This test reads the Flyway migrations and checks every column the provisioner
 * names, in its INSERT list and its SELECT from the template rows.
 */
class TemplateProvisionerTest {

    private static final Pattern TABLE = Pattern.compile("CREATE TABLE `?(\\w+)`? \\((.*?)\\n\\) ENGINE", Pattern.DOTALL);
    private static final Pattern COLUMN = Pattern.compile("^\\s+`?(\\w+)`?\\s+[A-Z]", Pattern.MULTILINE);
    private static final Pattern ADDED = Pattern.compile("ALTER TABLE `?(\\w+)`?\\s+ADD COLUMN `?(\\w+)`?");
    private static final Pattern INSERT = Pattern.compile("INSERT INTO `?(\\w+)`?\\s*\\(([^)]*)\\)");
    private static final Pattern SOURCE = Pattern.compile("\\bs\\.(\\w+)");

    @Test
    void everyColumnTheTemplateCopyNamesExists() throws IOException {
        Map<String, Set<String>> columns = schema(Path.of("src/main/resources/db/migration"));
        assertThat(TemplateProvisioner.STATEMENTS).isNotEmpty();
        for (Map.Entry<String, String> s : TemplateProvisioner.STATEMENTS.entrySet()) {
            Matcher insert = INSERT.matcher(s.getValue());
            assertThat(insert.find()).as(s.getKey() + ": an INSERT INTO ... (columns)").isTrue();
            String table = insert.group(1);
            assertThat(columns).as("table " + table).containsKey(table);
            List<String> named = Arrays.stream(insert.group(2).split(",")).map(c -> c.replace("`", "").trim()).toList();
            assertThat(columns.get(table)).as("columns inserted into " + table).containsAll(named);
            Matcher source = SOURCE.matcher(s.getValue());
            while (source.find()) {
                assertThat(columns.get(table)).as("template column s." + source.group(1)).contains(source.group(1));
            }
        }
    }

    @Test
    void theInboundOrderTypeCopyCarriesItsOwnSettings() {
        String sql = TemplateProvisioner.STATEMENTS.get("inbound_order_type");
        assertThat(sql).contains("s.requires_asn", "s.putaway_required").doesNotContain("over_receipt", "approval");
    }

    private static Map<String, Set<String>> schema(Path dir) throws IOException {
        StringBuilder ddl = new StringBuilder();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".sql")).sorted().toList()) {
                ddl.append(Files.readString(f)).append('\n');
            }
        }
        Map<String, Set<String>> columns = new HashMap<>();
        Matcher t = TABLE.matcher(ddl);
        while (t.find()) {
            Set<String> names = new HashSet<>();
            Matcher c = COLUMN.matcher(t.group(2));
            while (c.find()) {
                names.add(c.group(1));
            }
            columns.put(t.group(1), names);
        }
        Matcher a = ADDED.matcher(ddl);
        while (a.find()) {
            columns.computeIfAbsent(a.group(1), k -> new HashSet<>()).add(a.group(2));
        }
        return columns;
    }
}
