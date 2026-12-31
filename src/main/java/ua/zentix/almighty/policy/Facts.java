package ua.zentix.almighty.policy;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.building.BuildPlan;
import ua.zentix.almighty.feed.GmMessages;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.platform.PlainText;
import ua.zentix.almighty.policy.effect.Effect;
import ua.zentix.almighty.policy.effect.EffectTable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * What a call will really do, in plain words, made by the server from the parsed call (never from the agent's own
 * summary): the kind of action (the tool or command in words) and its key target (which player, whose inventory,
 * which blocks). Shown next to the agent's optional summary in every confirmation (the decider never reads the
 * summary alone), on the hover of a receipt that shows the summary ("Done for you: <summary> [Undo]";
 * a receipt reports what already ran, it decides nothing), and in the receipt line itself when there is no summary;
 * the exact call stays on hover and behind {@code /almighty show}.
 *
 * <p>Commands are described from the {@link Effect}s their decision read from vanilla's parse on the server thread
 * ({@code EffectDecisions.decide}): the command that runs ({@link Effect#path}, aliases resolved), whom its selectors
 * and names matched, the blocks its positions resolve to, and the parse's own span of its other arguments
 * ({@link Effect.Arg}); never the command's text. A {@code build} is told from its plan's effect the same way. What is
 * out of the ordinary in either (blocks that burn, flow, explode, hold something or are never built for others, whom a
 * command harms) is always named, also where the rest is only counted: a person reads the start of a long call, so
 * nothing they would want to know may stand only in the rest. Without effects (the server could not read them) a
 * command call is told by its number of commands. Other methods are told from their JSON parameters. Pure: no world, any
 * thread.
 */
public final class Facts {
    /** One fact: a lang key ({@code almighty.fact.*}) and its arguments (strings from the call, or nested facts). */
    public record Fact(String key, List<Object> args) {
        Fact(String key, Object... args) {
            this(key, List.of(args));
        }

        /** In the player's language (English or Russian; the client's own translation if it has the mod). */
        public MutableComponent component(String lang) {
            Object[] a = new Object[args.size()];
            for (int i = 0; i < a.length; i++) a[i] = arg(args.get(i), lang);
            // "and 1 more command", "и ещё 3 команды": the count picks the language's plural form.
            String k = PLURAL.contains(key) && args.size() == 1 && args.get(0) instanceof String n && n.matches("\\d{1,9}")
                    ? GmMessages.plural(key, lang, Long.parseLong(n)) : key;
            return GmMessages.get(k, lang, a).copy();
        }
    }

    /** "and N more commands": its key takes a plural ending ({@link GmMessages#plural}). */
    static final String MORE = "almighty.fact.more";
    /** "run N commands" (no effects read): its key takes a plural ending. */
    static final String COMMANDS = "almighty.fact.commands";
    /** "N other players or what is theirs" (a selector's matches, counted): its key takes a plural ending. */
    static final String OTHERS = "almighty.fact.others";
    /** "change N blocks" (a build's positions): its key takes a plural ending. */
    static final String BLOCKS = "almighty.fact.blocks";
    private static final Set<String> PLURAL = Set.of(MORE, COMMANDS, OTHERS, BLOCKS);

    /** Parts shown one after another, joined with ", " (the who and where of an execute chain). */
    public record Join(List<Object> parts) {}

    private static Object arg(Object o, String lang) {
        if (o instanceof Fact f) return f.component(lang);
        if (o instanceof Join j) {
            MutableComponent c = Component.empty();
            for (int i = 0; i < j.parts.size(); i++) {
                if (i > 0) c.append(", ");
                Object part = arg(j.parts.get(i), lang);
                if (part instanceof Component pc) c.append(pc);
                else c.append(String.valueOf(part));
            }
            return c;
        }
        return o;
    }

    /**
     * Commands that need no confirmation described, at most (counted after that, "and 2 more"); a command that is
     * why the call waits for a person is always described, first, and identical facts are shown once.
     */
    static final int MAX_COMMANDS = 3;
    /** A word taken from the call (a name, an item, a selector) is clipped to this many characters. */
    static final int MAX_WORD = 48;
    /** Players named in one target, at most ("Bob, Jo, … 3 more"). */
    static final int MAX_NAMES = 5;

    /**
     * Effect kinds whose lines may fold into "and N more" in a long call's facts: they touch nobody (reads, chat, time
     * and weather) or only blocks. Display order only, never a decision (rights are decided by effect).
     */
    private static final Set<String> QUIET = Set.of(Effect.READ, "chat.reply", "chat.all", "world.shared", "blocks");

    /** Kinds that only look at the world: a command of them alone did nothing a receipt could tell. */
    private static final Set<String> LOOKS = Set.of(Effect.READ, "others.observe");

    private Facts() {}

    private static boolean quiet(Effect e) {
        return e.parsed() && e.refusal() == null && e.target() != EffectTable.Target.OTHERS && !e.unrestorable() && includes(e).isEmpty()
                && QUIET.containsAll(e.kinds());
    }

    /**
     * The facts of a call. {@code requesterName}: whose request it is (their selectors' own matches are named so), may
     * be null. {@code effects}: what was read from the parse of a {@code command} or {@code function} call, in order
     * (those not read are counted), or of a {@code build}, one; null when none was read.
     */
    public static List<Fact> of(String method, JsonObject p, String requesterName, List<Effect> effects) {
        if (method.equals("build") && effects != null && !effects.isEmpty()) return new ArrayList<>(List.of(build(effects.get(0))));
        return of(method, p, effects == null || effects.isEmpty() ? null : described(effects, requesterName));
    }

    /** The facts of a call whose commands' effects were described as they were decided ({@code d}; null: none read). */
    public static List<Fact> of(String method, JsonObject p, Described d) {
        List<Fact> out = new ArrayList<>();
        switch (method) {
            case "command", "function" -> commands(method, p, d, out);
            case "build" -> out.add(build(p));
            case "picture" -> out.add(new Fact("almighty.fact.picture", word(JsonFields.string(p, "picture", "?"))));
            case "script" -> out.add(p.has("name") ? new Fact("almighty.fact.script_named", word(JsonFields.string(p, "name", "?")))
                    : new Fact("almighty.fact.script_code"));
            case "rule.add" -> out.add(new Fact("almighty.fact.rule_add", word(JsonFields.string(p, "on", "?"))));
            case "rule.set" -> out.add(new Fact("almighty.fact.rule_set", word(JsonFields.string(p, "name", "?"))));
            case "rule.remove" -> out.add(new Fact("almighty.fact.rule_remove", word(JsonFields.string(p, "name", JsonFields.string(p, "id", "?")))));
            case "role" -> out.add(new Fact("almighty.fact.role", word(JsonFields.string(p, "player", "?")), word(JsonFields.string(p, "role", "?"))));
            case "file" -> out.add(new Fact("almighty.fact.file", word(JsonFields.string(p, "path", "?"))));
            case "client", "client.run" -> {
                String who = p.get("players") instanceof JsonArray names ? String.join(", ", JsonFields.strings(names)) : JsonFields.string(p, "players", JsonFields.string(p, "player"));
                String name = method.equals("client") ? JsonFields.string(p, "name", "?") : "";
                if (Set.of("remove", "purge").contains(JsonFields.string(p, "action", ""))) out.add(new Fact("almighty.fact.client_remove", word(name)));
                else if ("all".equals(who)) out.add(new Fact("almighty.fact.client_all", word(name)));
                else out.add(who == null ? new Fact("almighty.fact.client", word(name)) : new Fact("almighty.fact.client_for", word(name), word(who)));
            }
            case "undo" -> out.add(p.get("history") instanceof JsonObject h ? new Fact("almighty.fact.undo_history", box2(h.get("from"), h.get("to")))
                    : new Fact("almighty.fact.undo_change", word(JsonFields.string(p, "change", "?"))));
            case "bot.spawn" -> out.add(new Fact("almighty.fact.bot_spawn", word(JsonFields.string(p, "name", "?"))));
            case "bot.act" -> out.add(new Fact("almighty.fact.bot_act", word(JsonFields.string(p, "name", "?"))));
            case "bot.remove" -> out.add(new Fact("almighty.fact.bot_remove", word(JsonFields.string(p, "name", "?"))));
            case "say" -> out.add(new Fact("almighty.fact.say"));
            case "area.prepare" -> out.add(new Fact("almighty.fact.area", box2(p.get("from"), p.get("to"))));
            default -> out.add(new Fact("almighty.fact.method", word(method)));
        }
        return out;
    }

    /**
     * Whether {@link #of} with {@code effects} tells everything a person would want to know of the call. Where it does
     * not (code, a rule, a text; commands the server could not read) a question that shows only the call's start says so.
     */
    static boolean whole(String method, JsonObject p, String requesterName, List<Effect> effects) {
        return switch (method) {
            case "build" -> effects != null && !effects.isEmpty();
            case "command", "function" -> effects != null && effects.size() >= lines(method, p) && effects.stream().allMatch(Facts::told)
                    && described(effects, requesterName).named();
            default -> false;
        };
    }

    /** Commands whose facts leave out nothing but ordinary blocks, given {@link #TOLD_ARGS} at most. */
    private static final Set<String> TOLD = Set.of("setblock", "fill", "clone", "kill", "teleport", "give", "summon", "function");
    private static final Set<String> TOLD_ARGS = Set.of("item", "count", "entity", "name");

    /** Whether a command's fact says all of it that matters: not a message's text, a rule's value, an entity's data or a condition. */
    private static boolean told(Effect e) {
        if (!e.parsed() || e.refusal() != null) return false;
        if (e.kinds().equals(Set.of(Effect.READ))) return true;
        if (e.path().isEmpty() || !TOLD.contains(e.path().get(0)) || e.args().containsKey("execute.other")) return false;
        for (var a : e.args().entrySet()) {
            String k = a.getKey();
            if (a.getValue().place() || a.getValue().who() != null || k.startsWith("execute.") || k.equals("block") || k.equals("filter")) continue;
            if (!TOLD_ARGS.contains(k) || a.getValue().text().length() > MAX_WORD) return false;
        }
        return true;
    }

    private static Described described(List<Effect> effects, String requesterName) {
        Described d = new Described();
        for (Effect e : effects) d.add(e, requesterName);
        return d;
    }

    /** Distinct risky commands one call's facts keep in words, at most (the rest told by what they do, {@link Group}). */
    static final int MAX_RISKY = 8;

    /**
     * A call's commands described one effect at a time, as they are decided (a function's lines at their turn), in
     * bounded memory: the distinct risky ones up to {@link #MAX_RISKY}, the first {@link #MAX_COMMANDS} distinct quiet
     * ones, and a count of the rest with what they do ({@link Group}). Anything but a plainly harmless command comes
     * first and is never folded into "and N more" while there is room (review: a kill behind three harmless lines).
     * Thread-safe.
     */
    public static final class Described {
        private final Map<String, Fact> risky = new LinkedHashMap<>(), quiet = new LinkedHashMap<>();
        /** What the folded commands do, and what the quiet ones kept in words would be folded into. */
        private final Map<String, Group> groups = new LinkedHashMap<>(), kept = new LinkedHashMap<>();
        private long folded, read;
        private boolean acts;

        /** Whether any of them does more than look ({@link #LOOKS}); one that did not parse may. */
        public synchronized boolean acts() {
            return acts;
        }

        public synchronized void add(Effect e, String requesterName) {
            read++;
            acts |= !e.parsed() || !LOOKS.containsAll(e.kinds());
            Fact f = command(e, requesterName);
            Map<String, Fact> into = quiet(e) ? quiet : risky;
            String key = english(List.of(f));
            if (into.containsKey(key)) return;
            boolean full = into.size() >= (into == risky ? MAX_RISKY : MAX_COMMANDS);
            if (full) folded++;
            else into.put(key, f);
            if (!e.parsed() || into == quiet && !e.kinds().contains("blocks")) return;
            Group g = Group.of(e, requesterName);
            if (full) groups.merge(g.key(), g, Group::plus);
            else if (into == quiet) kept.put(key, g);
        }

        /** Whether everyone and everything the folded commands act on is still named. */
        synchronized boolean named() {
            return groups.values().stream().noneMatch(g -> g.names().size() > MAX_GROUP_NAMES);
        }

        /** The facts of a call with {@code lines} commands: those described, then "and N more" for the rest. */
        synchronized void facts(long lines, List<Fact> out) {
            out.addAll(risky.values());
            Map<String, Group> rest = new LinkedHashMap<>(groups);
            int hidden = 0;
            for (var q : quiet.entrySet()) {
                if (out.size() < MAX_COMMANDS) {
                    out.add(q.getValue());
                    continue;
                }
                hidden++;
                Group g = kept.get(q.getKey());
                if (g != null) rest.merge(g.key(), g, Group::plus);
            }
            long more = hidden + folded + Math.max(0, lines - read);
            if (more <= 0) return;
            Fact count = new Fact(MORE, String.valueOf(more));
            out.add(rest.isEmpty() ? count : new Fact("almighty.fact.doing", count, new Join(List.copyOf(rest.values().stream().<Object>map(Group::fact).toList()))));
        }
    }

    /** Names one group of folded commands tells, at most (then "…", and the question says to read all of it). */
    static final int MAX_GROUP_NAMES = 12;

    /**
     * What folded commands of one verb do together: to whom and with what by name (the requester too), to how many
     * creatures and objects, whether to other players a selector matched, in which box they write or act, and what is out of the ordinary in them. As many as there are commands in the game at most.
     */
    private record Group(Fact verb, boolean others, SortedSet<String> names, long entities, long[] box, Effect.Unusual unusual, Set<String> includes) {
        static Group of(Effect e, String requesterName) {
            long[] box = null;
            for (int[] p : e.places()) box = hull(box, new long[] {p[0], p[1], p[2], p[0], p[1], p[2]});
            SortedSet<String> names = new TreeSet<>();
            boolean matched = false, self = false;
            long entities = 0;
            for (var a : e.args().entrySet()) {
                Effect.Who who = a.getValue().who();
                if (who != null) {
                    who.players().forEach(n -> names.add(word(n)));
                    matched |= who.others() > 0;
                    self |= who.self();
                    entities += who.entities();
                } else if (!a.getKey().equals("count") && TOLD_ARGS.contains(a.getKey())) names.add(word(a.getValue().text()));
            }
            // Without a target it acts on whoever runs it (kill, clear).
            self |= names.isEmpty() && !matched && entities == 0 && e.places().isEmpty() && e.target() == EffectTable.Target.SELF;
            if (self) names.add(requesterName != null ? word(requesterName) : english(List.of(new Fact("almighty.fact.sel.s"))));
            return new Group(Facts.verb(e, e.path().isEmpty() ? "" : e.path().get(0)),
                    matched || names.isEmpty() && e.target() == EffectTable.Target.OTHERS && !e.visit(), names, entities, box,
                    e.unusual(), Set.copyOf(flags(e)));
        }

        String key() {
            return english(List.of(verb));
        }

        Group plus(Group o) {
            SortedSet<String> blocks = new TreeSet<>(unusual.blocks()), filled = new TreeSet<>(unusual.filled());
            blocks.addAll(o.unusual.blocks());
            filled.addAll(o.unusual.filled());
            Set<String> flags = new TreeSet<>(includes);
            flags.addAll(o.includes);
            SortedSet<String> all = new TreeSet<>(names);
            // One past the bound is kept, to know there are more.
            for (String n : o.names) if (all.size() <= MAX_GROUP_NAMES) all.add(n);
            return new Group(verb, others || o.others, all, entities + o.entities, hull(box, o.box), new Effect.Unusual(blocks, filled), flags);
        }

        Fact fact() {
            List<Object> whom = new ArrayList<>(names.stream().limit(MAX_GROUP_NAMES).toList());
            if (names.size() > MAX_GROUP_NAMES) whom.add(PlainText.ELLIPSIS);
            if (entities > 0) whom.add(new Fact("almighty.fact.entities", String.valueOf(entities)));
            if (others) whom.add(new Fact("almighty.fact.other_players"));
            Fact f = whom.isEmpty() ? verb : new Fact("almighty.fact.target", verb, new Join(whom));
            return including(box == null ? f : new Fact("almighty.fact.where", f, boxed(box)), Facts.includes(unusual, includes));
        }
    }

    /** What of an effect no block's name tells: that it explodes or spreads, that it holds what only an owner allows. */
    private static List<String> flags(Effect e) {
        List<String> out = new ArrayList<>();
        if ((e.spreads() || e.explosions() > 0) && e.unusual().blocks().isEmpty()) out.add("almighty.fact.spreading");
        for (String k : e.content().keySet()) {
            // A block's own content kinds are told by its name.
            if (k.equals(ContentLimits.BLOCKS_DATA) && !e.unusual().filled().isEmpty() || k.equals(ContentLimits.NEVER_BUILT) && !e.unusual().blocks().isEmpty()) continue;
            out.add("almighty.fact.owners_only");
            break;
        }
        return out;
    }

    /** What is out of the ordinary in an effect, by name. */
    private static List<Object> includes(Effect e) {
        return includes(e.unusual(), flags(e));
    }

    private static List<Object> includes(Effect.Unusual unusual, Collection<String> flags) {
        List<Object> out = new ArrayList<>();
        for (String b : unusual.blocks()) if (!unusual.filled().contains(b)) out.add(word(b));
        for (String b : unusual.filled()) out.add(new Fact("almighty.fact.filled", word(b)));
        for (String f : flags) out.add(new Fact(f));
        return out;
    }

    private static Fact including(Fact what, List<Object> includes) {
        return includes.isEmpty() ? what : new Fact("almighty.fact.includes", what, new Join(includes));
    }

    /** How many commands a call runs: comments and blank lines run nothing. */
    private static int lines(String method, JsonObject p) {
        int lines = 0;
        for (String c : Confirmations.commands(method, p)) {
            String line = c.strip();
            if (!line.isEmpty() && !line.startsWith("#")) lines++;
        }
        return lines;
    }

    private static void commands(String method, JsonObject p, Described d, List<Fact> out) {
        int lines = lines(method, p);
        if (lines == 0) {
            out.add(new Fact("almighty.fact.method", method));
            return;
        }
        if (d == null) {
            out.add(new Fact(COMMANDS, String.valueOf(lines)));
            return;
        }
        d.facts(lines, out);
    }

    /** All facts in one line, joined with "; ". */
    public static MutableComponent component(List<Fact> facts, String lang) {
        MutableComponent c = Component.empty();
        for (int i = 0; i < facts.size(); i++) {
            if (i > 0) c.append("; ");
            c.append(facts.get(i).component(lang));
        }
        return c;
    }

    /** The facts in English as plain text (for agents, audit and owner notices). */
    public static String english(List<Fact> facts) {
        return component(facts, "en_us").getString();
    }

    /** One command: what runs, and under {@code execute} as and at whom it runs and whether other conditions apply. */
    private static Fact command(Effect e, String requesterName) {
        String root = e.path().isEmpty() ? "" : e.path().get(0);
        Fact main = root.equals("execute") ? new Fact("almighty.fact.exec_nothing") : including(plain(e, root, requesterName), includes(e));
        Map<String, Effect.Arg> a = e.args();
        List<Object> chain = new ArrayList<>();
        if (a.get("execute.as") instanceof Effect.Arg as && as.who() != null) chain.add(new Fact("almighty.fact.exec_as", who(as.who(), requesterName)));
        if (a.get("execute.at") instanceof Effect.Arg at && at.who() != null) chain.add(new Fact("almighty.fact.exec_at", who(at.who(), requesterName)));
        if (a.get("execute.on") instanceof Effect.Arg on) chain.add(new Fact("almighty.fact.exec_on", word(on.text())));
        if (a.containsKey("execute.other")) chain.add(new Fact("almighty.fact.exec_other"));
        return chain.isEmpty() ? main : new Fact("almighty.fact.via_execute", main, new Join(chain));
    }

    /**
     * What the command that runs is called in words: its own lang key ({@code almighty.fact.cmd.<root>}, for a command
     * an effect table classifies), else "run the command /x" as the parse named it; {@code data get} is a read unless
     * an {@code execute store} writes what it returns (B1).
     */
    private static Fact verb(Effect e, String root) {
        if (e.path().size() > 1 && root.equals("data") && e.path().get(1).equals("get") && e.also().isEmpty()) return new Fact("almighty.fact.cmd.data_get");
        String key = "almighty.fact.cmd." + root;
        return e.matched() != null && GmMessages.has(key) ? new Fact(key) : new Fact("almighty.fact.cmd", word(root));
    }

    private static Fact plain(Effect e, String root, String requesterName) {
        Fact what = verb(e, root);
        if (!e.parsed() || e.matched() == null) return what;
        Map<String, Effect.Arg> a = e.args();
        switch (root) {
            case "teleport" -> {
                Object moved = a.get("targets") instanceof Effect.Arg t && t.who() != null ? who(t.who(), requesterName) : runner(e, requesterName);
                if (a.get("location") instanceof Effect.Arg to) return new Fact("almighty.fact.teleport", moved, word(to.text()));
                if (a.get("destination") instanceof Effect.Arg to && to.who() != null) return new Fact("almighty.fact.teleport", moved, who(to.who(), requesterName));
                return new Fact("almighty.fact.target", what, moved);
            }
            case "give" -> {
                if (a.get("item") instanceof Effect.Arg item && a.get("targets") instanceof Effect.Arg to && to.who() != null) {
                    return new Fact("almighty.fact.give_item", word(item.text()), a.get("count") instanceof Effect.Arg n ? word(n.text()) : "1",
                            who(to.who(), requesterName));
                }
            }
            case "summon" -> {
                if (a.get("entity") instanceof Effect.Arg type) {
                    return a.get("pos") instanceof Effect.Arg at ? new Fact("almighty.fact.summon_at", word(type.text()), word(at.text()))
                            : new Fact("almighty.fact.target", what, word(type.text()));
                }
            }
            case "function" -> {
                if (a.get("name") instanceof Effect.Arg f) return new Fact("almighty.fact.function", word(f.text()));
            }
            case "schedule" -> {
                if (a.get("function") instanceof Effect.Arg f) return new Fact("almighty.fact.function_later", word(f.text()));
            }
            default -> {}
        }
        // The first selector or player name is whom it acts on; without one or a place, a command that acts on someone
        // acts on whoever runs it (kill, clear, effect clear, gamemode creative). A place it writes is where it acts, not
        // a who (a setblock that buries someone standing there is harm by its kind, never a name told here).
        Object who = null;
        List<String> places = new ArrayList<>();
        for (Effect.Arg arg : a.values()) {
            if (arg == a.get("execute.as") || arg == a.get("execute.at")) continue;
            if (who == null && arg.who() != null) who = who(arg.who(), requesterName);
            if (arg.place()) places.add(word(arg.text()));
        }
        if (who == null && places.isEmpty() && e.target() != EffectTable.Target.NONE && actsOnSomeone(e.kind())) who = runner(e, requesterName);
        Fact out = who == null ? what : new Fact("almighty.fact.target", what, who);
        if (places.isEmpty()) return out;
        Object where = switch (places.size()) {
            case 1 -> places.get(0);
            case 2 -> new Fact("almighty.fact.box", places.get(0), places.get(1));
            default -> new Fact("almighty.fact.box_to", new Fact("almighty.fact.box", places.get(0), places.get(1)), places.get(2));
        };
        return new Fact("almighty.fact.where", out, where);
    }

    /** Kinds about whom a command acts on (a player's own, another's, a mob), not blocks, the world or chat. */
    private static boolean actsOnSomeone(String kind) {
        return kind.startsWith("self.") || kind.startsWith("others.") || kind.equals("spawn");
    }

    /** Whoever runs it: whom an {@code execute as} picked, else the requester (a request runs as its player). */
    private static Object runner(Effect e, String requesterName) {
        if (e.args().get("execute.as") instanceof Effect.Arg as && as.who() != null) return who(as.who(), requesterName);
        return requesterName != null ? word(requesterName) : new Fact("almighty.fact.sel.s");
    }

    /**
     * Whom a selector or name matched, in words: the requester, other players the command named by name (the first
     * few), those a selector matched and other entities counted.
     */
    static Object who(Effect.Who w, String requesterName) {
        List<Object> parts = new ArrayList<>();
        if (w.self()) parts.add(requesterName != null ? word(requesterName) : new Fact("almighty.fact.sel.s"));
        for (int i = 0; i < Math.min(MAX_NAMES, w.players().size()); i++) parts.add(word(w.players().get(i)));
        if (w.players().size() > MAX_NAMES) parts.add(new Fact("almighty.fact.players_more", String.valueOf(w.players().size() - MAX_NAMES)));
        // Players a selector matched are counted, never named: a requester reads this (others.observe).
        if (w.others() > 0) parts.add(new Fact(OTHERS, String.valueOf(w.others())));
        if (w.entities() > 0) parts.add(new Fact("almighty.fact.entities", String.valueOf(w.entities())));
        if (parts.isEmpty()) return new Fact("almighty.fact.nobody");
        return parts.size() == 1 ? parts.get(0) : new Join(parts);
    }

    /**
     * A build's plan as read: how many blocks it puts down, clears and only saves (its arguments {@code clears} and
     * {@code saves}), where, and what is out of the ordinary among them.
     */
    private static Fact build(Effect e) {
        int[] lo = e.places().get(0), hi = e.places().get(1);
        List<Object> does = new ArrayList<>();
        if (e.amounts().blocks() > 0) does.add(new Fact(BLOCKS, String.valueOf(e.amounts().blocks())));
        if (e.args().get("clears") instanceof Effect.Arg n) does.add(new Fact("almighty.fact.clears", n.text()));
        if (e.args().get("saves") instanceof Effect.Arg n) does.add(new Fact("almighty.fact.saves", n.text()));
        return including(new Fact("almighty.fact.where_in", new Join(does), boxed(new long[] {lo[0], lo[1], lo[2], hi[0], hi[1], hi[2]}),
                word(e.dim())), includes(e));
    }

    private static long[] hull(long[] a, long[] b) {
        if (a == null || b == null) return a == null ? b : a;
        long[] out = new long[6];
        for (int i = 0; i < 3; i++) {
            out[i] = Math.min(a[i], b[i]);
            out[i + 3] = Math.max(a[i + 3], b[i + 3]);
        }
        return out;
    }

    /** A box in words: one position alone as itself. */
    private static Object boxed(long[] b) {
        return b[0] == b[3] && b[1] == b[4] && b[2] == b[5] ? xyz(b, 0) : new Fact("almighty.fact.box", xyz(b, 0), xyz(b, 3));
    }

    /** A build no plan was read of (a receipt's), from its parameters: where. */
    private static Fact build(JsonObject p) {
        long[] b = null;
        if (p.get("ops") instanceof JsonArray ops) {
            for (JsonElement e : ops) {
                if (!(e instanceof JsonObject op)) continue;
                b = hull(b, opBounds(op));
            }
        }
        if (b == null) return new Fact("almighty.fact.cmd.blocks");
        return new Fact("almighty.fact.where", new Fact("almighty.fact.cmd.blocks"), boxed(b));
    }

    private static long[] opBounds(JsonObject op) {
        try {
            if (op.get("from") instanceof JsonArray f && op.get("to") instanceof JsonArray t && f.size() == 3 && t.size() == 3) {
                long[] b = new long[6];
                for (int i = 0; i < 3; i++) {
                    b[i] = Math.min(f.get(i).getAsLong(), t.get(i).getAsLong());
                    b[i + 3] = Math.max(f.get(i).getAsLong(), t.get(i).getAsLong());
                }
                return b;
            }
            if (op.get("pos") instanceof JsonArray q && q.size() == 3) {
                return new long[] {q.get(0).getAsLong(), q.get(1).getAsLong(), q.get(2).getAsLong(), q.get(0).getAsLong(), q.get(1).getAsLong(), q.get(2).getAsLong()};
            }
            if (op.get("origin") instanceof JsonArray o && o.size() == 3 && op.get("layers") instanceof JsonArray layers) {
                int rows = 0, cols = 0, high = 0;
                for (JsonElement l : layers) {
                    JsonElement r = l.isJsonObject() ? l.getAsJsonObject().get("rows") : l;
                    high += BuildPlan.times(l);
                    if (!(r instanceof JsonArray ra)) continue;
                    rows = Math.max(rows, ra.size());
                    for (JsonElement row : ra) if (row.isJsonPrimitive()) cols = Math.max(cols, row.getAsString().length());
                }
                long x = o.get(0).getAsLong(), y = o.get(1).getAsLong(), z = o.get(2).getAsLong();
                return new long[] {x, y, z, x + Math.max(0, cols - 1), y + Math.max(0, high - 1), z + Math.max(0, rows - 1)};
            }
        } catch (RuntimeException | RpcException e) {
            // Not numbers: the build refuses it anyway; no bounds for this op.
        }
        return null;
    }

    private static String xyz(long[] b, int from) {
        return b[from] + " " + b[from + 1] + " " + b[from + 2];
    }

    private static Object box2(JsonElement from, JsonElement to) {
        if (from instanceof JsonArray f && to instanceof JsonArray t && f.size() == 2 && t.size() == 2) {
            return new Fact("almighty.fact.box", word(f.get(0) + " " + f.get(1)), word(t.get(0) + " " + t.get(1)));
        }
        return "?";
    }

    /** A word from the call as shown: no formatting codes or line breaks, clipped. */
    static String word(String w) {
        return word(w, MAX_WORD);
    }

    static String word(String w, int max) {
        return PlainText.clip(PlainText.noControls(PlainText.noFormatting(w)).strip(), max);
    }
}
