package ua.zentix.almighty.policy.effect;

import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.CommandWalk;
import ua.zentix.almighty.policy.Confirmations;
import ua.zentix.almighty.policy.Profiles;
import ua.zentix.almighty.policy.Role;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * The effect reader on one server (feedback F4): the effect tables (re-read when {@code /reload} replaces the data),
 * the effects of a call's commands and the allowance a call runs with in a profile. Every world decides by effect on
 * one path (ADR-4; the shadow log beside v1's answers went with E1.6). Server thread.
 */
public final class Effects {
    private static final Logger LOG = LogUtils.getLogger();
    /** The template a world on {@code legacy} is offered (F17) and whose answers the migration's audit lines give. */
    public static final String MIGRATION_TEMPLATE = "survival-friends";
    /** A call with more commands than this is not read a second time (strike windows, the migration's line). */
    public static final int MAX_READ_COMMANDS = 100;

    private final MinecraftServer server;
    private final Predicate<String> isBot;
    private final java.nio.file.Path ownerDir;
    private Object seen;
    private String ownerSeen = "";
    private EffectTable table = EffectTable.EMPTY;
    private List<String> errors = List.of();

    public Effects(MinecraftServer server, Predicate<String> isBot, java.nio.file.Path ownerDir) {
        this.server = server;
        this.isBot = isBot;
        this.ownerDir = ownerDir;
    }

    /** The tables of the server's current data and the owner's files (read again after {@code /reload} or an edit). */
    public EffectTable table() {
        var resources = server.getResourceManager();
        String owner = ownerSignature();
        if (resources != seen || !owner.equals(ownerSeen)) {
            ownerSeen = owner;
            List<String> errs = new ArrayList<>();
            table = EffectTable.fromDataAndOwner(resources, ownerDir, errs);
            errors = List.copyOf(errs);
            errs.forEach(e -> LOG.warn("Almighty effects: {}", e));
            seen = resources;
        }
        return table;
    }

    /** Where the owner's own effect files live ({@code config/almighty/effects/}). */
    public java.nio.file.Path ownerDir() {
        return ownerDir;
    }

    private long ownerCheckedAt;
    private String ownerSignature = "";

    /**
     * The owner's files as names, sizes and times, listed at most every 2 seconds (the server thread decides with the
     * table per call and per function line): an edit is read within 2 seconds.
     */
    private String ownerSignature() {
        long now = System.currentTimeMillis();
        if (now - ownerCheckedAt < 2000 && ownerCheckedAt != 0) return ownerSignature;
        ownerCheckedAt = now;
        ownerSignature = listOwnerFiles();
        return ownerSignature;
    }

    /** Read the owner's files again on the next call (after writing one). */
    public void reread() {
        ownerCheckedAt = 0;
    }

    private String listOwnerFiles() {
        StringBuilder b = new StringBuilder();
        for (java.nio.file.Path f : EffectTable.ownerFiles(ownerDir)) {
            try {
                b.append(f.getFileName()).append(':').append(java.nio.file.Files.size(f)).append(':')
                        .append(java.nio.file.Files.getLastModifiedTime(f).toMillis()).append(';');
            } catch (java.io.IOException e) {
                b.append(f.getFileName()).append(":?;");
            }
        }
        return b.toString();
    }

    public List<String> errors() {
        table();
        return errors;
    }

    /** The effects of a {@code command} or {@code function} call's commands, read with the source each will run with. */
    public List<Effect> read(CommandSourceStack source, List<String> commands, UUID requester) {
        List<Effect> out = new ArrayList<>();
        EffectTable t = table();
        for (String c : commands) {
            String line = c.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            out.add(EffectReader.read(server, source, line, requester, isBot, t));
        }
        return out;
    }

    /** The lowest permission level at which every command parses whole (0: any), with the source's own entity and place. */
    public int levelNeeded(CommandSourceStack source, List<String> commands) {
        var dispatcher = server.getCommands().getDispatcher();
        int max = 0;
        for (String c : commands) {
            String line = c.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String text = line.startsWith("/") ? line.substring(1) : line;
            for (int l = 0; l <= 4; l++) {
                if (CommandWalk.complete(dispatcher.parse(text, Mc.withLevel(source, l)))) {
                    max = Math.max(max, l);
                    break;
                }
            }
        }
        return max;
    }

    /**
     * The allowance of a call: {@code role} (the requester's role under the ceiling, or the agent's floor unasked) in
     * {@code profile}, with the requester's own op level and the agent ceiling's level.
     */
    public static Decide.Allowance allowance(Profiles.Profile profile, Role role, int opLevel, Role ceiling, int levelNeeded) {
        return allowance(profile, role, opLevel, ceiling, levelNeeded, Set.of());
    }

    /**
     * {@code granted}: effect kinds the owner gave to this role by answering an ask (F10, {@code Roles.effectKinds}),
     * added to the profile's.
     */
    public static Decide.Allowance allowance(Profiles.Profile profile, Role role, int opLevel, Role ceiling, int levelNeeded,
                                             Set<String> granted) {
        boolean owner = role == Role.OWNER;
        Set<String> kinds = owner ? Set.copyOf(EffectTable.KINDS) : Set.copyOf(profile.kinds(role.id()));
        if (!owner && !granted.isEmpty()) {
            Set<String> more = new java.util.HashSet<>(kinds);
            more.addAll(granted);
            kinds = Set.copyOf(more);
        }
        if (kinds.contains("*")) {
            // Every kind (singleplayer's player): as the owner.
            kinds = Set.copyOf(EffectTable.KINDS);
            owner = true;
        }
        int max = owner ? 4 : 0;
        if (!owner) {
            for (Role r : Role.values()) {
                var k = profile.roles().get(r.id());
                if (k != null && role.atLeast(r)) max = Math.max(max, k.maxLevel());
            }
        }
        return new Decide.Allowance(profile.name(), role.id(), owner, kinds, max, opLevel, ceiling.commandLevel(), levelNeeded,
                profile.resetQuestion(), profile.compat().modsAtRoleLevel());
    }

    /**
     * {@link #allowance} for a requesting player (F15, precedence): the deny list and content limits come first (not
     * here; no node lifts them), then a permission plugin's explicit {@code almighty.kind.<kind>} (false wins), then
     * the kinds the owner gave the role ({@code granted}, F10) and the profile's kinds at the player's role; the plugin's
     * {@code almighty.max_level} replaces the role's. Both stay under the agent's ceiling: kinds the ceiling's role
     * lacks in the profile are dropped, and the level is capped by {@code power()}.
     */
    public static Decide.Allowance allowance(Profiles.Profile profile, Role role, int opLevel, Role ceiling, int levelNeeded, Set<String> granted,
                                             java.util.UUID player) {
        Decide.Allowance a = allowance(profile, role, opLevel, ceiling, levelNeeded, granted);
        if (a.owner() || player == null) return a;
        Set<String> kinds = new java.util.LinkedHashSet<>(ua.zentix.almighty.policy.Nodes.kinds(player, a.kinds()));
        if (ceiling != Role.OWNER) {
            Decide.Allowance cap = allowance(profile, ceiling, 0, ceiling, 0, granted);
            if (!cap.owner()) kinds.retainAll(cap.kinds());
        }
        Integer max = ua.zentix.almighty.policy.Nodes.maxLevel(player);
        return new Decide.Allowance(a.profile(), a.role(), false, Set.copyOf(kinds), max == null ? a.maxLevel() : max, a.opLevel(),
                a.ceilingLevel(), a.levelNeeded(), a.resetQuestion(), a.modsAtRoleLevel());
    }

    /**
     * The allowance from the rights table (E2.2, ADR-1): the kinds the subject holds (its rows, a permission plugin's
     * values for its player, capped by the agent's ceiling), the role's {@code max_level} or the plugin's, and whether a
     * reset asks an owner (an ask row). A role the profile gives every kind ({@code *}, singleplayer's player) acts as
     * the owner. {@code s}'s player is null where nobody asked (the agent at its floor). What is not a right comes from
     * the profile ({@code Profiles.Compat}).
     */
    public static Decide.Allowance allowance(ua.zentix.almighty.policy.rights.RightsTable t, Profiles.Profile profile,
                                             ua.zentix.almighty.policy.rights.RightsTable.Subject s, int levelNeeded, long now) {
        // "*" is the role's own row, never a plugin's, and never capped (as the owner is not).
        var role = new ua.zentix.almighty.policy.rights.RightsTable.Subject(s.role(), null, s.verified(), s.agent(), s.ceiling(), s.opLevel());
        boolean owner = s.role() == Role.OWNER || t.own(role, "*", null, now);
        Set<String> kinds;
        int max;
        if (owner) {
            kinds = Set.copyOf(EffectTable.KINDS);
            max = 4;
        } else {
            Set<String> held = new java.util.LinkedHashSet<>();
            for (String k : EffectTable.KINDS) if (t.holds(s, k, null, now)) held.add(k);
            kinds = Set.copyOf(held);
            var level = t.limits(s, Set.of("*"), null, now).get("level");
            max = level == null ? 0 : (int) level.n();
        }
        // Whether a reset asks: the ask row the subject meets, held or not (Decide asks only once the kind is held).
        boolean reset = t.asks(s, Effect.RESET, ua.zentix.almighty.policy.rights.RightsTable.Ask.ON_ALLOW, null, now).contains("owner");
        return new Decide.Allowance(profile.name(), s.role().id(), owner, kinds, max, s.opLevel(), s.ceiling().commandLevel(), levelNeeded,
                reset, profile.compat().modsAtRoleLevel());
    }

    /** The template the migration offer's numbers come from: the world's, or the friends template while it is on legacy (F17). */
    public static Profiles.Profile migrationTemplate(Profiles.Loaded profiles) {
        Profiles.Profile active = profiles.active();
        if (!active.name().equals(Profiles.LEGACY)) return active;
        Profiles.Profile friends = profiles.all().get(MIGRATION_TEMPLATE);
        return friends != null ? friends : active;
    }

    /**
     * The owner's {@code [safety] confirm_first} or {@code ask_admin} entry a call's effects meet, or null (ADR-4, E1.5): an effect kind it
     * has (its kind or one beside it), or, as owners wrote it before kinds, the name of a command it runs (the literal
     * path's first word with aliases resolved, or any command of the line as typed, under {@code execute} too). {@code Policy} warns about such names.
     */
    public static String listed(Set<String> first, List<Effect> effects) {
        if (first.isEmpty()) return null;
        for (Effect e : effects) {
            if (e.kind() != null && first.contains(e.kind())) return e.kind();
            for (String k : e.also()) if (first.contains(k)) return k;
            if (!e.path().isEmpty() && first.contains(e.path().get(0))) return e.path().get(0);
            // Every command the line runs as typed, an execute chain's too (execute as @s run tp …: tp).
            JsonObject one = new JsonObject();
            one.addProperty("commands", e.command());
            for (String typed : Confirmations.kinds("command", one)) if (first.contains(typed)) return typed;
        }
        return null;
    }

    /** A player's role and op level for {@code check} (an online player, or the role ladder offline). */
    public static int opLevel(MinecraftServer server, ServerPlayer p) {
        return p == null ? 0 : Mc.opLevel(server, p.getGameProfile());
    }
}
