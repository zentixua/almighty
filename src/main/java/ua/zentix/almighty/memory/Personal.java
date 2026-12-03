package ua.zentix.almighty.memory;

import com.google.gson.JsonObject;
import ua.zentix.almighty.policy.Confirmations;
import ua.zentix.almighty.policy.DenyList;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Whether an act the GM did for a player is personal (an item, an effect, their own teleport): the memory's action log
 * shows it to that player alone ({@code GmServer.remember}). A privacy label, never a decision: rights are decided by
 * effect ({@code GmServer.decide}). It moved here from the requester questions E1.5 deleted, and is a text-level
 * check, a known exception due to move onto the effect reader's targets (AGENTS.md "Parse, do not pattern-match").
 */
public final class Personal {
    /** Commands that act on their targets alone: personal when every target is the requester. */
    static final Set<String> SELF_ONLY = Set.of("tp", "teleport", "give", "effect", "clear", "gamemode", "xp", "experience",
            "enchant", "kill", "spawnpoint", "title", "ride", "attribute", "item", "advancement", "recipe");
    private static final Pattern WORD = Pattern.compile("\\S+");
    /** Names are told from keywords by the server ({@link #players}); without one any name counts as another player. */
    private static volatile java.util.function.Predicate<String> players = w -> true;

    private Personal() {
    }

    public static void players(java.util.function.Predicate<String> isPlayerName) {
        players = isPlayerName;
    }

    /** Whether a command call acts only on its requester: every command is {@link #SELF_ONLY} and aimed only at them. */
    public static boolean personal(String method, JsonObject p, String requesterName, UUID requester) {
        if (!method.equals("command") && !method.equals("function")) return false;
        List<String> commands = Confirmations.commands(method, p);
        if (commands.isEmpty()) return false;
        for (String c : commands) {
            boolean acts = false;
            for (String seg : DenyList.segments(c)) {
                String root = root(seg);
                if (root.equals("execute") || root.equals("return")) continue;
                if (!SELF_ONLY.contains(root)) return false;
                acts = true;
            }
            if (!acts || !onlySelf(c, requesterName, requester)) return false;
        }
        return true;
    }

    private static String root(String seg) {
        String r = seg.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        int colon = r.indexOf(':');
        return colon >= 0 ? r.substring(colon + 1) : r;
    }

    /** Every target in the command is the requester: no selector but {@code @s}, no other name or UUID, no {@code execute on}. */
    static boolean onlySelf(String c, String requesterName, UUID requester) {
        String text = c.strip().replaceFirst("^[/$]+", "");
        // A quoted name targets a player just as well ("kill \"Friend\""): any quoted word that is not the requester.
        var quoted = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"|'((?:[^'\\\\]|\\\\.)*)'").matcher(text);
        while (quoted.find()) {
            String q = quoted.group(1) != null ? quoted.group(1) : quoted.group(2);
            if (q.matches("[.*]?[A-Za-z0-9_]{1,16}") && !ua.zentix.almighty.policy.Nodes.isSelf(requester, requesterName, q) && players.test(q)) return false;
        }
        var m = WORD.matcher(text);
        String prev = "";
        while (m.find()) {
            // Quotes taken off: the game reads a quoted name or UUID as the same target.
            String w = m.group().replaceAll("^[\"']+|[\"',]+$", "");
            if (w.startsWith("@") && !w.equals("@s") && !w.startsWith("@s[")) return false;
            if (prev.equalsIgnoreCase("on")) return false;
            // UUIDs as the game reads them: groups may drop leading zeros (0-0-0-0-1).
            if (w.matches("[0-9a-fA-F]+(-[0-9a-fA-F]+){4}")) {
                UUID id;
                try {
                    id = UUID.fromString(w);
                } catch (IllegalArgumentException e) {
                    return false;
                }
                if (!id.equals(requester)) return false;
            }
            // Names: offline and Floodgate names can be 1 or 2 characters, Floodgate ones start with a dot or star.
            String name = w.startsWith(".") || w.startsWith("*") ? w.substring(1) : w;
            if (name.matches("[A-Za-z0-9_]{1,16}") && !ua.zentix.almighty.policy.Nodes.isSelf(requester, requesterName, w) && players.test(w)) return false;
            prev = w;
        }
        return true;
    }
}
