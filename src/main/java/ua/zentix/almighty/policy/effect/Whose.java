package ua.zentix.almighty.policy.effect;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.OwnableEntity;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.platform.Mc;

import java.util.UUID;
import java.util.function.Predicate;

/**
 * Whose an entity is to whoever asks: {@code SELF}, the requester's own (themself, a pet of theirs, a vehicle they ride);
 * {@code OTHERS}, another player's (another player, their pet or vehicle, or a named mob: someone cared for it); or {@code
 * ENTITIES}, nobody's (mobs, items, the GM's bots, and a named mob summoned for the requester, {@link
 * ua.zentix.almighty.audit.Journal#summonedFor}). A command's targets and a bot's attack or use (G33) are read alike.
 *
 * @param id   of others: the player's, or the named mob's; else null
 * @param name of others: the player's, or the named mob's; else null
 */
public record Whose(EffectTable.Target target, UUID id, String name) {
    static final Whose SELF = new Whose(EffectTable.Target.SELF, null, null);
    static final Whose NOBODY = new Whose(EffectTable.Target.ENTITIES, null, null);

    /** {@code requester} null: nobody asked, so every player is someone else. {@code isBot}: the GM's bots, which are entities, not players. */
    public static Whose of(Entity e, UUID requester, Predicate<String> isBot) {
        if (e instanceof ServerPlayer p) {
            String name = Mc.name(p.getGameProfile());
            return isBot.test(name) ? NOBODY : player(p.getUUID(), name, requester);
        }
        if (e instanceof OwnableEntity o && Mc.ownerId(o) instanceof UUID owner) {
            MinecraftServer server = e.level().getServer();
            ServerPlayer online = server == null ? null : server.getPlayerList().getPlayer(owner);
            return player(owner, online == null ? owner.toString() : Mc.name(online.getGameProfile()), requester);
        }
        for (Entity rider : e.getPassengers()) {
            if (rider instanceof ServerPlayer p && !isBot.test(Mc.name(p.getGameProfile()))) {
                return player(p.getUUID(), Mc.name(p.getGameProfile()), requester);
            }
        }
        if (!e.hasCustomName()) return NOBODY;
        // Their own summon is a mob like an unnamed one, not SELF: claims and zones guard where it stands and goes.
        GmServer gm = e.level().getServer() == null ? null : GmServer.of(e.level().getServer());
        if (gm != null && gm.journal().summonedFor(e, requester)) return NOBODY;
        // A named mob is someone's (design 2.3): its owner is unknown, so it counts as another player's.
        return new Whose(EffectTable.Target.OTHERS, e.getUUID(), e.getCustomName().getString());
    }

    static Whose player(UUID id, String name, UUID requester) {
        return id.equals(requester) ? SELF : new Whose(EffectTable.Target.OTHERS, id, name);
    }

    public boolean others() {
        return target == EffectTable.Target.OTHERS;
    }
}
