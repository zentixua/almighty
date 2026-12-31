package ua.zentix.almighty.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.LastSeenMessages;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.DiscardedPayload;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.network.protocol.game.ServerboundChatPacket;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.network.protocol.game.ServerboundContainerButtonClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerAbilitiesPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.network.protocol.game.ServerboundSignUpdatePacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.StringUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.phys.Vec3;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.Platform;
import ua.zentix.almighty.platform.Uuids;
import ua.zentix.almighty.policy.DenyList;
import ua.zentix.almighty.query.Condition;
import ua.zentix.almighty.world.EntityFields;
import ua.zentix.almighty.world.Observe;

import java.util.ArrayList;
import java.util.Base64;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Bot program steps: keyboard and mouse actions (hold and release keys, click, look, hotbar, menu, chat, sign,
 * respawn, fly), waiting in ticks and walking to a point. Parse on the bridge thread (validation only);
 * execute on the server thread, on bot ticks.
 */
final class Steps {
    static final int MAX_WAIT = 20 * 60 * 10;

    private Steps() {}

    /** A step runs tick by tick until finished. Errors use {@link Failed} and stop the program. */
    interface Step {
        /** One tick; true means the step ended, with its result in {@code out}. */
        boolean tick(Bot bot, ServerPlayer p, JsonObject out);

        /** Program removed mid-step: release what the step holds itself. */
        default void cancel(Bot bot, ServerPlayer p) {}
    }

    /**
     * A step on its way somewhere. It has reasons of its own to end ({@code max_ticks}, another dimension, whom it follows
     * is gone), so it goes on while the bot's level loads ({@link Bot#loading}), when every other step waits: its keys
     * would do nothing.
     */
    interface Walking extends Step {}

    static class Failed extends RuntimeException {
        Failed(String message) {
            super(message);
        }
    }

    /** One step as it is given; checks it (no world access: the bridge thread). */
    static Step step(Args a) throws RpcException {
        if (a.has("hold")) return new Hold(keys(a, "hold"), a.integer("ticks", 0, 1, MAX_WAIT));
        if (a.has("release")) {
            boolean all = a.raw().get("release").isJsonPrimitive() && a.string("release").equals("all");
            return new Release(all ? EnumSet.allOf(Controls.Key.class) : keys(a, "release"));
        }
        if (a.has("look")) {
            double[] v = numbers(a, "look", 2);
            return new Look(v[0], v[1], false);
        }
        if (a.has("turn")) {
            double[] v = numbers(a, "turn", 2);
            return new Look(v[0], v[1], true);
        }
        if (a.has("find")) return new Find(Target.parse(a, "find"));
        if (a.has("look_at")) return new LookAt(Target.parse(a, "look_at"));
        if (a.has("click")) {
            String button = a.string("click");
            if (!button.equals("attack") && !button.equals("use")) throw RpcException.badRequest("click: attack or use");
            return new Click(button.equals("attack"), a.has("at") ? Target.parse(a, "at") : null);
        }
        if (a.has("pick")) return Pick.parse(a);
        if (a.has("slot")) return new Slot(a.integer("slot", 0, 8));
        if (a.has("drop")) {
            String what = a.string("drop");
            if (!what.equals("one") && !what.equals("stack")) throw RpcException.badRequest("drop: one or stack");
            return new Drop(new ServerboundPlayerActionPacket(what.equals("one")
                    ? ServerboundPlayerActionPacket.Action.DROP_ITEM : ServerboundPlayerActionPacket.Action.DROP_ALL_ITEMS, BlockPos.ZERO, Direction.DOWN));
        }
        if (a.has("swap_hands")) return new Swap();
        if (a.has("menu")) {
            ClickType mode;
            try {
                mode = ClickType.valueOf(a.string("mode", "pickup").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw RpcException.badRequest("mode: pickup, quick_move, swap, clone, throw, quick_craft or pickup_all");
            }
            return new MenuClick(a.integer("menu", -999, 1023), a.integer("button", 0, 0, 40), mode);
        }
        if (a.has("menu_button")) return new MenuButton(a.integer("menu_button", 0, 255));
        if (a.has("close")) return new Close();
        if (a.has("chat")) return new Chat(text(a.string("chat"), 256, "chat"));
        if (a.has("sign")) {
            int[] pos = a.ints("sign", 3);
            List<String> lines = a.has("lines") ? a.strings("lines") : List.of();
            if (lines.size() > 4) throw RpcException.badRequest("lines: at most 4 lines");
            String[] four = {"", "", "", ""};
            for (int i = 0; i < lines.size(); i++) four[i] = text(lines.get(i), 384, "lines");
            //? if >=26.3 {
            /*return new Sign(new BlockPos(pos[0], pos[1], pos[2]), new ServerboundSignUpdatePacket(new BlockPos(pos[0], pos[1], pos[2]), List.of(four),
                    a.bool("front", true) ? net.minecraft.world.level.block.entity.SignTextSlot.FRONT : net.minecraft.world.level.block.entity.SignTextSlot.BACK));
            *///?} else
            return new Sign(new BlockPos(pos[0], pos[1], pos[2]), new ServerboundSignUpdatePacket(new BlockPos(pos[0], pos[1], pos[2]), a.bool("front", true), four[0], four[1], four[2], four[3]));
        }
        if (a.has("respawn")) return new Respawn();
        if (a.has("press")) return new Press(a.string("press"));
        if (a.has("payload")) return Payload.parse(a);
        if (a.has("fly")) {
            return new Fly(a.bool("fly", true));
        }
        if (a.has("player_command")) {
            ServerboundPlayerCommandPacket.Action action;
            try {
                action = ServerboundPlayerCommandPacket.Action.valueOf(a.string("player_command").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw RpcException.badRequest("player_command: start_fall_flying, stop_sleeping, start_riding_jump, stop_riding_jump, open_inventory, start_sprinting, stop_sprinting, press_shift_key or release_shift_key");
            }
            return new PlayerCommand(action, a.integer("data", 0, 0, 100));
        }
        if (a.has("cell")) return Cell.parse(a);
        if (a.has("walk_to")) return WalkTo.parse(a);
        throw RpcException.badRequest("unknown step " + a.raw().keySet() + "; steps: if, repeat, wait, find, hold, release, look, turn, look_at, click, pick, slot, drop, swap_hands, menu, menu_button, close, chat, sign, respawn, press, payload, fly, player_command, cell, walk_to");
    }

    static Set<Controls.Key> keys(Args a, String name) throws RpcException {
        Set<Controls.Key> out = EnumSet.noneOf(Controls.Key.class);
        for (String s : a.strings(name)) {
            Controls.Key key = Controls.Key.parse(s);
            if (key == null) throw RpcException.badRequest(name + ": keys are forward, back, left, right, jump, sneak, sprint, attack, use");
            out.add(key);
        }
        return out;
    }

    static double[] numbers(Args a, String name, int count) throws RpcException {
        JsonArray arr = a.array(name);
        if (arr.size() != count) throw RpcException.badRequest(name + ": expected " + count + " numbers");
        double[] out = new double[count];
        for (int i = 0; i < count; i++) {
            JsonElement v = arr.get(i);
            if (!v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber()) throw RpcException.badRequest(name + ": expected numbers");
            out[i] = v.getAsDouble();
            if (!Double.isFinite(out[i]) || Math.abs(out[i]) > 3e7) throw RpcException.badRequest(name + ": number outside the world");
        }
        return out;
    }

    /** Text the server accepts from a client: no section sign or control characters (otherwise it disconnects the player). */
    private static String text(String s, int max, String name) throws RpcException {
        if (s.length() > max) throw RpcException.badRequest(name + ": at most " + max + " characters");
        for (int i = 0; i < s.length(); i++) {
            if (!StringUtil.isAllowedChatCharacter(s.charAt(i))) throw RpcException.badRequest(name + ": the server does not accept § or control characters");
        }
        return s;
    }

    /** Turn the head toward a point (yaw clockwise from above; pitch positive downward). */
    static void lookAt(ServerPlayer p, Vec3 at) {
        Vec3 d = at.subtract(p.getEyePosition());
        double horizontal = Math.sqrt(d.x * d.x + d.z * d.z);
        float yaw = (float) (Mth.atan2(d.z, d.x) * Mth.RAD_TO_DEG) - 90.0F;
        float pitch = (float) -(Mth.atan2(d.y, horizontal) * Mth.RAD_TO_DEG);
        rotate(p, yaw, pitch);
    }

    static void rotate(ServerPlayer p, float yaw, float pitch) {
        p.absRotateTo(Mth.wrapDegrees(yaw), Math.clamp(pitch, -90.0F, 90.0F));
        p.setYHeadRot(p.getYRot());
    }

    /**
     * Whom or what a step is about: a point ([x, y, z]; three whole numbers name the block, looked at in its center), an entity
     * (UUID or player name), or {@code {"nearest": condition, "within": blocks}}: the nearest one the condition holds for, on
     * the fields {@code find} answers with.
     */
    record Target(Vec3 point, BlockPos block, String entity, Condition nearest, int within) {
        static final int WITHIN = 24, WITHIN_MOST = 64;

        static Target parse(Args a, String name) throws RpcException {
            JsonElement e = a.raw().get(name);
            if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) return entity(e.getAsString());
            if (e instanceof JsonObject o) {
                Args of = new Args(o);
                for (String k : o.keySet()) if (!k.equals("nearest") && !k.equals("within")) throw RpcException.badRequest(name + ": nearest (a condition on an entity's fields) and within, not " + k);
                if (!of.has("nearest")) throw RpcException.badRequest(name + ": {\"nearest\": {\"type\": \"minecraft:zombie\"}, \"within\": 24}");
                return new Target(null, null, null, near(o.get("nearest"), name + ".nearest"), of.integer("within", WITHIN, 1, WITHIN_MOST));
            }
            double[] v = numbers(a, name, 3);
            boolean block = v[0] == Math.rint(v[0]) && v[1] == Math.rint(v[1]) && v[2] == Math.rint(v[2]);
            BlockPos named = block ? BlockPos.containing(v[0], v[1], v[2]) : null;
            return new Target(block ? Vec3.atCenterOf(named) : new Vec3(v[0], v[1], v[2]), named, null, null, 0);
        }

        /** On the fields {@code entities} has, so far as eyes tell them. */
        private static Condition near(JsonElement given, String at) throws RpcException {
            Condition c = Condition.parse(EntityFields.types(given, at, true), at);
            EntityFields.check(c.paths(), at, Eye.ASKED);
            return c;
        }

        static Target entity(String who) {
            return new Target(null, null, who, null, 0);
        }

        Vec3 resolve(Bot bot, ServerPlayer p) {
            return point != null ? point : find(bot, p).getBoundingBox().getCenter();
        }

        Entity find(Bot bot, ServerPlayer p) {
            if (nearest != null) {
                Entity near = Eye.nearest(bot, p, nearest, within);
                if (near == null) throw new Nobody("nobody it asks for is within " + within + " blocks" + (nearest.paths().contains("visible") ? " (of the " + Eye.MAX_SIGHT + " nearest that fit in all but sight)" : ""));
                return near;
            }
            Entity target = null;
            UUID id = Uuids.parse(entity);
            ServerPlayer player = id == null ? ua.zentix.almighty.policy.Logins.byName(Mc.server(p), entity) : Mc.server(p).getPlayerList().getPlayer(id);
            if (player != null && player.level() != p.level()) throw new Failed(entity + " is in another dimension");
            if (player != null) target = player;
            else if (id == null) throw new Failed("no player \"" + entity + "\" is online");
            else target = Mc.level(p).getEntity(id);
            if (target == null) throw new Failed("no entity \"" + entity + "\" in the bot's dimension");
            return target;
        }
    }

    /** Nobody a condition asks for is there now, which is no mistake: a step says so and the program goes on. */
    static final class Nobody extends Failed {
        Nobody(String message) {
            super(message);
        }
    }

    /** Looks for somebody and answers with their fields, or {@code found: false}. */
    private record Find(Target target) implements Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "find");
            Entity e;
            try {
                if (target.point() != null) throw new Failed("find: a player, an entity's UUID or {\"nearest\": condition}");
                e = target.find(bot, p);
                if (!Eye.tells(bot, p, e)) throw new Nobody("out of its sight");
            } catch (Nobody nobody) {
                out.addProperty("found", false);
                return true;
            }
            out.addProperty("found", true);
            JsonObject fields = Eye.found(bot, p, e);
            for (String k : fields.keySet()) out.add(k, fields.get(k));
            return true;
        }
    }

    private static Step packet(String kind, Packet<?> packet) {
        return (bot, p, out) -> {
            out.addProperty("do", kind);
            bot.send(packet);
            return true;
        };
    }

    /** The hotbar slot in hand, and what is in it. */
    private record Slot(int slot) implements Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "slot");
            bot.send(new ServerboundSetCarriedItemPacket(slot));
            out.add("hand", item(p.getMainHandItem()));
            return true;
        }
    }

    private record Swap() implements Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "swap_hands");
            bot.send(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ZERO, Direction.DOWN));
            out.add("hand", item(p.getMainHandItem()));
            out.add("offhand", item(p.getOffhandItem()));
            return true;
        }
    }

    private record Drop(ServerboundPlayerActionPacket packet) implements Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "drop");
            ItemStack before = p.getMainHandItem().copy();
            if (before.isEmpty()) return ignored(out, "the hand is empty");
            bot.send(packet);
            ItemStack now = p.getMainHandItem();
            int dropped = before.getCount() - (ItemStack.isSameItemSameComponents(before, now) ? now.getCount() : 0);
            // Another mod may keep an item from being dropped.
            if (dropped <= 0) return ignored(out, "the server kept the item in the bot's hand");
            out.add("dropped", item(before.copyWithCount(dropped)));
            return true;
        }
    }

    /** The text of a sign the bot has open: the server takes it from nobody else, and says nothing. */
    private record Sign(BlockPos pos, ServerboundSignUpdatePacket packet) implements Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "sign");
            var chunk = Mc.level(p).getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
            if (chunk == null || !(chunk.getBlockEntity(pos) instanceof SignBlockEntity sign)) return ignored(out, "no sign there");
            if (sign.isWaxed()) return ignored(out, "the sign is waxed: nobody can write on it");
            if (!p.getUUID().equals(sign.getPlayerWhoMayEdit())) {
                return ignored(out, "the sign is not open for the bot: place it, or click use on it, in the step before");
            }
            bot.send(packet);
            return true;
        }
    }

    private record Fly(boolean on) implements Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "fly");
            Abilities abilities = new Abilities();
            abilities.flying = on;
            bot.send(new ServerboundPlayerAbilitiesPacket(abilities));
            if (on && !p.getAbilities().flying) return ignored(out, "the bot may not fly in " + p.gameMode.getGameModeForPlayer().getName());
            return true;
        }
    }

    private static boolean ignored(JsonObject out, String why) {
        out.addProperty("ignored", why);
        return true;
    }

    /** Hold keys indefinitely until released, or for {@code ticks} ticks (each new step extends the hold). */
    private record Hold(Set<Controls.Key> keys, int ticks) implements Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "hold");
            if (ticks > 0) out.addProperty("ticks", ticks);
            for (Controls.Key key : keys) bot.controls.hold(p, key, ticks, out);
            return true;
        }
    }

    /** Mod vehicle key by its name in control settings (IA aircraft dismount and boost). */
    private record Press(String key) implements Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "press");
            out.addProperty("key", key);
            out.addProperty("result", bot.vehicles.press(p, key));
            return true;
        }
    }

    /**
     * A client mod packet, as sent by the mod client with its input (controls, buttons, mod menus): packet id and
     * bytes after the id (base64), as on the wire. Parse with the packet codec (as the network layer does: server
     * registries, NeoForge connection); handle with the normal mod handler, with the bot as player. The bot sends
     * only what a client could send: a packet accepted from clients by the mod, within the vanilla size limit.
     * Bytes come from mod sources or its note.
     */
    private record Payload(ResourceLocation id, byte[] data) implements Step {
        /** Vanilla client packet size limit ({@code ServerboundCustomPayloadPacket}). */
        private static final int MAX_BYTES = 32767;

        static Payload parse(Args a) throws RpcException {
            ResourceLocation id = ResourceLocation.tryParse(a.string("payload"));
            if (id == null) throw RpcException.badRequest("payload: packet id of the form namespace:path");
            byte[] data;
            try {
                data = Base64.getDecoder().decode(a.string("data", ""));
            } catch (IllegalArgumentException e) {
                throw RpcException.badRequest("data: packet bytes in base64");
            }
            if (data.length > MAX_BYTES) throw RpcException.badRequest("data: at most " + MAX_BYTES + " bytes");
            String step = ClientPackets.step(id.toString());
            if (step != null) throw RpcException.badRequest("payload: " + id + " is what the step " + step + " sends: use that");
            return new Payload(id, data);
        }

        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "payload");
            out.addProperty("id", id.toString());
            ClientPackets.Own own = ClientPackets.of(id.toString());
            if (own != null && !own.open().test(p)) return ignored(out, own.needs() + " is not there");
            RegistryFriendlyByteBuf buf = Platform.get().registryBuffer(Unpooled.buffer(data.length + 64), Mc.server(p).registryAccess());
            Packet<?> packet;
            int left;
            try {
                if (own == null) buf.writeResourceLocation(id);
                buf.writeBytes(data);
                packet = own != null ? own.codec().decode(buf) : ServerboundCustomPayloadPacket.STREAM_CODEC.decode(buf);
                left = buf.readableBytes();
            } catch (Exception | StackOverflowError | LinkageError e) {
                // Netty catches this for a client and disconnects it; in the server tick a codec error would crash the server.
                throw new Failed("packet " + id + " failed to decode: " + e);
            } finally {
                buf.release();
            }
            if (packet instanceof ServerboundCustomPayloadPacket mod && mod.payload() instanceof DiscardedPayload) {
                throw new Failed("no client packet " + id + " among the server's mods; of the game's own: " + String.join(", ", ClientPackets.names()));
            }
            if (own != null) {
                String wrong = own.wrong().of(p, packet);
                if (wrong != null) throw new Failed(id + ": " + wrong);
                for (String text : own.texts().apply(packet)) {
                    // As the chat and sign steps take it, but for the lines of a page.
                    for (int i = 0; i < text.length(); i++) {
                        if (text.charAt(i) != '\n' && !StringUtil.isAllowedChatCharacter(text.charAt(i))) throw new Failed(id + ": no § and no control characters");
                    }
                    String why = bot.ofOwner() ? null : ua.zentix.almighty.policy.Forgery.text(text, true);
                    if (why != null) throw new Failed(why);
                }
            }
            // The network layer would disconnect a client for a packet longer than the codec consumed.
            if (left > 0) throw new Failed("packet " + id + ": extra bytes after decoding: " + left);
            bot.send(packet);
            out.addProperty("bytes", data.length);
            return true;
        }
    }

    private record Release(Set<Controls.Key> keys) implements Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "release");
            for (Controls.Key key : keys) bot.controls.release(p, key);
            int broken = bot.controls.takeBroken();
            if (broken > 0) out.addProperty("blocks_broken", broken);
            List<BlockPos> at = bot.controls.takeBrokenAt();
            if (!at.isEmpty()) {
                JsonArray list = new JsonArray();
                for (BlockPos b : at) list.add(Observe.pos(b));
                out.add("broken_at", list);
            }
            return true;
        }
    }

    private record Look(double yaw, double pitch, boolean relative) implements Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", relative ? "turn" : "look");
            rotate(p, (float) (relative ? p.getYRot() + yaw : yaw), (float) (relative ? p.getXRot() + pitch : pitch));
            return true;
        }
    }

    private record LookAt(Target target) implements Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "look_at");
            try {
                lookAt(p, target.resolve(bot, p));
            } catch (Nobody nobody) {
                return ignored(out, nobody.getMessage());
            }
            out.addProperty("yaw", Math.round(p.getYRot() * 10) / 10.0);
            out.addProperty("pitch", Math.round(p.getXRot() * 10) / 10.0);
            return true;
        }
    }

    private record Click(boolean attack, Target at) implements Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", attack ? "click_attack" : "click_use");
            if (p.isDeadOrDying()) throw new Failed("the bot is dead: respawn first");
            if (at != null && !Aim.at(bot, p, at, attack ? Aim.Click.ATTACK : Aim.Click.USE, out)) return true;
            JsonObject r = attack ? bot.controls.click(p) : bot.controls.use(p);
            for (String k : r.keySet()) out.add(k, r.get(k));
            return true;
        }
    }

    /** A click in a menu. */
    static void click(Bot bot, AbstractContainerMenu menu, int slot, int button, ClickType mode) {
        // No predicted slots: the server performs the click and sends the true contents back.
        //? if >=26.1 {
        /*bot.send(new ServerboundContainerClickPacket(menu.containerId, menu.getStateId(), (short) slot, (byte) button, mode,
                new Int2ObjectOpenHashMap<>(), net.minecraft.network.HashedStack.EMPTY));
        *///?} else {
        bot.send(new ServerboundContainerClickPacket(menu.containerId, menu.getStateId(), slot, button, mode, ItemStack.EMPTY, new Int2ObjectOpenHashMap<>()));
        //?}
    }

    private record MenuClick(int slot, int button, ClickType mode) implements Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "menu");
            AbstractContainerMenu menu = p.containerMenu;
            if (slot != -999 && (slot < 0 || slot >= menu.slots.size())) {
                throw new Failed("the menu has " + menu.slots.size() + " slots (0.." + (menu.slots.size() - 1) + ", -999 for outside the window)");
            }
            ItemStack made = made(bot, p, menu);
            if (!made.isEmpty() && Pick.refused(bot, p, made, out)) return true;
            click(bot, menu, slot, button, mode);
            if (slot >= 0) out.add("slot", item(p.containerMenu.getSlot(slot).getItem()));
            out.add("carried", item(p.containerMenu.getCarried()));
            return true;
        }

        /**
         * The stack this click makes out of nothing ({@code AbstractContainerMenu.doClick}, creative only): a middle click
         * fills the cursor, a middle-button drag every slot it adds. Decided as the {@code give} of it, like {@code pick}.
         */
        private ItemStack made(Bot bot, ServerPlayer p, AbstractContainerMenu menu) {
            boolean adds = false;
            if (mode == ClickType.QUICK_CRAFT) {
                int phase = AbstractContainerMenu.getQuickcraftHeader(button);
                if (phase == AbstractContainerMenu.QUICKCRAFT_HEADER_START) {
                    bot.cloneDrag = AbstractContainerMenu.getQuickcraftType(button) == AbstractContainerMenu.QUICKCRAFT_TYPE_CLONE;
                }
                adds = bot.cloneDrag && phase == AbstractContainerMenu.QUICKCRAFT_HEADER_CONTINUE;
            }
            if (slot < 0 || !p.hasInfiniteMaterials()) return ItemStack.EMPTY;
            ItemStack carried = menu.getCarried();
            ItemStack of = adds ? carried : mode == ClickType.CLONE && carried.isEmpty() ? menu.getSlot(slot).getItem() : ItemStack.EMPTY;
            return of.isEmpty() ? of : of.copyWithCount(of.getMaxStackSize());
        }
    }

    private record MenuButton(int id) implements Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "menu_button");
            if (p.containerMenu == p.inventoryMenu) return ignored(out, "no menu is open");
            bot.send(new ServerboundContainerButtonClickPacket(p.containerMenu.containerId, id));
            return true;
        }
    }

    private static final class Close implements Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "close");
            if (p.containerMenu == p.inventoryMenu) return ignored(out, "no menu is open");
            bot.send(new ServerboundContainerClosePacket(p.containerMenu.containerId));
            return true;
        }
    }

    /**
     * Chat and commands use packets, like a client. A bot cannot sign messages (it has no Mojang key): a server with
     * {@code enforce-secure-profile} would reject chat and commands with signable text ({@code /msg}, {@code /me}),
     * and clients of that server hide unsigned player messages. Then use the command-block text path: NeoForge chat
     * event and broadcast as a "disguised" message; commands use the bot's source without a signature.
     */
    private record Chat(String text) implements Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "chat");
            MinecraftServer server = Mc.server(p);
            boolean unsigned = server.enforceSecureProfile() && p.getChatSession() == null;
            if (!text.startsWith("/") && GmServer.of(server) instanceof GmServer gm) {
                String why = gm.effectDecisions().botSpeech(bot.agent(), bot.requester());
                if (why != null) {
                    out.addProperty("refused", why);
                    gm.bots().acts().refused(bot, "chat", why, bot.requester());
                    return true;
                }
            }
            if (text.startsWith("/")) {
                String command = text.substring(1);
                CommandSourceStack source = p.createCommandSourceStack();
                // The deny list at run time, as CommandRunner checks every GM command: a bot's command reaches vanilla
                // as its player, past the bridge's pre-check (the place it resolves ~ from is the bot's own here).
                String denied = DenyList.botCommand(CommandTree.of(server), source, command);
                // Below the owner, the content limits a GM command gets, on the parse (clicks, the marker; #591).
                if (denied == null && GmServer.of(server) instanceof GmServer gm) {
                    denied = gm.effectDecisions().botCommand(bot.agent(), bot.requester(), bot.mind(), source, command);
                }
                if (denied != null) {
                    out.addProperty("refused", denied);
                    // As every refused act: who can allow it in the bot's inbox, and the requester told.
                    if (GmServer.of(server) instanceof GmServer gm) {
                        gm.bots().acts().refused(bot, "chat /" + command, denied, bot.requester());
                    }
                    return true;
                }
                if (unsigned && Mc.signable(CommandTree.of(server).parse(command, source))) {
                    out.addProperty("unsigned", true);
                    server.getCommands().performPrefixedCommand(source, command);
                } else {
                    bot.send(new ServerboundChatCommandPacket(command));
                }
            } else if (unsigned) {
                out.addProperty("unsigned", true);
                Component decorated = Platform.get().decorateChat(p, Component.literal(text));
                if (decorated != null) server.getPlayerList().broadcastChatMessage(PlayerChatMessage.system(text).withUnsignedContent(decorated), p, ChatType.bind(ChatType.CHAT, p));
            } else {
                //? if >=26.3 {
                /*bot.send(new ServerboundChatPacket(text, bot.chatTime(), 0L, java.util.Optional.empty(),
                        new LastSeenMessages.Update(bot.takeChatAcks(), new BitSet(), LastSeenMessages.Update.IGNORE_CHECKSUM)));
                *///?} else if >=26.1 {
                /*bot.send(new ServerboundChatPacket(text, bot.chatTime(), 0L, null,
                        new LastSeenMessages.Update(bot.takeChatAcks(), new BitSet(), LastSeenMessages.Update.IGNORE_CHECKSUM)));
                *///?} else {
                bot.send(new ServerboundChatPacket(text, bot.chatTime(), 0L, null, new LastSeenMessages.Update(bot.takeChatAcks(), new BitSet())));
                //?}
            }
            return true;
        }
    }

    private static final class Respawn implements Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "respawn");
            if (!p.isDeadOrDying()) {
                out.addProperty("ignored", "the bot is alive");
                return true;
            }
            bot.send(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
            out.addProperty("respawned", bot.player() != p);
            return true;
        }
    }

    private record PlayerCommand(ServerboundPlayerCommandPacket.Action action, int data) implements Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "player_command");
            bot.send(new ServerboundPlayerCommandPacket(p, action, data));
            return true;
        }
    }

    /** Item for a step result: id and count; null if empty. */
    static JsonElement item(ItemStack stack) {
        if (stack.isEmpty()) return JsonNull.INSTANCE;
        JsonObject o = new JsonObject();
        o.addProperty("item", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        o.addProperty("count", stack.getCount());
        return o;
    }
}
