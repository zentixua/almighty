package ua.zentix.almighty.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.engine.utils.BlockStateInterface;
import ua.zentix.almighty.engine.utils.Sight;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * {@code cell}: this block, there, as a player does it. The bot looks at the cell, takes the item, finds out which clicks bring the block as
 * it is wanted ({@link Placing}), goes to a place from which one of them can be made ({@link Approach}), makes it and looks again. With
 * {@code air} it breaks what is there. It never breaks to place: what a bot does cannot be undone, and clearing is a step of its own.
 * Which cell, by whom and in what order is the game master's; the step knows nothing of a plan.
 *
 * <p>The game's own answer decides each click, asked once more with the look the bot really has: it comes to rest a little beside the place
 * it was sent to, which can turn a facing. Rights, claims and zones decide the click itself, as any click of a bot.
 */
final class Cell implements Steps.Walking {
    /** Questions to the game about what a click would place, a tick: about 4 microseconds each, so a quarter of a millisecond. */
    private static final int ASKS = 64;
    /** Places tried before it says that none will do. */
    private static final int PLACES = 4;
    /** Ticks a block that should be broken at once may stay. */
    private static final int STAYS = 20;
    /** Further clicks on one block: a cake's worth of layers. */
    private static final int CLICKS = 16;

    private final BlockPos cell;
    private final String text;
    private final boolean sprint;
    private final int maxTicks;

    private Level level;
    private BlockState want;
    private Set<Property<?>> named;
    private int ticks, places, clicks, held, stood;
    private boolean acted, moved, breaking;
    private Approach approach;
    /** The place it goes to; null: only near the cell. */
    private Sight sight;
    private Placing placing;
    private boolean known;
    /** Whether the clicks that do it are made sneaking: all are, unless only a click without brings it. */
    private boolean sneak = true;
    /** No place did for sneaking eyes: from here on it is done standing, on what does nothing when it is used. */
    private boolean upright;
    /** Holds that open something instead. */
    private final Set<BlockPos> barred = new HashSet<>();
    private final Set<BlockPos> not = new HashSet<>();
    /** What stood there at the first blow. */
    private BlockState first;

    private Cell(BlockPos cell, String text, boolean sprint, int maxTicks) {
        this.cell = cell;
        this.text = text;
        this.sprint = sprint;
        this.maxTicks = maxTicks;
    }

    static Cell parse(Args a) throws RpcException {
        int[] at = a.ints("cell", 3);
        String block = a.string("block");
        if (block.contains("{")) throw RpcException.badRequest("block: a block as in /setblock without data in braces: a hand cannot place that");
        return new Cell(new BlockPos(at[0], at[1], at[2]), block, a.bool("sprint", false), a.integer("max_ticks", 1200, 1, Steps.MAX_WAIT));
    }

    @Override
    public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
        if (level == null) begin(bot, p);
        if (p.isDeadOrDying()) return end(bot, p, out, "the bot died");
        if (p.level() != level) return end(bot, p, out, "the bot is in another dimension");
        if (++ticks > maxTicks) return end(bot, p, out, "not done within " + maxTicks + " ticks");
        if (bot.loading()) return false;
        if (approach != null) {
            String why = approach.tick(bot, p, sight);
            if (why == null) return false;
            approach = null;
            if (why.startsWith(Approach.NOWHERE) && rises(p)) return false;
            if (!why.isEmpty()) return end(bot, p, out, why);
        }
        if (cell.getY() < Mc.minBuildHeight(level) || cell.getY() >= Mc.maxBuildHeight(level)) return end(bot, p, out, "outside the world's height");
        if (!Approach.near(p, cell)) {
            if (moved) return end(bot, p, out, "the ground there does not load");
            moved = true;
            sight = null;
            approach = new Approach(Vec3.atCenterOf(cell), sprint, maxTicks - ticks);
            return false;
        }
        BlockState now = BlockStateInterface.ready(level, cell);
        // A client would click and be refused without a word.
        boolean done = now.is(want.getBlock()) && differs(now).isEmpty();
        if (!done && !Mc.level(p).mayInteract(p, cell)) {
            return occupied(bot, p, out, now, level.getWorldBorder().isWithinBounds(cell) ? "spawn protection keeps the bot off: an owner sets it in server.properties (spawn-protection)" : "the cell lies outside the world border");
        }
        return want.isAir() ? clear(bot, p, out, now) : place(bot, p, out, now);
    }

    private void begin(Bot bot, ServerPlayer p) {
        level = p.level();
        if (p.containerMenu != p.inventoryMenu) throw new Steps.Failed("a menu is open: close it first");
        try {
            var parsed = BlockStateParser.parseForBlock(level.registryAccess().lookupOrThrow(Registries.BLOCK), text, false);
            want = parsed.blockState();
            named = parsed.properties().keySet();
        } catch (CommandSyntaxException e) {
            throw new Steps.Failed("block: " + e.getMessage() + " (as in /setblock: minecraft:oak_stairs[facing=east], or air)");
        }
        if (!p.isPassenger()) bot.controls.steer(p, Set.of());
    }

    // Breaking.

    private boolean clear(Bot bot, ServerPlayer p, JsonObject out, BlockState now) {
        if (first != null && !now.is(first.getBlock())) {
            // What is left is told: a waterlogged block leaves its water.
            if (!now.isAir()) out.addProperty("is", BlockStateParser.serialize(now));
            return end(bot, p, out, null);
        }
        if (first == null) {
            if (now.isAir()) {
                out.addProperty("already", true);
                return end(bot, p, out, null);
            }
            if (now.getShape(level, cell).isEmpty()) return occupied(bot, p, out, now, now.getFluidState().isEmpty() ? "it cannot be clicked" : "a fluid is not broken: a bucket takes a source up, a block in its place drives it out");
            String why = unbreakable(p, now);
            if (why != null) return occupied(bot, p, out, now, why);
        }
        Steps.Target target = new Steps.Target(Vec3.atCenterOf(cell), cell, null, null, 0);
        JsonObject aim = new JsonObject();
        if (!Aim.at(bot, p, target, Aim.Click.ATTACK, aim)) {
            bot.controls.release(p, Controls.Key.ATTACK);
            breaking = false;
            return go(bot, p, out, Aim.spots(p, target), false, null, aim.get("ignored").getAsString());
        }
        // Mined over many ticks, a block is refused at its last blow, after this step's turn.
        if (!breaking) {
            if (clicked(bot)) return false;
            bot.cellAt = bot.ticks();
            bot.takeRefusal();
            breaking = true;
            bot.controls.steer(p, Set.of());
            first = now;
            bot.controls.press(p, Controls.Key.ATTACK, new JsonObject());
        }
        if (refused(bot, out)) return end(bot, p, out, "refused");
        BlockState then = BlockStateInterface.ready(level, cell);
        if (!then.is(first.getBlock())) return clear(bot, p, out, then);
        if (p.isCreative() && ++held > STAYS) return occupied(bot, p, out, then, "the game did not break it");
        return false;
    }

    /** Why no blow would ever break it, or null. */
    private String unbreakable(ServerPlayer p, BlockState now) {
        ItemStack hand = p.getMainHandItem();
        String with = BuiltInRegistries.ITEM.getKey(hand.getItem()).toString();
        //? if >=26.1 {
        /*boolean can = hand.canDestroyBlock(now, level, cell, p);
        *///?} else {
        boolean can = hand.getItem().canAttackBlock(now, level, cell, p);
        //?}
        if (!can) return "with " + with + " in hand nothing breaks in " + p.gameMode.getGameModeForPlayer().getName() + ": take another slot first";
        if (p.blockActionRestricted(level, cell, p.gameMode.getGameModeForPlayer())) return "the bot may not break it in " + p.gameMode.getGameModeForPlayer().getName();
        return !p.isCreative() && now.getDestroyProgress(p, level, cell) <= 0 ? "it cannot be broken outside creative" : null;
    }

    // Placing.

    private boolean place(Bot bot, ServerPlayer p, JsonObject out, BlockState now) {
        boolean there = now.is(want.getBlock());
        if (there && differs(now).isEmpty()) {
            if (!acted) out.addProperty("already", true);
            return end(bot, p, out, null);
        }
        if (want.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF) && want.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) return end(bot, p, out, "the upper half comes with the lower one: name the cell below");
        if (want.hasProperty(BlockStateProperties.BED_PART) && want.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD) return end(bot, p, out, "the head comes with the foot: name the foot's cell");
        if (!there && !now.canBeReplaced()) return occupied(bot, p, out, now, acted ? "the game made something else of it" : "the cell holds another block: break it first (block: air)");
        Item item = want.getBlock().asItem();
        if (!(item instanceof BlockItem)) return end(bot, p, out, "no item places " + BuiltInRegistries.BLOCK.getKey(want.getBlock()) + (want.getFluidState().isEmpty() ? "" : ": use a bucket"));
        if (!there && !acted && placing == null) {
            String falls = Placing.falls(p, cell, want, named);
            if (falls != null) return end(bot, p, out, falls);
        }
        if (!p.getMainHandItem().is(item) && !fetch(bot, p, out, item)) return true;
        List<Sight.Spot> further = List.of();
        if (there) {
            // The same block, not as wanted: does the game add to it (a second slab, a candle, a layer of snow)?
            sneak = !upright;
            further = clicks > CLICKS ? new ArrayList<>() : Placing.further(p, cell, now, want, named, sneak);
            boolean unseen = upright && further.removeIf(s -> !Placing.inert(p, s)) && further.isEmpty();
            if (sneak && further.isEmpty() && clicks <= CLICKS) {
                further = Placing.further(p, cell, now, want, named, false);
                if (!further.isEmpty()) sneak = false;
            }
            if (further.isEmpty()) {
                // What no click decides, as the game has it now.
                if (acted && placing != null && placing.fits(now)) {
                    JsonArray list = new JsonArray();
                    for (String name : differs(now)) list.add(name);
                    out.add("differs", list);
                    return end(bot, p, out, null);
                }
                return occupied(bot, p, out, now, unseen ? Approach.NOWHERE : acted ? "the game placed it otherwise" : "the block is there in another state, and no click changes that: break it first (block: air)");
            }
        }
        if (p.isPassenger()) sneak = false;
        if (!stands(bot, p)) return false;
        if (clicked(bot)) return false;
        if (there || known) return click(bot, p, out, now, there ? further : placing.clicks(sneak));
        if (placing == null) {
            // Mostly the bot is where it can do it: then no more need be asked than for its own looks.
            List<Sight.Spot> all = Placing.spots(p, cell, want.getBlock(), barred);
            Sight.Spot spot = here(p, all, now);
            if (spot != null) return press(bot, p, out, now, spot);
            placing = new Placing(p, cell, want, named, barred);
        }
        if (!placing.asked(p, ASKS)) return false;
        known = true;
        for (boolean way : new boolean[] {true, false}) {
            if (way && (upright || p.isPassenger()) || placing.clicks(way).isEmpty()) continue;
            sneak = way;
            return false;
        }
        if (upright) return end(bot, p, out, Approach.NOWHERE);
        if (placing.nothingToHold()) return end(bot, p, out, "nothing beside the cell to place it on");
        BlockState instead = placing.instead();
        if (instead != null) {
            out.addProperty("would_be", BlockStateParser.serialize(instead));
            return end(bot, p, out, "no click places it so");
        }
        String who = inside(p, want);
        return end(bot, p, out, who != null ? who : "it does not hold there: the game refuses every click");
    }

    /** One of these clicks, from here or from where it can be made. */
    private boolean click(Bot bot, ServerPlayer p, JsonObject out, BlockState now, List<Sight.Spot> spots) {
        Sight.Spot spot = here(p, spots, now);
        if (spot != null) return press(bot, p, out, now, spot);
        String who = inside(p, want);
        if (who != null && !who.equals(ITSELF)) return end(bot, p, out, who);
        return go(bot, p, out, spots, sneak, cell, who != null ? who : "it was not to be clicked from where the bot came to stand");
    }

    /** Whether there is more to try standing: crouching eyes are a third of a block lower. Not in flight, where the key lowers nobody. */
    private boolean rises(ServerPlayer p) {
        if (want.isAir() || !sneak || upright || sight == null || p.isPassenger() || FlyTo.flying(p)) return false;
        upright = true;
        sneak = false;
        sight = null;
        places = 0;
        not.clear();
        if (placing != null) {
            placing.standing(p);
            known = false;
        }
        return true;
    }

    /** The first of the points the crosshair gets to from here whose click the game answers as wanted; the bot looks at it. */
    private Sight.Spot here(ServerPlayer p, List<Sight.Spot> spots, BlockState now) {
        Vec3 eye = p.getEyePosition();
        double range = p.blockInteractionRange();
        for (Sight.Spot spot : spots) {
            Vec3 to = spot.at().subtract(eye);
            if (to.length() >= range || to.x * spot.face().getStepX() + to.y * spot.face().getStepY() + to.z * spot.face().getStepZ() >= 0) continue;
            Steps.lookAt(p, spot.at());
            if (!(Controls.pick(p) instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(spot.on()) || hit.getDirection() != spot.face()) continue;
            BlockState then = Placing.outcome(p, cell, hit, p.getYRot(), p.getXRot(), sneak);
            if (then == null) continue;
            boolean does = now.is(want.getBlock()) ? Placing.nearer(now, then, want, named) : placing != null ? placing.fits(then) : then.is(want.getBlock()) && differs(then).isEmpty();
            // Whoever stands in the cell is asked for last: the outcome leaves the bot itself out.
            if (does && inside(p, then) == null) return spot;
        }
        return null;
    }

    private boolean press(Bot bot, ServerPlayer p, JsonObject out, BlockState now, Sight.Spot spot) {
        bot.takeRefusal();
        bot.cellAt = bot.ticks();
        clicks++;
        bot.controls.use(p, false);
        if (refused(bot, out)) return end(bot, p, out, "refused");
        if (p.containerMenu != p.inventoryMenu) {
            // The hold opened something in place of taking the block: another one.
            bot.send(new ServerboundContainerClosePacket(p.containerMenu.containerId));
            barred.add(spot.on());
            placing = null;
            known = false;
            return clicks > CLICKS && end(bot, p, out, "what it is placed on opens instead");
        }
        BlockState then = BlockStateInterface.ready(level, cell);
        if (then.equals(now)) return end(bot, p, out, "the game took the click and placed nothing");
        acted = true;
        places = 0;
        not.clear();
        if (then.is(want.getBlock()) && differs(then).isEmpty()) return end(bot, p, out, null);
        return false;
    }

    /** Sneaking or not, as the click is made: the key is down for a tick before. In flight jump goes with it, or the bot would sink. */
    private boolean stands(Bot bot, ServerPlayer p) {
        if (!p.isPassenger()) bot.controls.steer(p, !sneak ? Set.of() : FlyTo.flying(p) ? EnumSet.of(Controls.Key.SNEAK, Controls.Key.JUMP) : EnumSet.of(Controls.Key.SNEAK));
        if (p.isShiftKeyDown() != sneak) {
            stood = 0;
            return false;
        }
        // The body follows the key within a tick, where it can: in a gap it crawls, or stays down, whatever the key.
        return ++stood > 1 || FlyTo.flying(p) || p.isCrouching() == sneak;
    }

    /** One click a tick and bot, however many cells its program has. */
    private static boolean clicked(Bot bot) {
        return bot.cellAt == bot.ticks();
    }

    private boolean fetch(Bot bot, ServerPlayer p, JsonObject out, Item item) {
        JsonObject got = new JsonObject();
        new Pick(BuiltInRegistries.ITEM.getKey(item).toString(), 1, null).tick(bot, p, got);
        if (got.has("refused")) out.add("refused", got.get("refused"));
        if (!got.has("refused") && !got.has("ignored")) return true;
        return !end(bot, p, out, got.has("ignored") ? got.get("ignored").getAsString() : "refused");
    }

    // Both.

    private boolean go(Bot bot, ServerPlayer p, JsonObject out, List<Sight.Spot> spots, boolean sneaking, BlockPos outside, String why) {
        if (sight != null) not.add(p.blockPosition());
        if (spots.isEmpty() || ++places > PLACES) return end(bot, p, out, why);
        sight = Approach.sight(p, spots, sneaking, outside);
        for (BlockPos tried : not) sight = sight.without(tried);
        approach = new Approach(Vec3.atCenterOf(cell), sprint, maxTicks - ticks);
        return false;
    }

    private static final String ITSELF = "the bot itself stands in the cell";

    /** Whose body keeps the block out of the cell, or null. */
    private String inside(ServerPlayer p, BlockState of) {
        var shape = of.getCollisionShape(level, cell);
        if (shape.isEmpty()) return null;
        for (AABB box : shape.toAabbs()) {
            AABB at = box.move(cell);
            if (p.blocksBuilding && at.intersects(p.getBoundingBox())) return ITSELF;
            for (Entity e : level.getEntities(p, at, e -> !e.isRemoved() && e.blocksBuilding)) {
                return EntityType.getKey(e.getType()) + " (" + e.getName().getString() + ") is in the cell";
            }
        }
        return null;
    }

    private List<String> differs(BlockState now) {
        return named.stream().filter(n -> !now.getValue(n).equals(want.getValue(n))).map(Property::getName).sorted().toList();
    }

    private boolean refused(Bot bot, JsonObject out) {
        Bot.Refusal why = bot.takeRefusal();
        if (why != null) out.addProperty("refused", why.text());
        return why != null;
    }

    private boolean occupied(Bot bot, ServerPlayer p, JsonObject out, BlockState now, String why) {
        out.addProperty("is", BlockStateParser.serialize(now));
        return end(bot, p, out, why);
    }

    /** Few fields: a program may hold hundreds of cells. */
    private boolean end(Bot bot, ServerPlayer p, JsonObject out, String why) {
        cancel(bot, p);
        out.addProperty("do", "cell");
        out.addProperty("done", why == null);
        if (why != null && !why.equals("refused")) out.addProperty("reason", why);
        return true;
    }

    @Override
    public void cancel(Bot bot, ServerPlayer p) {
        if (approach != null) approach.cancel(bot, p);
        approach = null;
        bot.controls.release(p, Controls.Key.ATTACK);
        if (!p.isPassenger()) bot.controls.steer(p, Set.of());
    }
}
