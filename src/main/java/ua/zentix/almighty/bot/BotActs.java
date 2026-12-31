package ua.zentix.almighty.bot;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.TntBlock;
import net.minecraft.world.level.block.state.BlockState;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.feed.GmMessages;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.ContentLimits;
import ua.zentix.almighty.policy.Taken;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.OwnerAsks;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.policy.effect.Hazards;
import ua.zentix.almighty.policy.effect.EffectTable;
import ua.zentix.almighty.policy.effect.Whose;
import ua.zentix.almighty.scope.ScopePaths;
import ua.zentix.almighty.world.Dims;
import ua.zentix.almighty.world.Holds;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * What a bot does in the world, decided at the loader's event with the rights of whom it works for: the second decision
 * point beside the bridge's calls. Server thread.
 */
public final class BotActs {
    /** As the loaders' interaction events report it. */
    public enum Act { BREAK, PLACE, USE_BLOCK, USE_ITEM, ATTACK, USE_ENTITY }

    /** Items that set fire or light TNT (flint and steel, a fire charge; listed, not vanilla's creeper tag, which mods widen for creepers). */
    private static final TagKey<Item> LIGHTERS = itemTag("lighters");
    /** Items whose use sets down an explosive (an end crystal, a TNT minecart). */
    private static final TagKey<Item> EXPLOSIVE_ITEMS = itemTag("explosive");
    /** Items whose use on a block changes it (bone meal grows, axes strip, hoes till, shovels make paths). */
    private static final TagKey<Item> CHANGES_BLOCKS = itemTag("changes_blocks");

    private final GmServer gm;
    private final Bots bots;
    /** When each bot's requester was last told of a refused act. */
    private final Map<String, Long> told = new HashMap<>();

    BotActs(GmServer gm, Bots bots) {
        this.gm = gm;
        this.bots = bots;
    }

    private static TagKey<Item> itemTag(String path) {
        return TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath(Almighty.ID, path));
    }

    /**
     * A bot's break, place, use or attack, decided with the driving subject's rights (the running program's requester
     * capped by its agent's ceiling, else the agent unasked at its floor; a bot the console or an in-process caller drives,
     * the owner's): its effect kind at that place in the rights table (zones as where), the build zones, and the claims the
     * requester may build in (unasked: unclaimed only). Refused: the event is cancelled, the bot's inbox says why. Null for
     * players and allowed acts.
     */
    public String refusal(ServerPlayer player, Act act, ServerLevel level, BlockPos pos, Entity target) {
        return refusal(player, act, level, pos, target, act != Act.ATTACK || !(target instanceof LivingEntity));
    }

    /** {@code counted}: whether the act counts as its kind here (a blow on the living counts as the damage it does, {@link #damageRefusal}, once). */
    private String refusal(ServerPlayer player, Act act, ServerLevel level, BlockPos pos, Entity target, boolean counted) {
        Bot bot = bots.of(player);
        if (bot == null) return null;
        String agent = bot.agent();
        // The console's and in-process callers' programs act with the owner's rights.
        if (agent == null || Agents.RESERVED.equals(agent)) return null;
        UUID requester = bot.requester();
        ItemStack held = player.getMainHandItem();
        String kind = kind(act, held, level, pos, target, requester);
        String dim = Dims.id(level);
        int[] at = {pos.getX(), pos.getY(), pos.getZ()};
        // Whose work it is: the mind whose program runs (the first listed), as the requester and agent above are its.
        String mind = mind(bot);
        // Zones denying bots hold for every act there; zones denying build for what touches blocks (an item's use can pour or place).
        java.util.Set<String> dropped = gm.gate().dropped(mind);
        // TNT set down is a block too, as a command placing it is.
        String gone = kind == null ? null : dropped.contains(kind) ? kind : act == Act.PLACE && dropped.contains("blocks") ? "blocks" : null;
        String why = gone != null ? ua.zentix.almighty.policy.effect.EffectDecisions.droppedWords(gone) : gm.gate().actorRefusal(agent, requester, kind, Node.BOTS, dim, at);
        if (why == null && kind != null && asksOwner(act, kind, player, held)) why = gm.gate().unrestorableRefusal(agent, requester, kind);
        if (why == null && act != Act.ATTACK && act != Act.USE_ENTITY) why = gm.gate().actorRefusal(agent, requester, null, Node.BUILD, dim, at);
        boolean owner = gm.gate().role(agent, requester) == Role.OWNER;
        // Inside another request's hold, as a build there would be (409 busy).
        if (why == null && !owner && (act == Act.BREAK || act == Act.PLACE) && gm.consistency() != null) {
            why = gm.consistency().heldAgainst(Holds.owner(mind, requester, agent), dim, pos);
        }
        if (why == null) why = gm.claimRights().refusal(gm.gate().subject(agent, requester), requester, level, at[0], at[2], at[0], at[2]);
        if (why == null && !owner) why = charge(agent, requester, act, kind, held, counted);
        if (why != null) refused(bot, act.name().toLowerCase(Locale.ROOT) + " at " + at[0] + " " + at[1] + " " + at[2], why, requester);
        return why;
    }

    /** The mind whose program drives the bot, else whose the bot is; null: none. */
    static String mind(Bot bot) {
        Map<String, String> programs = new LinkedHashMap<>();
        bot.programs(programs);
        return ScopePaths.mind(programs.isEmpty() ? bot.scope : programs.values().iterator().next());
    }

    /** The effect kind of an act; null for play. */
    private String kind(Act act, ItemStack held, ServerLevel level, BlockPos pos, Entity target, UUID requester) {
        return switch (act) {
            case BREAK -> "blocks";
            // Placing TNT is an explosion waiting for a spark, not plain building.
            case PLACE -> explosivePlacement(held, level.getBlockState(pos)) ? "world.explosive" : "blocks";
            // Whose the target is, read as the effect reader reads a command's targets: another player, their pet or vehicle,
            // or a named mob is someone's. Hitting it is what `damage` does to others, using it (mounting someone's horse)
            // what `ride` does; mobs, bots and the requester's own are play. Hitting what explodes (an end crystal) sets it off.
            case ATTACK, USE_ENTITY -> {
                if (target == null) yield null;
                if (act == Act.ATTACK && BuiltInRegistries.ENTITY_TYPE.wrapAsHolder(target.getType()).is(Hazards.EXPLOSIVE)) yield "world.explosive";
                yield Whose.of(target, requester, bots::isBotName).others() ? othersKind(act == Act.ATTACK ? "damage" : "ride") : null;
            }
            // By what it does: lighting TNT is an explosion; pouring, setting fire and the like change blocks; eating, drawing
            // a bow and the rest are play (a projectile's hit on someone is decided where it lands, damageRefusal).
            case USE_ITEM, USE_BLOCK -> {
                BlockState on = level.getBlockState(pos);
                yield act == Act.USE_BLOCK && Mc.explodesWhenUsed(level, pos, on) ? "world.explosive" : useKind(held, on);
            }
        };
    }

    /**
     * Whether an owner decides first below the owner's rights, since undo cannot bring it back: harm to another player or
     * what is theirs, and what spreads on its own, as a command's ({@code Effect.spreads}): an explosive lit, placed or set
     * off, fire set, a fluid poured. The event cannot wait for an answer, so the act is refused, saying so.
     */
    private boolean asksOwner(Act act, String kind, ServerPlayer player, ItemStack held) {
        if (kind.equals("world.explosive")) return true;
        if ((act == Act.USE_ITEM || act == Act.USE_BLOCK) && kind.equals("blocks") && useSpreads(held)) return true;
        // Mounting someone's entity with empty hands, not sneaking, is a visit, as a command's ride onto it is
        // (Effect.visit): it changes nothing of theirs. Any other use (a bucket, a lead, a name tag, shears, a dye, opening
        // its chest) may take or change it for good.
        boolean mounts = act == Act.USE_ENTITY && held.isEmpty() && player.getOffhandItem().isEmpty() && !player.isShiftKeyDown();
        return kind.startsWith("others.") && !mounts && gm.effects().table().undoable(kind) == EffectTable.Undoable.NONE;
    }

    /**
     * What an act places or sets off is charged as a command placing it is (the hourly block quota, the owner's blocks and
     * explosives limits; all or nothing), so a bot is never a way around how much. An explosion is charged once, when it is
     * set off: placing TNT or a crystal is a block or an item, not yet a blast. The crystal is named rather than the item
     * tag: a TNT minecart set down stays charged as a blast.
     */
    private String charge(String agent, UUID requester, Act act, String kind, ItemStack held, boolean counted) {
        boolean blast = "world.explosive".equals(kind) && act != Act.PLACE && !(act == Act.USE_BLOCK && held.getItem() == Items.END_CRYSTAL);
        try {
            gm.charges().charge(agent, requester, Taken.once("world.explosive".equals(kind) ? blast ? kind : null : counted ? kind : null,
                    new ContentLimits.Amounts(0, act == Act.PLACE ? 1 : 0, 0), blast ? 1 : 0));
            return null;
        } catch (RpcException e) {
            return e.getMessage();
        }
    }

    /** The block a bot places (in hand, or already where it lands) is an explosive one. */
    public static boolean explosivePlacement(ItemStack held, BlockState at) {
        return at.is(Hazards.EXPLOSIVE_BLOCK) || held.getItem() instanceof BlockItem b && b.getBlock().defaultBlockState().is(Hazards.EXPLOSIVE_BLOCK);
    }

    /**
     * What using the held item on a block does, as a kind: lighting TNT ({@code #almighty:lighters} on it) or an item in
     * {@code #almighty:explosive} is {@code world.explosive}; a bucket, a lighter or an item in
     * {@code #almighty:changes_blocks} is {@code blocks}; anything else (food, a bow being drawn) null, play. A bed or
     * anchor that explodes is decided by the block ({@link Mc#explodesWhenUsed}). Buckets are read by class, not a tag:
     * every fluid's bucket (a mod's too) is one, and a tag would have to list each.
     */
    public static String useKind(ItemStack held, BlockState on) {
        boolean lighter = held.is(LIGHTERS);
        if (lighter && on.getBlock() instanceof TntBlock || held.is(EXPLOSIVE_ITEMS)) return "world.explosive";
        return lighter || held.getItem() instanceof BucketItem || held.is(CHANGES_BLOCKS) ? "blocks" : null;
    }

    /**
     * Whether a use with {@code held} ({@link #useKind}'s {@code blocks}) sets down what changes the world on later ticks
     * by itself, as a command placing it does ({@code Hazards.spreads}): fire from a lighter, a fluid from a full
     * bucket (lava, water, a fish's). Undo cannot take back its spread or flow.
     */
    public static boolean useSpreads(ItemStack held) {
        return held.is(LIGHTERS) || held.getItem() instanceof BucketItem && held.getItem() != Items.BUCKET;
    }

    /**
     * Damage a bot deals, directly or by what it shot, threw or lit (its arrows, potions, TNT it lit), decided as its attack
     * on that target is. Null to let it through. From the loaders' damage events.
     */
    public String damageRefusal(LivingEntity victim, DamageSource source) {
        if (!(source.getEntity() instanceof ServerPlayer by) || by == victim || !(victim.level() instanceof ServerLevel level)) return null;
        return refusal(by, Act.ATTACK, level, victim.blockPosition(), victim, true);
    }

    /**
     * A refused act: the bot's inbox holds why and who can allow it, as a refused call's 403 says, and the player the bot
     * works for hears that plain line once a minute per bot.
     */
    void refused(Bot bot, String act, String why, UUID requester) {
        String plain = OwnerAsks.plain(why, Nodes.deciders(Role.OWNER, requester));
        bot.refused(act, plain);
        if (requester == null) return;
        long now = System.currentTimeMillis();
        Long last = told.get(bot.name());
        if (last != null && now - last < 60_000) return;
        ServerPlayer p = Logins.player(gm.server(), requester);
        if (p == null) return;
        told.put(bot.name(), now);
        GmMessages.tell(p, "almighty.bot.refused", bot.name(), plain);
    }

    /** The kind the effect tables give command {@code literal} aimed at another player ({@code damage}, {@code ride}). */
    private String othersKind(String literal) {
        var m = gm.effects().table().lookup(List.of(literal));
        String kind = m == null ? null : m.entry().kind(EffectTable.Target.OTHERS);
        return kind != null ? kind : literal.equals("damage") ? "others.harm" : "others.move";
    }
}
