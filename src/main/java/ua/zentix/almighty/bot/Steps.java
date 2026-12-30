package ua.zentix.almighty.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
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
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.world.Observe;

import java.time.Instant;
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
    static final int MAX_STEPS = 256;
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

    static final class Failed extends RuntimeException {
        Failed(String message) {
            super(message);
        }
    }

    static List<Step> parse(JsonArray array) throws RpcException {
        if (array.isEmpty()) throw RpcException.badRequest("actions: empty list");
        if (array.size() > MAX_STEPS) throw RpcException.badRequest("actions: at most " + MAX_STEPS + " steps");
        List<Step> out = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) {
            JsonElement e = array.get(i);
            if (!e.isJsonObject()) throw RpcException.badRequest("actions[" + i + "]: expected an object, for example {\"hold\": \"forward\"}");
            try {
                out.add(step(new Args(e.getAsJsonObject())));
            } catch (RpcException x) {
                throw RpcException.badRequest("actions[" + i + "]: " + x.getMessage());
            }
        }
        return out;
    }

    private static Step step(Args a) throws RpcException {
        if (a.has("wait")) return new Wait(a.integer("wait", 0, MAX_WAIT));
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
        if (a.has("look_at")) return new LookAt(Target.parse(a, "look_at"));
        if (a.has("click")) {
            String button = a.string("click");
            if (!button.equals("attack") && !button.equals("use")) throw RpcException.badRequest("click: attack or use");
            return new Click(button.equals("attack"), a.has("at") ? Target.parse(a, "at") : null);
        }
        if (a.has("pick")) return Pick.parse(a);
        if (a.has("slot")) return packet("slot", new ServerboundSetCarriedItemPacket(a.integer("slot", 0, 8)));
        if (a.has("drop")) {
            String what = a.string("drop");
            if (!what.equals("one") && !what.equals("stack")) throw RpcException.badRequest("drop: one or stack");
            return packet("drop", new ServerboundPlayerActionPacket(what.equals("one")
                    ? ServerboundPlayerActionPacket.Action.DROP_ITEM : ServerboundPlayerActionPacket.Action.DROP_ALL_ITEMS, BlockPos.ZERO, Direction.DOWN));
        }
        if (a.has("swap_hands")) return packet("swap_hands", new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ZERO, Direction.DOWN));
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
            /*return packet("sign", new ServerboundSignUpdatePacket(new BlockPos(pos[0], pos[1], pos[2]), List.of(four),
                    a.bool("front", true) ? net.minecraft.world.level.block.entity.SignTextSlot.FRONT : net.minecraft.world.level.block.entity.SignTextSlot.BACK));
            *///?} else
            return packet("sign", new ServerboundSignUpdatePacket(new BlockPos(pos[0], pos[1], pos[2]), a.bool("front", true), four[0], four[1], four[2], four[3]));
        }
        if (a.has("respawn")) return new Respawn();
        if (a.has("press")) return new Press(a.string("press"));
        if (a.has("payload")) return Payload.parse(a);
        if (a.has("fly")) {
            Abilities abilities = new Abilities();
            abilities.flying = a.bool("fly", true);
            return packet("fly", new ServerboundPlayerAbilitiesPacket(abilities));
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
        if (a.has("walk_to")) {
            boolean follow = a.bool("follow", false);
            boolean sprint = a.bool("sprint", false);
            int maxTicks = a.integer("max_ticks", 1200, 1, MAX_WAIT);
            JsonElement goal = a.raw().get("walk_to");
            if (goal.isJsonPrimitive() && goal.getAsJsonPrimitive().isString()) {
                Target whom = new Target(null, null, goal.getAsString());
                double within = a.number("within", 2, 1, 8);
                return new FlyTo(whom, follow, sprint, within, maxTicks).orWalk(new Walk(whom, follow, sprint, within, maxTicks));
            }
            if (follow) throw RpcException.badRequest("follow: walk_to names whom, a player's name or an entity's UUID");
            JsonArray to = a.array("walk_to");
            if (to.size() != 2 && to.size() != 3) throw RpcException.badRequest("walk_to: [x, z], [x, y, z], a player's name or an entity's UUID");
            double[] v = numbers(a, "walk_to", to.size());
            double within = a.number("within", 0.6, 0.1, 8);
            // Decided as the step starts: in creative flight, on foot, else (riding) straight.
            return new FlyTo(v, sprint, within, maxTicks).orWalk(new WalkTo(v, sprint, within, maxTicks).orOnFoot(new Walk(v, sprint, within, maxTicks)));
        }
        throw RpcException.badRequest("unknown step " + a.raw().keySet() + "; steps: wait, hold, release, look, turn, look_at, click, pick, slot, drop, swap_hands, menu, menu_button, close, chat, sign, respawn, press, payload, fly, player_command, walk_to");
    }

    private static Set<Controls.Key> keys(Args a, String name) throws RpcException {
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

    /** Look target: a point ([x, y, z]; three whole numbers name the block, looked at in its center) or an entity (UUID or player name). */
    record Target(Vec3 point, BlockPos block, String entity) {
        static Target parse(Args a, String name) throws RpcException {
            JsonElement e = a.raw().get(name);
            if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) return new Target(null, null, e.getAsString());
            double[] v = numbers(a, name, 3);
            boolean block = v[0] == Math.rint(v[0]) && v[1] == Math.rint(v[1]) && v[2] == Math.rint(v[2]);
            BlockPos named = block ? BlockPos.containing(v[0], v[1], v[2]) : null;
            return new Target(block ? Vec3.atCenterOf(named) : new Vec3(v[0], v[1], v[2]), named, null);
        }

        Vec3 resolve(ServerPlayer p) {
            return point != null ? point : find(p).getBoundingBox().getCenter();
        }

        Entity find(ServerPlayer p) {
            Entity target = null;
            UUID id = ua.zentix.almighty.platform.Uuids.parse(entity);
            ServerPlayer player = id == null ? Mc.playerByName(Mc.server(p), entity) : Mc.server(p).getPlayerList().getPlayer(id);
            if (player != null && player.level() != p.level()) throw new Failed(entity + " is in another dimension");
            if (player != null) target = player;
            else if (id == null) throw new Failed("no player \"" + entity + "\" is online");
            else target = Mc.level(p).getEntity(id);
            if (target == null) throw new Failed("no entity \"" + entity + "\" in the bot's dimension");
            return target;
        }
    }

    private static Step packet(String kind, net.minecraft.network.protocol.Packet<?> packet) {
        return (bot, p, out) -> {
            out.addProperty("do", kind);
            bot.send(packet);
            return true;
        };
    }

    private static final class Wait implements Step {
        private final int ticks;
        private int left = -1;

        Wait(int ticks) {
            this.ticks = ticks;
        }

        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            if (left < 0) {
                left = ticks;
                if (left > 0) return false;
            } else if (--left > 0) {
                return false;
            }
            out.addProperty("do", "wait");
            out.addProperty("ticks", ticks);
            return true;
        }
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
            return new Payload(id, data);
        }

        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "payload");
            out.addProperty("id", id.toString());
            RegistryFriendlyByteBuf buf = ua.zentix.almighty.platform.Platform.get().registryBuffer(Unpooled.buffer(data.length + 64), Mc.server(p).registryAccess());
            ServerboundCustomPayloadPacket packet;
            int left;
            try {
                buf.writeResourceLocation(id);
                buf.writeBytes(data);
                packet = ServerboundCustomPayloadPacket.STREAM_CODEC.decode(buf);
                left = buf.readableBytes();
            } catch (Exception | StackOverflowError | LinkageError e) {
                // Netty catches this for a client and disconnects it; in the server tick a codec error would crash the server.
                throw new Failed("packet " + id + " failed to decode: " + e);
            } finally {
                buf.release();
            }
            if (packet.payload() instanceof DiscardedPayload) throw new Failed("no client packet " + id + " among the server's mods");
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
            java.util.List<net.minecraft.core.BlockPos> at = bot.controls.takeBrokenAt();
            if (!at.isEmpty()) {
                com.google.gson.JsonArray list = new com.google.gson.JsonArray();
                for (net.minecraft.core.BlockPos b : at) list.add(ua.zentix.almighty.world.Observe.pos(b));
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
            lookAt(p, target.resolve(p));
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
            if (at != null && !Aim.at(p, at, attack ? Aim.Click.ATTACK : Aim.Click.USE, out)) return true;
            JsonObject r = attack ? bot.controls.attack(p) : bot.controls.use(p);
            for (String k : r.keySet()) out.add(k, r.get(k));
            return true;
        }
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
            // No predicted slots: the server performs the click and sends the true contents back.
            //? if >=26.1 {
            /*bot.send(new ServerboundContainerClickPacket(menu.containerId, menu.getStateId(), (short) slot, (byte) button, mode,
                    new Int2ObjectOpenHashMap<>(), net.minecraft.network.HashedStack.EMPTY));
            *///?} else {
            bot.send(new ServerboundContainerClickPacket(menu.containerId, menu.getStateId(), slot, button, mode, ItemStack.EMPTY, new Int2ObjectOpenHashMap<>()));
            //?}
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
            bot.send(new ServerboundContainerButtonClickPacket(p.containerMenu.containerId, id));
            return true;
        }
    }

    private static final class Close implements Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "close");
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
            if (text.startsWith("/")) {
                String command = text.substring(1);
                CommandSourceStack source = p.createCommandSourceStack();
                // The deny list at run time, as CommandRunner checks every GM command: a bot's command reaches vanilla
                // as its player, past the bridge's pre-check (the place it resolves ~ from is the bot's own here).
                String denied = ua.zentix.almighty.policy.DenyList.botCommand(ua.zentix.almighty.platform.CommandTree.of(server), source, command);
                // Below the owner, the content limits a GM command gets, on the parse (clicks, the marker; #591).
                if (denied == null && ua.zentix.almighty.GmServer.of(server) instanceof ua.zentix.almighty.GmServer gm) {
                    denied = gm.effectDecisions().botCommand(bot.agent(), bot.requester(), source, command);
                }
                if (denied != null) {
                    out.addProperty("refused", denied);
                    // As every refused act (G64): who can allow it in the bot's inbox, and the requester told.
                    if (ua.zentix.almighty.GmServer.of(server) instanceof ua.zentix.almighty.GmServer gm) {
                        gm.bots().refused(bot, "chat /" + command, denied, bot.requester());
                    }
                    return true;
                }
                if (unsigned && Mc.signable(ua.zentix.almighty.platform.CommandTree.of(server).parse(command, source))) {
                    out.addProperty("unsigned", true);
                    server.getCommands().performPrefixedCommand(source, command);
                } else {
                    bot.send(new ServerboundChatCommandPacket(command));
                }
            } else if (unsigned) {
                out.addProperty("unsigned", true);
                Component decorated = ua.zentix.almighty.platform.Platform.get().decorateChat(p, Component.literal(text));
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

    /**
     * {@code walk_to} on a mount or a vehicle: straight to a point: face it, move forward (and sprint), jump against a
     * block when grounded, move upward in water. No way round obstacles: {@link Walk} knows only a body on foot.
     * Less than 0.1 blocks closer in 60 ticks means stuck.
     */
    private static final class WalkTo implements Walking {
        private final double x, z, within;
        private final boolean sprint;
        private final int maxTicks;
        private final Set<Controls.Key> pressed = EnumSet.noneOf(Controls.Key.class);
        private Level level;
        private int ticks, sinceBetter;
        private double best = Double.MAX_VALUE;

        /** {@code to}: [x, z] or [x, y, z]; all whole numbers name a block, its middle is meant. The mount keeps its own height. */
        WalkTo(double[] to, boolean sprint, double within, int maxTicks) {
            boolean block = java.util.Arrays.stream(to).allMatch(v -> v == Math.rint(v));
            this.x = to[0] + (block ? 0.5 : 0);
            this.z = to[to.length - 1] + (block ? 0.5 : 0);
            this.sprint = sprint;
            this.within = within;
            this.maxTicks = maxTicks;
        }

        /** {@code walk_to}: this on a mount or a vehicle, {@code walk} otherwise, chosen when the step starts. */
        Step orOnFoot(Step walk) {
            return new Walking() {
                private Step chosen;

                @Override
                public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
                    if (chosen == null) chosen = p.isPassenger() ? WalkTo.this : walk;
                    return chosen.tick(bot, p, out);
                }

                @Override
                public void cancel(Bot bot, ServerPlayer p) {
                    if (chosen != null) chosen.cancel(bot, p);
                }
            };
        }

        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            double dx = x - p.getX(), dz = z - p.getZ();
            double dist = Math.sqrt(dx * dx + dz * dz);
            if (level == null) level = p.level();
            String reason = null;
            if (p.level() != level) reason = "the bot is in another dimension";
            else if (dist <= within) reason = "";
            else if (p.isDeadOrDying()) reason = "the bot died";
            else if (ticks >= maxTicks) reason = "did not arrive within " + maxTicks + " ticks";
            else if (sinceBetter >= 60) reason = "stuck";
            if (reason != null) {
                cancel(bot, p);
                out.addProperty("do", "walk_to");
                out.addProperty("reached", reason.isEmpty());
                if (!reason.isEmpty()) out.addProperty("reason", reason);
                out.addProperty("distance_left", Math.round(dist * 10) / 10.0);
                out.add("pos", Observe.vec(p.position()));
                out.addProperty("ticks", ticks);
                return true;
            }
            ticks++;
            if (dist < best - 0.1) {
                best = dist;
                sinceBetter = 0;
            } else if (!bot.loading()) sinceBetter++;
            Steps.rotate(p, (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F, p.getXRot());
            press(bot, p, Controls.Key.FORWARD);
            if (sprint) press(bot, p, Controls.Key.SPRINT);
            boolean jump = p.isInWater() || p.isInLava() || (p.horizontalCollision && p.onGround());
            if (jump) press(bot, p, Controls.Key.JUMP);
            else if (pressed.remove(Controls.Key.JUMP)) bot.controls.release(p, Controls.Key.JUMP);
            return false;
        }

        private void press(Bot bot, ServerPlayer p, Controls.Key key) {
            if (bot.controls.held().contains(key)) return;
            pressed.add(key);
            bot.controls.press(p, key, new JsonObject());
        }

        @Override
        public void cancel(Bot bot, ServerPlayer p) {
            for (Controls.Key key : pressed) bot.controls.release(p, key);
            pressed.clear();
        }
    }

    /** Item for a step result: id and count; null if empty. */
    static JsonElement item(ItemStack stack) {
        if (stack.isEmpty()) return com.google.gson.JsonNull.INSTANCE;
        JsonObject o = new JsonObject();
        o.addProperty("item", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        o.addProperty("count", stack.getCount());
        return o;
    }
}
