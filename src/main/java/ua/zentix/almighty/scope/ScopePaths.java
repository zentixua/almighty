package ua.zentix.almighty.scope;

import ua.zentix.almighty.bridge.RpcException;

import java.util.regex.Pattern;

/**
 * Scope paths: a root per principal ({@code mind:<name>}, {@code agent:<name>}), children below it by name
 * ({@code mind:companion-Alex/war/battle}). Plain tokens, so a regex reads them (AGENTS.md: a regex is for names).
 */
public final class ScopePaths {
    private ScopePaths() {}

    /** One name below a root: letters, digits, {@code _} and {@code -}, as rule and agent names are. */
    static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_-]{1,32}");
    /** A root: the principal's kind and name ({@code Caller.principal()}). */
    static final Pattern ROOT = Pattern.compile("(mind|agent):[A-Za-z0-9_.-]{1,64}");
    /** How deep a tree goes below its root ("war/battle/wave2" is 3). */
    static final int MAX_DEPTH = 6;

    /** The root of {@code path}: everything before the first {@code /}. */
    public static String root(String path) {
        int slash = path.indexOf('/');
        return slash < 0 ? path : path.substring(0, slash);
    }

    /**
     * Whether what joined {@code path} is mind {@code mind}'s own (its scope root is {@code mind:<mind>}): a mind's work
     * is its own whoever it was made for (06.12 session B1, B9: rules, jobs, changes).
     */
    public static boolean ofMind(String path, String mind) {
        return path != null && mind != null && root(path).equals("mind:" + mind);
    }

    /** The mind whose tree {@code path} is in ({@code mind:<name>/…}), or null: an agent's tree, or no scope. */
    public static String mind(String path) {
        if (path == null) return null;
        String root = root(path);
        return root.startsWith("mind:") ? root.substring("mind:".length()) : null;
    }

    /** The parent of {@code path}, or null for a root. */
    public static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? null : path.substring(0, slash);
    }

    /** Whether {@code path} is {@code scope} or lies below it. Null is in no scope. */
    public static boolean within(String path, String scope) {
        return path != null && (path.equals(scope) || path.startsWith(scope + "/"));
    }

    public static boolean isRoot(String path) {
        return path.indexOf('/') < 0;
    }

    /** How many levels {@code path} lies below its root (a root is 0). */
    public static int depth(String path) {
        int n = 0;
        for (int i = 0; i < path.length(); i++) if (path.charAt(i) == '/') n++;
        return n;
    }

    /** The segment of the scope that holds work done for a person: {@code for-<name>} (a Minecraft name fits one). */
    public static String forSegment(String name) {
        String seg = "for-" + name;
        return SEGMENT.matcher(seg).matches() ? seg : null;
    }

    /** As {@link #forSegment(String)} for a person whose name is not known or is taken there: their id, cut to fit. */
    static String forSegment(java.util.UUID person) {
        return "for-" + person.toString().replace("-", "").substring(0, 28);
    }

    /**
     * {@code name} as an absolute path: absolute when its first part is a root ({@code mind:x/war}), else below
     * {@code root}. 400 for anything that is not a path of plain names. A mind's root is lowercased: mind names are
     * lowercase ({@code Minds.companionName}), so {@code mind:companion-Pete} names Pete's companion instead of a tree
     * nobody has.
     */
    public static String resolve(String root, String name) throws RpcException {
        if (name == null || name.isBlank()) throw RpcException.badRequest("name: a scope path (\"war\", \"war/battle\") or an absolute one (\"" + root + "/war\")");
        String[] parts = name.split("/", -1);
        boolean absolute = parts[0].contains(":");
        if (absolute && !ROOT.matcher(parts[0]).matches()) {
            throw RpcException.badRequest("name: an absolute path starts with a root, mind:<name> or agent:<name>");
        }
        int depth = absolute ? parts.length - 1 : parts.length;
        if (depth > MAX_DEPTH) throw RpcException.badRequest("name: at most " + MAX_DEPTH + " levels below the root");
        for (int i = absolute ? 1 : 0; i < parts.length; i++) {
            if (!SEGMENT.matcher(parts[i]).matches()) {
                throw RpcException.badRequest("name: each part 1 to 32 letters, digits, _ or - (\"war/battle\"), not '" + parts[i] + "'");
            }
        }
        if (!absolute) return root + "/" + name;
        if (parts[0].startsWith("mind:")) parts[0] = parts[0].toLowerCase(java.util.Locale.ROOT);
        return String.join("/", parts);
    }
}
