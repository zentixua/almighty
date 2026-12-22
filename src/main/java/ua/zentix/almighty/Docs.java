package ua.zentix.almighty;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * Links from the mod into its public docs (docs-style.md, "Links"): {@code https://github.com/zentixua/almighty/blob/
 * <ref>/docs/<page>}, with {@code docs/ru/} for a Russian reader. The ref is fixed when the jar is built: the release
 * tag {@code v<mod_version>} for a release build (the release workflow passes {@code -Pdocs_ref}), {@code main} for
 * every other build, so a released jar keeps pointing at the docs of its own release even after a page moves on main.
 * The ref comes from {@code assets/almighty/docs.properties}, expanded from {@code src/main/templates}; a jar without
 * it (or with a malformed one) links {@code main}. The same ref names the release the GM host comes from. docs_check.py checks that every page a lang file or this source
 * names exists, with its anchor, in its language.
 */
public final class Docs {
    public static final String REPO = "https://github.com/zentixua/almighty/blob/";
    private static final Pattern REF_SHAPE = Pattern.compile("main|v[0-9][0-9A-Za-z.+-]{0,63}");
    /** The ref of this jar's docs. */
    public static final String REF = ref(Docs.class.getResourceAsStream("/assets/almighty/docs.properties"));

    /** The logging mod's file this jar was built and tested with ({@code compat_ledger} of its node); null: it has none. */
    public static final String LOGGER = property("ledger");

    private Docs() {}

    private static String property(String key) {
        try (InputStream in = Docs.class.getResourceAsStream("/assets/almighty/docs.properties")) {
            Properties p = new Properties();
            if (in != null) p.load(in);
            String v = p.getProperty(key, "").strip();
            return v.isEmpty() ? null : v;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * The URL of a docs page for a reader in {@code language} (a Minecraft locale such as {@code ru_ru}; null: English).
     * {@code page} is relative to {@code docs/} and may carry an anchor, which differs per language (GitHub's slug
     * of the heading): pass the page from the reader's lang file, as {@code almighty.connect.own_tools.page} does.
     */
    public static String url(String page, String language) {
        return REPO + REF + (ua.zentix.almighty.feed.GmMessages.russian(language) ? "/docs/ru/" : "/docs/") + page;
    }

    /**
     * What an owner without a GM host runs, in the server's folder: the host's package from this very release (npm 12
     * takes a package by its address only when allowed, hence the flag). Null for a jar no release was made of: it has
     * no such file to link.
     */
    public static String hostCommand() {
        return hostCommand(REF);
    }

    static String hostCommand(String ref) {
        if (!ref.startsWith("v")) return null;
        return "npx -y --allow-remote=root https://github.com/zentixua/almighty/releases/download/" + ref
                + "/almighty-gm-host-" + ref.substring(1) + ".tgz";
    }

    /** The ref in a docs.properties stream; {@code main} without one. */
    static String ref(InputStream in) {
        if (in == null) return "main";
        Properties p = new Properties();
        try (in) {
            p.load(in);
        } catch (IOException e) {
            return "main";
        }
        String ref = p.getProperty("ref", "").strip();
        return REF_SHAPE.matcher(ref).matches() ? ref : "main";
    }
}
