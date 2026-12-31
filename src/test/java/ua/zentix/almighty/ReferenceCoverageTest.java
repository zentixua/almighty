package ua.zentix.almighty;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.platform.Setting;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.policy.rights.MethodDefaults;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The reference pages name what the mod has, in English and Russian (docs-style.md, "One fact, one page"): every
 * setting of config/almighty-common.toml and the client's file has its row with its default
 * (docs/reference/configuration.md), every permission node its row with its default role (permission-nodes.md), every
 * key the policy.toml parser accepts its row (policy.md), and no row names what the mod does not have. The commands
 * are checked against the server's own command tree in {@code GmReferenceGameTests}. Whether the prose is true is the
 * review's.
 */
class ReferenceCoverageTest {
    private static final Pattern CODE = Pattern.compile("`([^`]*)`");
    private static final Pattern CELL = Pattern.compile("(?<!\\\\)\\|");
    private static final Map<Role, String> RUSSIAN_ROLES = Map.of(Role.GUEST, "гость", Role.MEMBER, "участник",
            Role.BUILDER, "строитель", Role.ADMIN, "админ", Role.OWNER, "владелец");

    private static Path root() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            if (Files.isRegularFile(dir.resolve("docs/reference/configuration.md"))) return dir;
        }
        throw new AssertionError("no docs/reference/ above " + Path.of("").toAbsolutePath());
    }

    /** Both twins of a reference page. */
    private static List<Path> pages(String name) {
        Path root = root();
        return List.of(root.resolve("docs/reference/" + name), root.resolve("docs/ru/reference/" + name));
    }

    /** A table row's cells (first two are enough here), with its H2 section. */
    private record Row(String section, int sectionIndex, String first, String second, String rest) {}

    private static List<Row> rows(Path page) throws IOException {
        List<Row> out = new ArrayList<>();
        String section = "";
        int index = -1;
        boolean fence = false;
        for (String line : Files.readAllLines(page)) {
            if (line.startsWith("```")) fence = !fence;
            if (fence) continue;
            if (line.startsWith("## ")) {
                section = line.substring(3);
                index++;
                continue;
            }
            if (!line.startsWith("|") || line.startsWith("|---")) continue;
            String[] cells = CELL.split(line.substring(1));
            if (cells.length < 2) continue;
            String first = cells[0].strip();
            if (!first.startsWith("`")) continue; // the header row
            out.add(new Row(section, index, first, cells[1].strip(), cells.length > 2 ? cells[2] : ""));
        }
        return out;
    }

    private static List<String> code(String cell) {
        List<String> out = new ArrayList<>();
        Matcher m = CODE.matcher(cell);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    /** Every method with a row on docs/develop/methods.md, and in it each parameter it takes ({@code dimension} stands above the tables). */
    @Test
    void everyParameterOfAMethodIsDocumented() throws IOException {
        Map<String, List<String>> told = new LinkedHashMap<>();
        for (Row r : rows(root().resolve("docs/develop/methods.md"))) {
            List<String> words = new ArrayList<>();
            for (String c : code(r.second())) words.addAll(List.of(c.split("[^a-z0-9_]+")));
            for (String m : code(r.first())) told.put(m, words);
        }
        List<String> errors = new ArrayList<>();
        for (String m : ua.zentix.almighty.policy.Methods.names()) {
            if (m.startsWith("host.")) continue;
            if (!told.containsKey(m)) errors.add("no row for " + m);
            else for (String p : ua.zentix.almighty.policy.Methods.takes(m)) {
                if (!p.equals("dimension") && !told.get(m).contains(p) && !(m.equals("mind.set") && told.get("mind.open").contains(p))) errors.add(m + ": " + p);
            }
        }
        assertEquals(List.of(), errors);
    }

    /** Whether a default as the page writes it is the setting's own. */
    private static boolean sameDefault(Setting<?> s, String written) {
        Object v = s.fallback();
        return switch (s.kind()) {
            case BOOLEAN -> written.equals(String.valueOf(v));
            case INT, DOUBLE -> {
                try {
                    yield new BigDecimal(written).compareTo(new BigDecimal(String.valueOf(v))) == 0;
                } catch (NumberFormatException e) {
                    yield false;
                }
            }
            case STRING -> written.equals("\"" + v + "\"");
            case STRING_LIST -> written.equals(((List<?>) v).isEmpty() ? "[]" : String.valueOf(v));
        };
    }

    /** Every setting in its section's table, with its default, and nothing else there. */
    private static void settingsCovered(Path page, String section, List<Setting<?>> settings, List<String> errors) throws IOException {
        Map<String, String> documented = new LinkedHashMap<>();
        for (Row r : rows(page)) {
            if (!r.section().contains(section)) continue;
            List<String> keys = code(r.first()), defaults = code(r.second());
            if (keys.size() != defaults.size()) {
                errors.add(page + ": " + keys + " gives " + defaults.size() + " defaults");
                continue;
            }
            for (int i = 0; i < keys.size(); i++) documented.put(keys.get(i), defaults.get(i));
        }
        Set<String> known = new TreeSet<>();
        for (Setting<?> s : settings) {
            String key = s.section() + "." + s.key();
            known.add(key);
            String written = documented.get(key);
            if (written == null) errors.add(page + ": no row for " + key);
            else if (!sameDefault(s, written)) errors.add(page + ": " + key + " default is " + s.fallback() + ", the page says " + written);
        }
        for (String key : documented.keySet()) if (!known.contains(key)) errors.add(page + ": a row for " + key + ", which is no setting");
    }

    @Test
    void everySettingHasItsRowAndDefault() throws IOException {
        List<Setting<?>> server = new ArrayList<>(GmConfig.ALL);
        server.addAll(ua.zentix.almighty.voice.VoiceConfig.ALL);
        List<String> errors = new ArrayList<>();
        for (Path page : pages("configuration.md")) {
            settingsCovered(page, "config/almighty-common.toml", server, errors);
            settingsCovered(page, "config/almighty-client.toml", ua.zentix.almighty.client.ClientConfig.ALL, errors);
        }
        assertEquals(List.of(), errors);
    }

    @Test
    void everyNodeHasItsRowAndDefaultRole() throws IOException {
        List<String> errors = new ArrayList<>();
        for (Path page : pages("permission-nodes.md")) {
            boolean russian = page.toString().replace('\\', '/').contains("/docs/ru/");
            Map<String, String> documented = new LinkedHashMap<>();
            for (Row r : rows(page)) for (String n : code(r.first())) if (n.startsWith("almighty.")) documented.put(n, r.second());
            Set<String> known = new TreeSet<>();
            for (Node n : Node.values()) {
                String node = "almighty." + n.id();
                known.add(node);
                Role role = MethodDefaults.builtIn(n);
                String expected = russian ? RUSSIAN_ROLES.get(role) : role.name().toLowerCase(Locale.ROOT);
                String written = documented.get(node);
                if (written == null) errors.add(page + ": no row for " + node);
                else if (!written.equals(expected)) errors.add(page + ": " + node + " is " + expected + " by default, the page says " + written);
            }
            for (String node : documented.keySet()) if (!known.contains(node)) errors.add(page + ": a row for " + node + ", which is no node");
        }
        assertEquals(List.of(), errors);
    }

    /** A row's key as the parser reads it: {@code [agents.<name>.grant]} is the agent's {@code grant}. */
    private static String key(String written, String table) {
        if (!written.startsWith("[")) return written;
        String inner = written.substring(1, written.length() - 1);
        String prefix = table + ".<name>.";
        return inner.startsWith(prefix) ? inner.substring(prefix.length()).split("\\.")[0] : inner;
    }

    @Test
    void everyPolicyKeyHasItsRow() throws IOException {
        Map<String, Set<String>> tables = new LinkedHashMap<>();
        tables.put("[agents.", Policy.AGENT_KEYS);
        tables.put("[zones.", Policy.ZONE_KEYS);
        tables.put("[quotas]", ua.zentix.almighty.policy.PolicyNumbers.keys(ua.zentix.almighty.policy.PolicyNumbers.QUOTAS));
        tables.put("[safety]", Policy.SAFETY_KEYS);
        tables.put("[defaults]", ua.zentix.almighty.policy.PolicyNumbers.keys(ua.zentix.almighty.policy.PolicyNumbers.DEFAULTS));
        List<String> errors = new ArrayList<>();
        for (Path page : pages("policy.md")) {
            List<Row> rows = rows(page);
            Map<String, Set<String>> documented = new LinkedHashMap<>();
            Set<String> sections = new TreeSet<>();
            for (Row r : rows) {
                // The first section is the top-level keys (its heading is in the page's language); the others name their table.
                String table = r.sectionIndex() == 0 ? "top" : tables.keySet().stream().filter(r.section()::contains).findFirst().orElse(null);
                if (table == null) continue;
                String name = table.replaceAll("[\\[\\].]", "");
                for (String k : code(r.first())) documented.computeIfAbsent(table, t -> new TreeSet<>()).add(key(k, name));
                if (r.first().contains(".minds.")) {
                    Set<String> mind = new TreeSet<>(code(r.rest()));
                    for (String k : Policy.MIND_KEYS) if (!mind.contains(k)) errors.add(page + ": the minds row does not name " + k);
                }
            }
            for (Row r : rows) for (String t : tables.keySet()) if (r.section().contains(t)) sections.add(t.replaceAll("[\\[\\].]", ""));
            Set<String> top = documented.getOrDefault("top", Set.of());
            for (String k : Policy.TOP_KEYS) if (!top.contains(k) && !sections.contains(k)) errors.add(page + ": no row or section for " + k);
            for (String k : top) if (!Policy.TOP_KEYS.contains(k)) errors.add(page + ": a top-level row for " + k + ", which the parser refuses");
            for (Map.Entry<String, Set<String>> t : tables.entrySet()) {
                Set<String> rowsOf = documented.getOrDefault(t.getKey(), Set.of());
                for (String k : t.getValue()) if (!rowsOf.contains(k)) errors.add(page + ": no row for " + t.getKey() + " " + k);
                for (String k : rowsOf) if (!t.getValue().contains(k)) errors.add(page + ": a row for " + t.getKey() + " " + k + ", which the parser refuses");
            }
        }
        assertTrue(errors.isEmpty(), String.join("\n", errors));
    }
}
