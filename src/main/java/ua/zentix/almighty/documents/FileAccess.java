package ua.zentix.almighty.documents;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ua.zentix.almighty.policy.Identity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Who may read, write and purge one file of the game masters' tree ({@link FileTree}): its metadata and the decision.
 *
 * <p>Metadata per file: {@code readers} and {@code writers} (names of people and minds, an agent's name, {@code all},
 * {@code owner}; {@code mind:<name>} and {@code agent:<name>} name one exactly), {@code subject} (the person the file is
 * about), {@code created_by} (the writer's principal, {@code Caller.principal()}), {@code created} and, for a file of
 * the server's, {@code world} (the world its text was last written in, {@link FileTree}); {@code written_for} (on whose
 * request that text was written, with their role then). Unset lists are
 * the default: every game master mind and agent reads and writes, people only through {@code subject}. A set list
 * holds: someone outside {@code readers} cannot read the file, a mind included; its creator keeps both (a mind that
 * hides a secret from others still reads its own). Writing needs reading (a write is compare-and-set against what
 * was read). The subject and the owner may purge. A call made for a person ({@code for}) reads and writes what that
 * person may as well as what the calling mind may: the person's name in a list lets the mind serving them in.
 *
 * <p>A name says who is meant only while nobody else can take it, so a name is stored with whom it stood for when it was
 * written, and that is what is compared ({@link Name}, the one rule for all of the metadata).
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
     * {@code policy/Grants}; "words never grant rights"). {@code mindId}: which mind of its name it is ({@code
     * Minds#identity}); {@code acting}: whom the call acts for, with their role now, in words ({@code Gate#as}).
     */
    public record Who(boolean server, String mind, String agent, String person, boolean owner, UUID personId, boolean own,
                      String mindId, String acting) {
        public static final Who SERVER = new Who(true, null, null, null, true, null, false, null, "the server's owner");

        public Who(boolean server, String mind, String agent, String person, boolean owner) {
            this(server, mind, agent, person, owner, null, false);
        }

        public Who(boolean server, String mind, String agent, String person, boolean owner, UUID personId, boolean own) {
            this(server, mind, agent, person, owner, personId, own, null, null);
        }

        /** {@code mind:<name>}, {@code agent:<name>}, or {@code server}: who a file records as its creator. */
        public String principal() {
            return server ? "server" : mind != null ? "mind:" + mind : "agent:" + agent;
        }
    }

    /** Whom the server knows by a name now ({@code GmServer}). */
    public interface Known {
        Known NOBODY = new Known() {};

        /** Which mind has the name ({@code Minds#identity}), or null when none has. */
        default String mind(String name) {
            return null;
        }

        /** The player last seen under the name, or null for a name the server has not met. */
        default UUID person(String name) {
            return null;
        }
    }

    /**
     * One name in a file's metadata and whom it stood for when it was written: {@code mind} (which mind of that name,
     * {@code Minds#identity}), {@code person} (a player's UUID). Those are compared; the name is for reading, so a later
     * mind or player of the name is somebody else, and a renamed player is still themself. Bound to neither, the name
     * itself is compared: an agent (the owner names those), a mind or player still to come, and a player whose UUID proves
     * nothing ({@link #proven}).
     */
    public record Name(String name, String mind, UUID person) {
        Name(String name) {
            this(name, null, null);
        }

        /** {@code name} as {@code known} knows it now; {@code asked}: who writes it, who knows themself best. */
        static Name of(String name, Known known, Who asked) {
            if (name.equals(ALL) || name.equals(OWNER) || name.startsWith("agent:")) return new Name(name);
            boolean mindOnly = name.startsWith("mind:");
            String mind = known.mind(mindOnly ? name.substring(5) : name);
            if (mindOnly) return new Name(name, mind, null);
            UUID person = personOf(name, known, asked);
            // A player's name too, and nobody can prove whose: the name decides, or that player would be left out.
            return person != null && proven(person) == null ? new Name(name) : new Name(name, mind, person);
        }

        /** The same for a name that can only be a player's (a subject). */
        static Name person(String name, Known known, Who asked) {
            return new Name(name, null, proven(personOf(name, known, asked)));
        }

        private static UUID personOf(String name, Known known, Who asked) {
            return name.equalsIgnoreCase(asked.person) ? asked.personId : known.person(name);
        }

        /**
         * A player's UUID where it says more than their name: null on a server that verifies nobody and for a UUID made
         * from the name (version 3). There a name is all there is, and "forget me" must go on working by it.
         */
        private static UUID proven(UUID id) {
            return id != null && id.version() != 3 && Identity.verified(id) ? id : null;
        }

        private boolean bound() {
            return mind != null || person != null;
        }

        /**
         * This name given where {@code before} stood under the same name: still whom it was, since whoever writes a file
         * back repeats the names they read. Only a mind that may have ended gives way to the one that has its name now.
         */
        Name over(Name before) {
            if (before == null || !before.bound() || !before.name.equalsIgnoreCase(name)) return this;
            return mind != null && before.person == null && before.mind.contains("@") ? this : before;
        }

        /** This name of an earlier version, bound to nobody, as the file knows it now ({@code now}: its names): going back never forgets who is meant. */
        Name asIn(List<Name> now) {
            if (bound()) return this;
            for (Name n : now) if (n.bound() && n.name.equalsIgnoreCase(name)) return n;
            return this;
        }

        /** Whether somebody else, whom the server knows, has this player's name now. */
        boolean passedOn(Known known, Who asked) {
            UUID now = person == null ? null : proven(personOf(name, known, asked));
            return now != null && !now.equals(person);
        }

        /** Bound to whom {@code known} knows by it now, unless it is bound already. */
        Name bind(Known known, Who asked) {
            return bound() ? this : of(name, known, asked);
        }

        boolean is(Who who) {
            if (name.equals(ALL)) return true;
            if (name.equals(OWNER)) return who.owner;
            if (name.startsWith("mind:")) return isMind(who, name.substring(5));
            if (name.startsWith("agent:")) return isAgent(who, name.substring(6));
            return isMind(who, name) || isAgent(who, name) || isPerson(who);
        }

        private boolean isMind(Who who, String named) {
            return who.mind != null && (bound() ? mind != null && mind.equals(who.mindId) : who.mind.equalsIgnoreCase(named));
        }

        private static boolean isAgent(Who who, String named) {
            return who.mind == null && who.agent != null && who.agent.equalsIgnoreCase(named);
        }

        boolean isPerson(Who who) {
            return who.person != null && (bound() ? person != null && person.equals(proven(who.personId)) : who.person.equalsIgnoreCase(name));
        }

        /** Whether {@code next} is still the player {@code was} is (null: nobody): a bound one only by the same UUID, never by the name alone. */
        static boolean samePerson(Name was, Name next) {
            if (was == null || next == null) return was == next;
            return was.person != null ? was.person.equals(next.person) : was.name.equalsIgnoreCase(next.name);
        }

        JsonObject id() {
            JsonObject o = new JsonObject();
            if (mind != null) o.addProperty("mind", mind);
            if (person != null) o.addProperty("person", person.toString());
            return o;
        }

        static Name parse(String name, JsonElement id) {
            JsonObject o = id instanceof JsonObject x ? x : new JsonObject();
            return new Name(name, str(o, "mind"), o.has("person") ? UUID.fromString(str(o, "person")) : null);
        }
    }

    /** One file's metadata; {@code readers} or {@code writers} null: the default (every mind and agent). */
    public record Meta(List<Name> readers, List<Name> writers, Name subject, Name createdBy, String created, String world, String writtenFor) {
        public Meta {
            readers = readers == null ? null : List.copyOf(readers);
            writers = writers == null ? null : List.copyOf(writers);
        }

        /** As stored: the names as they read, and under {@code ids} whom each stood for. */
        public JsonObject json() {
            JsonObject o = shown(), ids = new JsonObject();
            ids(ids, "readers", readers);
            ids(ids, "writers", writers);
            if (subject != null && subject.bound()) ids.add("subject", subject.id());
            if (createdBy != null && createdBy.bound()) ids.add("created_by", createdBy.id());
            if (!ids.isEmpty()) o.add("ids", ids);
            return o;
        }

        /** As a reader is told: names only. */
        JsonObject shown() {
            JsonObject o = new JsonObject();
            if (readers != null) o.add("readers", array(readers));
            if (writers != null) o.add("writers", array(writers));
            if (subject != null) o.addProperty("subject", subject.name());
            if (createdBy != null) o.addProperty("created_by", createdBy.name());
            if (created != null) o.addProperty("created", created);
            if (world != null) o.addProperty("world", world);
            if (writtenFor != null) o.addProperty("written_for", writtenFor);
            return o;
        }

        public static Meta parse(String text) {
            if (text == null || text.isBlank()) return null;
            try {
                JsonObject o = JsonParser.parseString(text).getAsJsonObject();
                JsonObject ids = o.get("ids") instanceof JsonObject i ? i : new JsonObject();
                return new Meta(names(o, "readers", ids), names(o, "writers", ids), one(o, "subject", ids), one(o, "created_by", ids),
                        str(o, "created"), str(o, "world"), str(o, "written_for"));
            } catch (RuntimeException e) {
                // A damaged metadata file hides the file from everyone but the server, never opens it.
                return new Meta(List.of(), List.of(), null, null, null, null, null);
            }
        }

        Meta with(List<Name> readers, List<Name> writers, Name subject) {
            return new Meta(readers, writers, subject, createdBy, created, world, writtenFor);
        }

        /** The same with what is said of the text itself: the world it was written in and for whom (null: not known). */
        Meta of(String world, String writtenFor) {
            return new Meta(readers, writers, subject, createdBy, created, world, writtenFor);
        }

        /** Each name still bound to nobody bound to whom the server knows by it now; the creator is who it was. */
        Meta bind(Known known, Who asked) {
            return with(bound(readers, known, asked), bound(writers, known, asked),
                    subject == null || subject.bound() ? subject : Name.person(subject.name(), known, asked));
        }

        /** Every name in the file that says who has a say in it: its readers, writers and subject. */
        List<Name> names() {
            List<Name> out = new ArrayList<>();
            if (readers != null) out.addAll(readers);
            if (writers != null) out.addAll(writers);
            if (subject != null) out.add(subject);
            return out;
        }

        /** This earlier metadata, put back over {@code now} (null: none). */
        Meta over(Meta now) {
            if (now == null) return this;
            List<Name> known = now.names();
            return with(readers == null ? null : readers.stream().map(n -> n.asIn(known)).toList(),
                    writers == null ? null : writers.stream().map(n -> n.asIn(known)).toList(), subject == null ? null : subject.asIn(known));
        }

        private static List<Name> bound(List<Name> names, Known known, Who asked) {
            return names == null ? null : names.stream().map(n -> n.bind(known, asked)).toList();
        }

        /** Whether the file is private: a readers list is set. */
        public boolean restricted() {
            return readers != null;
        }

        private static JsonArray array(List<Name> l) {
            JsonArray a = new JsonArray();
            l.forEach(n -> a.add(n.name()));
            return a;
        }

        private static void ids(JsonObject ids, String field, List<Name> names) {
            JsonObject o = new JsonObject();
            if (names != null) for (Name n : names) if (n.bound()) o.add(n.name(), n.id());
            if (!o.isEmpty()) ids.add(field, o);
        }

        private static List<Name> names(JsonObject o, String field, JsonObject ids) {
            if (!(o.get(field) instanceof JsonArray a)) return null;
            JsonObject of = ids.get(field) instanceof JsonObject i ? i : new JsonObject();
            List<Name> out = new ArrayList<>();
            a.forEach(x -> out.add(Name.parse(x.getAsString(), of.get(x.getAsString()))));
            return out;
        }

        private static Name one(JsonObject o, String field, JsonObject ids) {
            return str(o, field) == null ? null : Name.parse(str(o, field), ids.get(field));
        }
    }

    private static String str(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : null;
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
     * grantor. By name also: the folder is the name's, and a later holder of it only ends the consent they write over
     * (what may be read or put back of it is asked of whom it was).
     */
    public static boolean mayWriteGrant(Who who, Meta meta) {
        if (who.server || who.owner) return true;
        if (!who.own || who.person == null) return false;
        return meta == null || meta.subject == null || subject(who, meta) || meta.subject.name().equalsIgnoreCase(who.person);
    }

    /** Whether {@code who} may purge it: its subject (the person the call is for) or the owner. */
    public static boolean mayPurge(Who who, Meta meta) {
        return who.server || who.owner || subject(who, meta);
    }

    /** Whether {@code who} may say whom an existing file is about: whoever may purge it, since that person may from then on, or its creator while it is about nobody. */
    public static boolean maySetSubject(Who who, Meta meta) {
        return mayPurge(who, meta) || meta != null && meta.subject == null && creator(who, meta);
    }

    /** Whether the file is about the person the call is for. */
    static boolean subject(Who who, Meta meta) {
        return meta != null && meta.subject != null && meta.subject.isPerson(who);
    }

    /** The creator is a principal ({@link Who#principal}), never a bare name. */
    private static boolean creator(Who who, Meta meta) {
        return meta.createdBy != null && meta.createdBy.name().contains(":") && meta.createdBy.is(who);
    }

    private static boolean any(Who who, List<Name> names) {
        for (Name n : names) if (n.is(who)) return true;
        return false;
    }
}
