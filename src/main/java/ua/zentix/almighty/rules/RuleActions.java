package ua.zentix.almighty.rules;

import ua.zentix.almighty.policy.rights.RightsTable;
import ua.zentix.almighty.policy.Identity;
import java.util.Set;
import java.util.List;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.GameEvents;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Gate.Actor;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.stream.Streams;
import ua.zentix.almighty.stream.Words;

import java.util.UUID;

/**
 * What a declarative rule does in the world, checked as its creator ({@link Guard}): telling a stopped player, handing
 * events and people's lines to minds, saying, writing files, recording its writes in the rule's change, and the
 * creator's rights for cancel, say, command, deliver, file and what a rule may read of the streams.
 */
public final class RuleActions implements Guard {
    /** A note's event fields beyond this many characters go as a short summary (a mind reads the rest with events). */
    static final int MAX_EVENT_CHARS = 4000;

    private final GmServer gm;
    /** Whether the GM host is connected to take people's lines; null: the host agent's presence on the bridge. */
    private volatile java.util.function.BooleanSupplier hostPresent;

    private final RuleCalls calls;

    public RuleActions(GmServer gm) {
        this.gm = gm;
        this.calls = new RuleCalls(gm);
    }

    @Override
    public ua.zentix.almighty.flow.Run.Doing call(Declarative.Creator c, String rule, String tool, JsonObject args) throws RpcException {
        return calls.start(c, rule, tool, args);
    }

    /** Server stop. */
    public void stop() {
        calls.stop();
    }

    /**
     * Whether a host takes people's lines now (GameTest: no bridge, counted as present); a test may say there is none,
     * {@code null} goes back to the host agent's presence.
     */
    public void hostPresent(java.util.function.BooleanSupplier present) {
        this.hostPresent = present;
    }

    private boolean hostPresent() {
        java.util.function.BooleanSupplier p = hostPresent;
        return p != null ? p.getAsBoolean() : gm.inbox() == null || gm.inbox().present(gm.minds().hostAgent());
    }

    /** When each player was last told that a rule stopped them (player and rule), at most once a minute. */
    private final java.util.Map<String, Long> canceledTold = new java.util.concurrent.ConcurrentHashMap<>();

    /** Whether {@code player} was told within the minute that rule {@code rule} stopped them (tests). */
    public boolean toldCanceled(UUID player, String rule) {
        return canceledTold.containsKey(player + "\u0000" + rule);
    }

    /**
     * The player a rule stopped hears which rule and whose, at most once a minute per rule; when the
     * rule did something else in place of their act, that it did ({@code instead}).
     */
    @Override
    public void canceled(Declarative.Creator c, Object event, String rule, boolean instead) {
        if (!ua.zentix.almighty.platform.Platform.present()) return;
        var who = ua.zentix.almighty.platform.Platform.get().events().player(event);
        if (!(who instanceof net.minecraft.server.level.ServerPlayer p) || gm.bots().of(p) != null) return;
        long now = System.currentTimeMillis();
        String key = p.getUUID() + "\u0000" + rule;
        Long last = canceledTold.get(key);
        if (last != null && now - last < 60_000) return;
        canceledTold.put(key, now);
        if (canceledTold.size() > 4096) canceledTold.entrySet().removeIf(e -> now - e.getValue() >= 60_000);
        p.sendSystemMessage(ua.zentix.almighty.feed.GmMessages.get(instead ? "almighty.rule.instead" : "almighty.rule.canceled",
                ua.zentix.almighty.feed.GmMessages.language(p), rule, c.describe()));
    }

    /** {@code mind/companion-<p>} of the person's own name is their own companion, by whom they are ({@code Minds#companionOf}). */
    @Override
    public String taker(String mind, UUID person, String name) {
        return mind.equals(ua.zentix.almighty.mind.Minds.companionName(name)) ? gm.minds().companionOf(person, name) : mind;
    }

    /**
     * A claimed line goes to the mind as the person's own line (origin human, their ticket held while the mind may
     * act for them); the owner's default route opens the person's companion the first time ({@code Minds#companion}).
     * Any other fire is a note on {@code mind/<m>} (origin note, the rule as its source) with the event's fields; a note
     * from a rule a person's request made lets the mind act {@code for} them, capped by their rights.
     */
    @Override
    public String deliver(Declarative.Creator c, String rule, String mind, String note, JsonObject fields, LineClaims.Line line) throws RpcException {
        if (line != null) {
            if (!hostPresent()) {
                throw RpcException.unavailable("No game master host is connected to take the line").detail(NOBODY, new com.google.gson.JsonPrimitive("host"));
            }
            boolean theirs = mind.equals(gm.minds().companionOf(line.person(), line.name()));
            if (!theirs && !gm.minds().isLive(mind)) throw RpcException.notFound("No live mind " + mind);
            if (theirs) {
                try {
                    gm.minds().companion(line.person(), line.name());
                } catch (RpcException e) {
                    throw e.detail(NOBODY, new com.google.gson.JsonPrimitive("mind"));
                }
            }
            JsonObject around = gm.lines().place(line, mind);
            com.google.gson.JsonArray chat = gm.lines().chat(line, mind);
            if (!chat.isEmpty()) {
                if (around == null) around = new JsonObject();
                around.add("chat", chat);
            }
            String d = gm.minds().line(mind, line.person(), line.name(), line.seq(), line.ticket(), line.text(), line.via(), around,
                    gm.lines().touching(line.person(), line.name(), mind));
            if (d == null) throw RpcException.notFound("No live mind " + mind);
            return d;
        }
        if (!owner(c) && !gm.gate().holds(c.agent(), c.player(), Node.SPEAK_REPLY, c.mind())) {
            throw new RpcException(403, "policy", c.describe() + " may not " + Node.SPEAK_REPLY.description());
        }
        if (!gm.minds().isLive(mind)) open(c, mind, fields);
        JsonObject e = new JsonObject();
        e.addProperty("type", "note");
        e.addProperty("origin", "note");
        e.addProperty("rule", rule);
        e.addProperty("text", note != null ? note : "rule " + rule + " fired");
        java.util.List<Actor> by = noteBy(c, fields);
        if (fields != null) {
            fields = Words.shown(fields);
            if (fields.get("meta") instanceof JsonObject meta && meta.has("ids")) {
                // A file's readers by name, as a read tells them: whom each stands for is the access check's.
                fields = fields.deepCopy();
                fields.getAsJsonObject("meta").remove("ids");
            }
            // The rule's maker may see players: a rule that hears a record asks that (reads).
            if (ua.zentix.almighty.platform.JsonFields.string(fields, "stream") instanceof String s && s.startsWith("seen/")) fields = ua.zentix.almighty.diagnose.Seen.shown(fields.deepCopy(), true);
            String all = fields.toString();
            if (all.length() <= MAX_EVENT_CHARS) e.add("event", fields);
            else {
                JsonObject brief = new JsonObject();
                for (String k : new String[]{"seq", "stream", "type", "player", "uuid"}) if (fields.has(k)) brief.add(k, fields.get(k));
                brief.addProperty("cut", all.length());
                e.add("event", brief);
            }
        }
        if (c.player() != null) e.addProperty("for", c.name());
        return "d" + gm.minds().note(mind, Streams.Source.rule(rule), e, by, true);
    }

    /**
     * Opens the companion a note is for, as the person's own line would and under the same limits: a host is there, the
     * game master hears the person, and {@code Minds#companion}'s own. The creator's companion, or, for the owner's rule, that of the player
     * the event is about (never a bot's): nobody else's rule sets a model to work for a person. Any other mind that is not live is refused.
     */
    private void open(Declarative.Creator c, String mind, JsonObject fields) throws RpcException {
        UUID person = c.player();
        String name = c.name();
        if (person == null || !mind.equals(gm.minds().companionOf(person, name))) {
            person = null;
            name = ua.zentix.almighty.platform.JsonFields.string(fields, "player");
            String id = ua.zentix.almighty.platform.JsonFields.string(fields, "uuid");
            if (owner(c) && name != null && id != null) {
                try {
                    person = UUID.fromString(id);
                } catch (IllegalArgumentException notAPlayer) {
                    // An event about something else that has a uuid.
                }
            }
            if (person != null && (person.equals(ua.zentix.almighty.bot.Bots.uuid(name)) || !mind.equals(gm.minds().companionOf(person, name)))) person = null;
        }
        if (person == null) throw RpcException.notFound("No live mind " + mind + " (mind list shows them)");
        if (!hostPresent()) throw RpcException.unavailable("No game master host is connected to open " + mind).detail(NOBODY, new com.google.gson.JsonPrimitive("host"));
        if (!ua.zentix.almighty.policy.Nodes.covers(person, ua.zentix.almighty.policy.Nodes.policy().floor(gm.minds().hostAgent()))) {
            // Away, and the permission plugin has not answered for them yet (#693): this fire is skipped, no error of the rule's.
            if (!ua.zentix.almighty.policy.Nodes.known(person)) {
                throw ua.zentix.almighty.act.Absent.away(name, "the permission plugin has not answered for them yet, so no companion opens for them");
            }
            throw new RpcException(403, "policy", "The game master does not hear " + name + " (its trust floor in policy.toml), so no companion opens for them");
        }
        try {
            gm.minds().companion(person, name);
        } catch (RpcException e) {
            throw e.detail(NOBODY, new com.google.gson.JsonPrimitive("mind"));
        }
    }

    @Override
    public java.util.List<Actor> authors(Declarative.Creator c) {
        // The server's own rule (the owner's, the console's) adds nobody: the mind's owner stands.
        if (c.agent() == null) return c.player() == null ? java.util.List.of() : java.util.List.of(new Actor(c.player(), c.name()));
        ua.zentix.almighty.mind.Minds.Caps caps = c.mind() == null ? null : gm.minds().caps(c.mind());
        String via = c.mind() != null ? caps == null ? null : caps.capAgent() : c.agent().equals(gm.minds().hostAgent()) ? null : c.agent();
        Actor maker = c.player() != null ? new Actor(c.player(), c.name()) : Actor.FLOOR;
        // As a note the mind or agent that made the rule writes itself (PersonLines#actors).
        return java.util.List.of(maker.through(via, caps == null ? java.util.Set.of() : caps.drop()));
    }

    /**
     * Whose authority a rule's note carries: its creator's (the rule is their code), and that of whoever's words the
     * event that fired it holds ({@link Words#of}). Words carry their speaker; a call that serves the note is bound by all of them.
     */
    private java.util.List<Actor> noteBy(Declarative.Creator c, JsonObject fields) {
        java.util.Set<Actor> by = new java.util.LinkedHashSet<>(authors(c));
        by.addAll(Words.of(fields));
        return java.util.List.copyOf(by);
    }

    /** How often each file was changed since the server started. */
    private final java.util.Map<String, Long> fileVersions = new java.util.concurrent.ConcurrentHashMap<>();

    /** A file was written, undone or purged through the file tree (any thread). */
    public void fileChanged(String path) {
        fileVersions.merge(path, 1L, Long::sum);
    }

    @Override
    public long fileVersion(String path) {
        return fileVersions.getOrDefault(path, 0L);
    }

    @Override
    public String read(Declarative.Creator c, String path) throws RpcException {
        String clean = ua.zentix.almighty.documents.FileTree.clean(path, false);
        if (ua.zentix.almighty.documents.FileTree.table(clean) || ua.zentix.almighty.documents.FileTree.live(clean)) {
            throw new RpcException(403, "policy", "A rule reads the game masters' files, not " + clean + " (the owner's tables, the catalog, the logs)");
        }
        JsonObject read = new JsonObject();
        read.addProperty("action", "read");
        read.addProperty("path", clean);
        try {
            return now(gm.fileTree().call(new ua.zentix.almighty.bridge.Args(read), gm.asker().of(c, owner(c)))).getAsJsonObject().get("text").getAsString();
        } catch (RpcException e) {
            if (e.status() == 404) return null;
            throw e;
        }
    }

    /** A file of the game masters' tree as the creator (its readers and writers decide), in the rule's change; not the owner's tables or the manual. */
    @Override
    public void file(Declarative.Creator c, String rule, String path, String mode, String text) throws RpcException {
        if (path.startsWith(Declarative.CLIENT)) {
            if (!mode.equals("text")) throw RpcException.badRequest(path + " is a program on clients: text {players?, code?, data?}");
            if (c.mind() != null && gm.minds().hidden(c.mind(), path)) throw RpcException.notFound("No " + path);
            ua.zentix.almighty.clients.ClientMethods.write(gm, c, path.substring(Declarative.CLIENT.length()), text);
            return;
        }
        String clean = ua.zentix.almighty.documents.FileTree.clean(path, false);
        if (Declarative.grants(clean) || ua.zentix.almighty.policy.Grants.isGrant(clean)) {
            throw new RpcException(403, "policy", "A rule never writes people's consent (" + clean + "): only their own click does");
        }
        if (ua.zentix.almighty.documents.FileTree.table(clean) || clean.startsWith("notes/") || clean.startsWith("catalog")) {
            throw new RpcException(403, "policy", "A rule writes the game masters' files, not " + clean + " (the owner's tables, the manual, the catalog)");
        }
        ua.zentix.almighty.documents.FileAccess.Who who = gm.asker().of(c, owner(c));
        JsonObject write = new JsonObject();
        write.addProperty("action", mode.equals("text") ? "write" : mode);
        write.addProperty("path", clean);
        if (mode.equals("edit")) write.add("set", com.google.gson.JsonParser.parseString(text));
        else write.addProperty("text", text);
        now(gm.fileTree().call(new ua.zentix.almighty.bridge.Args(write), who));
    }

    private static com.google.gson.JsonElement now(java.util.concurrent.CompletableFuture<com.google.gson.JsonElement> f) throws RpcException {
        if (!f.isDone()) throw RpcException.unavailable("the file tree did not answer at once");
        try {
            return f.join();
        } catch (java.util.concurrent.CompletionException e) {
            if (e.getCause() instanceof RpcException r) throw r;
            throw new RpcException(500, "io", String.valueOf(e.getCause()));
        }
    }

    /**
     * What a rule's creator may read: a person's line ({@code player/}) or what they were shown ({@code to/}, {@code seen/}) only
     * their own, or with {@code observe.lines}; a mind's inbox only that mind's; a file's change only if they may read
     * the file. The rest as {@code events} shows it to an agent.
     */
    @Override
    public boolean reads(Declarative.Creator c, JsonObject event, boolean claim) {
        String stream = event.get("stream").getAsString();
        String kind = stream.contains("/") ? stream.substring(0, stream.indexOf('/')) : stream;
        // What its mind dropped stays hidden whoever the mind's owner is.
        if (c.mind() != null && (kind.equals("client") && gm.minds().hidden(c.mind(), stream)
                || kind.equals("file") && gm.minds().hidden(c.mind(), stream.substring(5)))) return false;
        if (owner(c)) return true;
        return switch (kind) {
            // It says who is near them, and how far.
            case "seen" -> (c.player() != null && c.player().toString().equals(ua.zentix.almighty.platform.JsonFields.string(event, "uuid"))
                    || gm.gate().holds(c.agent(), c.player(), Node.OBSERVE_LINES, c.mind())) && gm.gate().holds(c.agent(), c.player(), Node.OBSERVE_PLAYERS, c.mind());
            case "player", "to" -> {
                String uuid = ua.zentix.almighty.platform.JsonFields.string(event, "uuid");
                yield c.player() != null && c.player().toString().equals(uuid)
                        || claim && kind.equals("player") && linesGranted(c, stream.substring(7))
                        || gm.gate().holds(c.agent(), c.player(), Node.OBSERVE_LINES, c.mind());
            }
            case "mind" -> c.mind() != null && stream.substring(5).equalsIgnoreCase(c.mind());
            case "file" -> {
                ua.zentix.almighty.documents.FileAccess.Meta meta = event.get("meta") instanceof JsonObject m
                        ? ua.zentix.almighty.documents.FileAccess.Meta.parse(m.toString()) : null;
                yield gm.fileTree().mayRead(gm.asker().of(c, false), stream.substring(5), meta);
            }
            // What a program on a client reported: whoever made it, and the player whose client it is.
            case "client" -> gm.clients().hears(c, stream.substring(7), ua.zentix.almighty.platform.JsonFields.string(event, "uuid"))
                    || gm.gate().holds(c.agent(), c.player(), Node.OBSERVE_LINES, c.mind());
            default -> true;
        };
    }

    @Override
    public JsonObject shown(Declarative.Creator c, JsonObject event) {
        if (owner(c) || !ua.zentix.almighty.stream.Words.anothers(event, c.agent(), c.player(), c.mind())) return event;
        JsonObject out = event.deepCopy();
        ua.zentix.almighty.stream.Words.strip(out);
        return out;
    }

    @Override
    public boolean linesGranted(Declarative.Creator c, String person) {
        ua.zentix.almighty.policy.Grants grants = gm.grants();
        if (grants == null || person == null || person.isEmpty() || person.contains("/")) return false;
        return grants.lines(person, ua.zentix.almighty.policy.Grants.acting(c.mind(), c.scope(), gm.minds()::scope), gm.minds()::openedAt);
    }

    /** Every fire, a script's included, writes into the rule's minute change. */
    @Override
    public <T> T recorded(Declarative.Creator c, String rule, java.util.function.Supplier<T> work) {
        return Journal.with(gm.ruleChanges().of(c, rule), work::get);
    }

    @Override
    public boolean owner(Declarative.Creator c) {
        return c.agent() == null || gm.gate().role(c.agent(), c.player(), c.mind()) == Role.OWNER;
    }

    @Override
    public String lacks(Declarative.Creator c, Node node) {
        return gm.gate().holds(c.agent(), c.player(), node, c.mind()) ? null : "no " + node.key() + " any more";
    }

    @Override
    public String kept(Declarative.Creator c) {
        return gm.gate().dropped(c.mind()).stream().anyMatch(ua.zentix.almighty.policy.effect.Kinds.DROPPABLE::contains) ? "its mind is kept from a kind of effect now" : null;
    }

    /** The event's place: a block event's position, else its entity's; null for an event without one (or no loader event). */
    private static GameEvents.Place place(Object e) {
        return e == null ? null : ua.zentix.almighty.platform.Platform.get().events().place(e);
    }

    @Override
    public String cancel(Declarative.Creator c, Object e) {
        if (owner(c)) return null;
        GameEvents.Place at = place(e);
        if (at == null) return lacks(c, Node.RULES_EVERYWHERE) == null ? null
                : "this event has no place in the world; a server-wide cancel needs " + Node.RULES_EVERYWHERE.key();
        if (!gm.gate().holds(c.agent(), c.player(), Node.BUILD, c.mind())) return c.describe() + " may not build";
        int[] p = {at.pos().getX(), at.pos().getY(), at.pos().getZ()};
        String zone = gm.gate().zoneDenies(gm.gate().role(c.agent(), c.player(), c.mind()), c.agent(), c.mind(), Node.BUILD,
                ua.zentix.almighty.world.Dims.id(at.level()), p, p);
        if (zone != null) return zone;
        return gm.claimRights().refusal(subject(c, gm.gate().role(c.agent(), c.player(), c.mind())), c.player(), at.level(), p[0], p[2], p[0], p[2]);
    }

    /**
     * Say's own path for a rule's deliveries: each line on its readers' {@code to/<p>} streams, the rule its
     * source. Below the owner each delivery needs {@code speak.reply} (a chat line to the creator themself, a note to a
     * mind) or {@code speak.all}, and the text the GM's own say check.
     */
    @Override
    public void say(Declarative.Creator c, String rule, JsonArray deliveries, JsonObject fields) throws RpcException {
        boolean owner = owner(c);
        JsonObject p = new JsonObject();
        p.add("deliveries", deliveries);
        var parsed = ua.zentix.almighty.act.Deliveries.parse(new ua.zentix.almighty.bridge.Args(p));
        if (!owner) {
            for (var d : parsed) {
                boolean all = Declarative.speaksToAll(d.to(), d.style(), c);
                Node node = all ? Node.SPEAK_ALL : Node.SPEAK_REPLY;
                if (!gm.gate().holds(c.agent(), c.player(), node, c.mind())) throw new RpcException(403, "policy", c.describe() + " may not " + node.description());
                if (d.text() != null) {
                    String forged = ua.zentix.almighty.policy.Forgery.text(d.text());
                    if (forged != null) throw new RpcException(403, "policy", "Rule text: " + forged);
                }
            }
        }
        ua.zentix.almighty.act.Deliveries.deliverAsRule(gm, p, parsed, Streams.Source.rule(rule), owner, noteBy(c, fields), c);
    }

    @Override
    public java.util.concurrent.CompletableFuture<?> waits(Declarative.Creator c, java.util.List<String> commands) {
        var names = ua.zentix.almighty.act.ProfileNames.waits(gm.server(), commands);
        if (names == null) return null;
        long since = gm.scopes().seq();
        return names.thenCompose(v -> gm.onMain(() -> {
            if (gm.scopes().stoppedSince(c.scope(), since)) throw ua.zentix.almighty.scope.Scopes.refusal(c.scope());
            return null;
        }));
    }

    /** Where a rule's commands run: the event's place, its player's, a stream event's own, else the world's spawn. */
    private GameEvents.Place where(Object e, JsonObject fields) throws RpcException {
        GameEvents.Place at = place(e);
        // A player event's commands run where the player stands (checked there); only a cancel ignores it.
        if (at == null && e != null) at = ua.zentix.almighty.platform.Platform.get().events().actor(e);
        if (at == null && fields != null && fields.has("x") && fields.has("y") && fields.has("z")) {
            // A stream event's place (a person's line says where they stood).
            net.minecraft.server.level.ServerLevel level = fields.has("dimension")
                    ? ua.zentix.almighty.world.Dims.level(gm.server(), fields.get("dimension").getAsString()) : gm.server().overworld();
            at = new GameEvents.Place(level, net.minecraft.core.BlockPos.containing(fields.get("x").getAsDouble(),
                    fields.get("y").getAsDouble(), fields.get("z").getAsDouble()));
        }
        return at != null ? at : new GameEvents.Place(gm.server().overworld(), Mc.spawnPos(gm.server().overworld()));
    }

    /** {@code at} at the level the creator may ask {@code conditions} at; refused when they may not ask that anywhere. */
    private net.minecraft.commands.CommandSourceStack asker(Declarative.Creator c, net.minecraft.commands.CommandSourceStack at, java.util.List<Asks.One> conditions) throws RpcException {
        Role role = askerRole(c);
        return role == Role.OWNER ? at : Mc.withLevel(at, gm.effectDecisions().decideQuestion(c, role, at, conditions.stream().anyMatch(Asks.One::others)));
    }

    private Role askerRole(Declarative.Creator c) {
        return c.agent() == null ? Role.OWNER : gm.gate().role(c.agent(), c.player(), c.mind());
    }

    /** Refused where the creator may not ask: zones and claims by the places a condition names; one that finds entities is asked where it stands. */
    private void asksHere(Declarative.Creator c, net.minecraft.commands.CommandSourceStack at, java.util.List<Asks.One> conditions) throws RpcException {
        Role role = askerRole(c);
        if (role == Role.OWNER) return;
        for (Asks.One one : conditions) gm.effectDecisions().places().rule(c, role, at, one.others() ? "execute if dimension minecraft:overworld" : one.text());
    }

    /** As the event's player ({@code @s}) at its place, decided as a command of the creator's. */
    @Override
    public boolean ask(Declarative.Creator c, Object e, String question) throws RpcException {
        GameEvents.Place at = where(e, null);
        var source = asking(at.level(), at.pos());
        java.util.List<Asks.One> conditions = Asks.conditions(source, question);
        var asker = asker(c, source, conditions);
        asksHere(c, asker, conditions);
        net.minecraft.world.entity.player.Player who = ua.zentix.almighty.platform.Platform.get().events().player(e);
        return Asks.hold(who == null ? asker : asker.withEntity(who).withRotation(who.getRotationVector()), Asks.ready(asker, conditions));
    }

    @Override
    public Asker asker(Declarative.Creator c, String question) throws RpcException {
        var world = gm.server().overworld();
        var source = asking(world, Mc.spawnPos(world));
        java.util.List<Asks.One> conditions = Asks.conditions(source, question);
        var asker = asker(c, source, conditions);
        java.util.List<Asks.Ready> ready = Asks.ready(asker, conditions);
        boolean each = conditions.stream().anyMatch(Asks.One::self);
        return new Asker() {
            @Override
            public boolean ofEach() {
                return each;
            }

            @Override
            public boolean is(net.minecraft.server.level.ServerPlayer who) throws RpcException {
                // Exactly where they stand: a box of half a block tells.
                var at = who == null ? asker : asker.withLevel((net.minecraft.server.level.ServerLevel) who.level()).withPosition(who.position())
                        .withEntity(who).withRotation(who.getRotationVector());
                asksHere(c, at, conditions);
                return Asks.hold(at, ready);
            }
        };
    }

    private net.minecraft.commands.CommandSourceStack asking(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos at) {
        return ua.zentix.almighty.act.CommandRunner.sourceFor(gm.server(), level, net.minecraft.world.phys.Vec3.atBottomCenterOf(at),
                ua.zentix.almighty.act.CommandRunner.As.GM).withSuppressedOutput();
    }

    /** What a new rule asks is read as it is made, so a slip or a right its creator lacks is said then; again as it is asked, with its fields filled. What to tell of one that could not be read whole, else null. */
    public String mayAsk(RuleSpec spec) throws RpcException {
        var source = asking(gm.server().overworld(), Mc.spawnPos(gm.server().overworld()));
        if (spec.trigger() instanceof Trigger.Becomes b) {
            // Of each player it is asked where they stand, not at the spawn.
            java.util.List<Asks.One> conditions = Asks.conditions(source, b.question());
            asker(spec.creator(), source, conditions);
            if (conditions.stream().noneMatch(Asks.One::self)) asksHere(spec.creator(), source, conditions);
        }
        String note = null;
        for (Declarative.Action a : spec.decl().then().questions()) {
            Asks.Shape shape = Declarative.hasFields(a.text()) ? Asks.shape(source, a.text()) : new Asks.Shape(Asks.conditions(source, a.text()), null);
            asker(spec.creator(), source, shape.conditions());
            asksHere(spec.creator(), source, shape.conditions());
            if (shape.note() != null) note = shape.note();
        }
        return note;
    }

    @Override
    public boolean command(Declarative.Creator c, Object e, JsonObject fields, String command, String rule) throws RpcException {
        GameEvents.Place at = where(e, fields);
        net.minecraft.server.level.ServerLevel level = at.level();
        net.minecraft.world.phys.Vec3 pos = net.minecraft.world.phys.Vec3.atBottomCenterOf(at.pos());
        Role role = c.agent() == null ? Role.OWNER : gm.gate().role(c.agent(), c.player(), c.mind());
        // A person's rule means the same whether they are here or away (#754, act/Absent): it runs as them, from where they
        // stand or left. Nobody's (the console's, a rule file, an agent unasked): as the GM, at the event's place. The
        // owner's at level 4; below the owner the decision by effect picks the level (decideRule).
        ua.zentix.almighty.act.CommandRunner.As as = gm.effectDecisions().who(c.player(), c.name(), java.util.List.of(command)).at(4);
        if (role == Role.OWNER) gm.effectDecisions().ownersLineOfRule(c, level, pos, command, as);
        if (role != Role.OWNER) {
            // By effect the filled command is decided as the creator's own request (allowance
            // by kind, the role's level under the ceiling, content limits), its zones and claims checked, its amounts
            // and owner limits charged; it runs at the decided level.
            ua.zentix.almighty.policy.effect.EffectDecisions.RuleDecision d = gm.effectDecisions().decideRule(c, role, level, pos, command, as);
            net.minecraft.commands.CommandSourceStack source = ua.zentix.almighty.act.CommandRunner.sourceFor(gm.server(), level, pos, d.as());
            gm.effectDecisions().places().rule(c, role, source, command);
            gm.effectDecisions().liveMobs().check(c.player(), c.agent(), d.effects(), source);
            gm.charges().charge(c.agent(), c.player(), d.takes());
            as = d.as();
        }
        ua.zentix.almighty.act.CommandRunner.As runs = as;
        // The rule's block writes are journaled like a call's, so `changes` lists them and
        // `undo {change}` reverts them. A change collects one rule's writes for up to a minute (a rule may
        // fire every tick; one change per fire would push agents' own changes out of the index).
        return Journal.with(gm.ruleChanges().of(c, rule), () -> ua.zentix.almighty.policy.Decisions.ranAny(
                ua.zentix.almighty.act.CommandRunner.runAs(gm.server(), level, pos, java.util.List.of(command), runs)));
    }

    /** A rule creator as the table's subject: their role under the agent's ceiling (the agent at its floor unasked). */
    public RightsTable.Subject subject(Declarative.Creator c,
                                                                          Role role) {
        return new RightsTable.Subject(role, c.player(),
                c.player() == null || Identity.verified(c.player()), c.agent(), gm.policies().current().ceiling(c.agent()), 0,
                Set.of(), List.of(), c.mind());
    }
}
