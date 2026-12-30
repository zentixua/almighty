package ua.zentix.almighty.documents;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Who may read, write and purge one file of the game masters' tree ({@link FileTree}): its metadata and the decision.
 *
 * <p>Metadata per file: {@code readers} and {@code writers} (names of people and minds, an agent's name, {@code all},
 * {@code owner}; {@code mind:<name>} and {@code agent:<name>} name one exactly), {@code subject} (the person the file is
 * about), {@code created_by} (the writer's principal, {@code Caller.principal()}), {@code created} and, for a file of
 * the server's, {@code world} (the world its text was last written in, {@link FileTree}). Unset lists are
 * the default: every game master mind and agent reads and writes, people only through {@code subject}. A set list
 * holds: someone outside {@code readers} cannot read the file, a mind included; its creator keeps both (a mind that
 * hides a secret from others still reads its own). Writing needs reading (a write is compare-and-set against what
 * was read). The subject and the owner may purge. A call made for a person ({@code for}) reads and writes what that
 * person may as well as what the calling mind may: the person's name in a list lets the mind serving them in.
 *
 * <p>Why our own: no library decides file access for named game identities; POSIX ACLs are per OS user, not per mind.
 */
public final class FileAccess {
    private FileAccess() {}

    /** Every list entry that lets anyone in. */
    public static final String ALL = "all";
    /** The list entry that lets the server's owner in. */
    public static final String OWNER = "owner";
    /** At most so many names in one list. */
    public static final int MAX_NAMES = 64;

    /**
     * Who is asking. {@code server}: the server itself (the console, an in-process call, a rule of the owner's): every
     * file. {@code mind}, {@code agent}: the calling mind and the agent it runs under (null: none). {@code person}: the
     * player the call is for (its ticket), null when none; {@code owner}: that person, or the console, is an owner.
     * {@code personId}: that person's UUID (null: none); {@code own}: the call is the person's own act (their click on
     * a button, run as them), not a mind serving their words: only such a call writes the person's consent (a grant,
     * {@code policy/Grants}; "words never grant rights").
     */
    public record Who(boolean server, String mind, String agent, String person, boolean owner, java.util.UUID personId, boolean own) {
        public static final Who SERVER = new Who(true, null, null, null, true);

        public Who(boolean server, String mind, String agent, String person, boolean owner) {
            this(server, mind, agent, person, owner, null, false);
        }

        /** {@code mind:<name>}, {@code agent:<name>}, or {@code server}: who a file records as its creator. */
        public String principal() {
            return server ? "server" : mind != null ? "mind:" + mind : "agent:" + agent;
        }

        boolean is(String name) {
            if (name.equals(ALL)) return true;
            if (name.equals(OWNER)) return owner;
            if (name.startsWith("mind:")) return mind != null && mind.equalsIgnoreCase(name.substring(5));
            if (name.startsWith("agent:")) return mind == null && agent != null && agent.equalsIgnoreCase(name.substring(6));
            return mind != null && mind.equalsIgnoreCase(name) || mind == null && agent != null && agent.equalsIgnoreCase(name)
                    || person != null && person.equalsIgnoreCase(name);
        }
    }

    /** One file's metadata; {@code readers} or {@code writers} null: the default (every mind and agent). */
    public record Meta(List<String> readers, List<String> writers, String subject, String createdBy, String created, String world) {
        public Meta {
            readers = readers == null ? null : List.copyOf(readers);
            writers = writers == null ? null : List.copyOf(writers);
        }

        public JsonObject json() {
            JsonObject o = new JsonObject();
            if (readers != null) o.add("readers", array(readers));
            if (writers != null) o.add("writers", array(writers));
            if (subject != null) o.addProperty("subject", subject);
            if (createdBy != null) o.addProperty("created_by", createdBy);
            if (created != null) o.addProperty("created", created);
            if (world != null) o.addProperty("world", world);
            return o;
        }

        public static Meta parse(String text) {
            if (text == null || text.isBlank()) return null;
            try {
                JsonObject o = JsonParser.parseString(text).getAsJsonObject();
                return new Meta(names(o.get("readers")), names(o.get("writers")), str(o, "subject"), str(o, "created_by"), str(o, "created"), str(o, "world"));
            } catch (RuntimeException e) {
                // A damaged metadata file hides the file from everyone but the server, never opens it.
                return new Meta(List.of(), List.of(), null, null, null, null);
            }
        }

        public Meta with(List<String> readers, List<String> writers, String subject) {
            return new Meta(readers != null ? readers : this.readers, writers != null ? writers : this.writers,
                    subject != null ? (subject.isEmpty() ? null : subject) : this.subject, createdBy, created, world);
        }

        /** The same with the text's world ({@code null}: not known). */
        public Meta in(String world) {
            return new Meta(readers, writers, subject, createdBy, created, world);
        }

        /** Whether the file is private: a readers list is set. */
        public boolean restricted() {
            return readers != null;
        }

        private static JsonArray array(List<String> l) {
            JsonArray a = new JsonArray();
            l.forEach(a::add);
            return a;
        }

        private static List<String> names(JsonElement e) {
            if (e == null || !e.isJsonArray()) return null;
            List<String> out = new ArrayList<>();
            e.getAsJsonArray().forEach(x -> out.add(x.getAsString()));
            return out;
        }

        private static String str(JsonObject o, String k) {
            return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : null;
        }
    }

    /**
     * A list as given: names of people, minds and agents ({@code [A-Za-z0-9_.:-]}, up to 64 characters), {@code all} or
     * {@code owner}; null for null (not given), else the cleaned names; an error names the bad entry.
     */
    public static List<String> names(List<String> given, String what) {
        if (given == null) return null;
        if (given.size() > MAX_NAMES) throw new IllegalArgumentException(what + ": at most " + MAX_NAMES + " names");
        List<String> out = new ArrayList<>();
        for (String n : given) {
            String s = n == null ? "" : n.strip();
            if (!s.matches("[A-Za-z0-9_.:-]{1,64}")) throw new IllegalArgumentException(what + ": \"" + n + "\" is not a name (people, minds, all, owner)");
            String low = s.toLowerCase(Locale.ROOT);
            out.add(low.equals(ALL) || low.equals(OWNER) ? low : s);
        }
        return out;
    }

    /** Whether {@code who} may read a file with {@code meta} (null: no metadata, the default). */
    public static boolean mayRead(Who who, Meta meta) {
        if (who.server) return true;
        if (meta == null || meta.readers == null) return who.mind != null || who.agent != null || subject(who, meta);
        return creator(who, meta) || subject(who, meta) || any(who, meta.readers);
    }

    /** Whether {@code who} may write it (and set its metadata): a reader who is a writer. */
    public static boolean mayWrite(Who who, Meta meta) {
        if (who.server) return true;
        if (!mayRead(who, meta)) return false;
        if (meta == null || meta.writers == null) return who.mind != null || who.agent != null;
        return creator(who, meta) || any(who, meta.writers);
    }

    /**
     * Whether {@code who} may write, undo or remove a grant's file ({@code rights/grants/}, {@code policy/Grants}) whose
     * metadata is {@code meta} (null: a new file): the console, an owner, or the grantor themself by their own act
     * ({@link Who#own}); never a mind or agent on its own, nor one serving the grantor's words. A grant's subject is its
     * grantor.
     */
    public static boolean mayWriteGrant(Who who, Meta meta) {
        if (who.server || who.owner) return true;
        if (!who.own || who.person == null) return false;
        return meta == null || meta.subject == null || meta.subject.equalsIgnoreCase(who.person);
    }

    /** Whether {@code who} may purge it: its subject (the person the call is for) or the owner. */
    public static boolean mayPurge(Who who, Meta meta) {
        return who.server || who.owner || subject(who, meta);
    }

    /** Whether {@code who} may say whom an existing file is about: whoever may purge it, since that person may from then on, or its creator while it is about nobody. */
    public static boolean maySetSubject(Who who, Meta meta) {
        return mayPurge(who, meta) || meta != null && meta.subject == null && creator(who, meta);
    }

    private static boolean subject(Who who, Meta meta) {
        return meta != null && meta.subject != null && who.person != null && who.person.equalsIgnoreCase(meta.subject);
    }

    private static boolean creator(Who who, Meta meta) {
        return meta.createdBy != null && meta.createdBy.equalsIgnoreCase(who.principal());
    }

    private static boolean any(Who who, List<String> names) {
        for (String n : names) if (who.is(n)) return true;
        return false;
    }
}
