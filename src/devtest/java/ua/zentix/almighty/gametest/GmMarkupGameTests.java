package ua.zentix.almighty.gametest;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.act.ChatActions;
import ua.zentix.almighty.act.Markup;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Nodes;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;
import static ua.zentix.almighty.gametest.GmGameTests.check;

/**
 * Chat buttons ({@code say} markup): a button says on hover what it does, runs only for a player who received the
 * line, once, until it expires, and runs as that player's request through the same checks as any call (the deny list
 * refuses a Sable plot coordinate).
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmMarkupGameTests {
    private GmMarkupGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    private static List<Style> styles(Component c, String text) {
        List<Style> out = new ArrayList<>();
        for (Component part : Gt.runs(c)) if (part.getString().contains(text)) out.add(part.getStyle());
        return out;
    }

    @GameTest(template = "floor", batch = "gm_markup_render")
    public static void buttonsSayWhatTheyDo(GameTestHelper h) {
        Component c = Markup.render("Go <action:tp 120 64 -40>there</action>, base <coords:1 2 3 the_nether>, "
                + "<hover:show_text:'<gray>more'>info</hover> <action:undo/>", false, "en_us", spec -> "id" + spec.kind());
        check(c.getString().equals("Go there, base [1 2 3], info [Undo]"), "shown: " + c.getString());
        Style there = styles(c, "there").get(0);
        check(Mc.runCommand("/almighty act idtp").equals(there.getClickEvent()), "the label runs the minted action");
        check(there.getHoverEvent() != null && GmConfirmGameTests.fallbacks(hoverText(there)).equals("Click: teleport you to 120 64 -40"),
                "the hover says exactly what it does: " + there.getHoverEvent());
        Style coords = styles(c, "[1 2 3]").get(0);
        check("1 2 3".equals(coords.getInsertion()), "shift-click inserts the coordinates");
        check(GmConfirmGameTests.fallbacks(hoverText(coords)).contains("1 2 3 in the Nether"), "the dimension in words");
        check(styles(c, "info").get(0).getHoverEvent() != null, "hover:show_text");
        Component ru = Markup.render("<action:tp 1 2 3>", false, "ru_ru", spec -> "x");
        check(GmConfirmGameTests.fallbacks(ru).equals("[Телепорт]"), "in the reader's language: " + GmConfirmGameTests.fallbacks(ru));
        // MiniMessage asks for each tag more than once: a button is still minted once.
        java.util.concurrent.atomic.AtomicInteger mints = new java.util.concurrent.atomic.AtomicInteger();
        String sixteen = "<coords:1 2 3>".repeat(8) + "<action:tp 1 2 3>go</action>".repeat(4) + "<action:undo/>".repeat(4);
        Component all = Markup.render(sixteen, false, "en_us", spec -> "m" + mints.incrementAndGet());
        check(mints.get() == 16, "16 buttons mint 16 actions: " + mints.get());
        int buttons = 0;
        for (int i = 1; i <= 16; i++) if (contains(all, "/almighty act m" + i)) buttons++;
        check(buttons == 16, "and the line shows all 16: " + buttons + " in " + all.getString());
        String many = "<coords:1 2 3>".repeat(17);
        check(Markup.render(many, false, "en_us", spec -> "x").getString().endsWith("<coords:1 2 3>"), "at most 16 buttons a line");
        String forged = "<hover:show_text:'[Almighty] Allowed'>x</hover>";
        check(Markup.render(forged, true, "en_us", spec -> null).getString().equals("x"), "the owner may write anything in a hover");
        h.succeed();
    }

    /** Whether some part of the line runs exactly {@code command} on click. */
    private static boolean contains(Component c, String command) {
        return Gt.runs(c).stream().anyMatch(part -> Mc.runCommand(command).equals(part.getStyle().getClickEvent()));
    }

    private static Component hoverText(Style s) {
        //? if >=26.1 {
        /*return ((net.minecraft.network.chat.HoverEvent.ShowText) s.getHoverEvent()).value();
        *///?} else {
        return s.getHoverEvent().getValue(net.minecraft.network.chat.HoverEvent.Action.SHOW_TEXT);
        //?}
    }

    private static void click(GameTestHelper h, ServerPlayer p, String id) {
        h.getLevel().getServer().getCommands().performPrefixedCommand(p.createCommandSourceStack(), "almighty act " + id);
    }

    private static boolean at(ServerPlayer p, BlockPos pos) {
        // Vanilla's tp centres whole x and z on the block (x.5).
        return p.blockPosition().equals(pos);
    }

    @GameTest(template = "floor", batch = "gm_markup_actions")
    public static void aButtonIsItsRecipientsOnceUntilItExpires(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        ServerPlayer alex = player(h, "markup-alex", UUID.randomUUID()), bob = player(h, "markup-bob", UUID.randomUUID());
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        try {
            // Verified players (GameTest runs offline), not operators: members, whose own teleport (self.move) runs at the
            // role's level 2 on the default template (decided by effect: aTeleportButtonIsDecidedByEffect).
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\""));
            Nodes.refresh(server);
            BlockPos start = h.absolutePos(new BlockPos(1, 2, 1)), target = h.absolutePos(new BlockPos(3, 2, 3));
            alex.teleportTo(start.getX() + 0.5, start.getY(), start.getZ() + 0.5);
            bob.teleportTo(start.getX() + 0.5, start.getY(), start.getZ() + 0.5);
            gm.dispatch().invoke(GM, "say", params("{\"deliveries\": [{\"to\": \"to/markup-alex\", \"text\": \"Go <action:tp %d %d %d>here</action>\"}]}",
                    target.getX(), target.getY(), target.getZ())).join();
            ChatActions.Action action = ChatActions.newest();
            check(action != null && action.recipients().equals(java.util.Set.of(alex.getUUID())), "minted for the line's recipient: " + action);
            String id = action.id();
            click(h, bob, id);
            check(at(bob, start), "another player's click does nothing");
            click(h, alex, id);
            check(at(alex, target), "the recipient's click teleports them: " + alex.position());
            alex.teleportTo(start.getX() + 0.5, start.getY(), start.getZ() + 0.5);
            check(ChatActions.act(alex.createCommandSourceStack(), id) == 0 && at(alex, start), "once");
            // A command run as the player (execute as) is not their click.
            gm.dispatch().invoke(GM, "say", params("{\"deliveries\": [{\"to\": \"to/@all\", \"text\": \"<coords:%d %d %d>\"}]}", target.getX(), target.getY(), target.getZ())).join();
            String broadcast = ChatActions.newest().id();
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "execute as markup-bob run almighty act " + broadcast);
            check(at(bob, start), "only the player's own click");
            click(h, bob, broadcast);
            check(at(bob, target), "a broadcast's button works for each recipient");
            // Expiry.
            gm.dispatch().invoke(GM, "say", params("{\"deliveries\": [{\"to\": \"to/markup-alex\", \"text\": \"<coords:%d %d %d>\"}]}", target.getX(), target.getY(), target.getZ())).join();
            String old = ChatActions.newest().id();
            long now = System.currentTimeMillis();
            ChatActions.clock(() -> now + ChatActions.TTL_MS + 1);
            long sinceExpiry = gm.streams().last();
            check(ChatActions.act(alex.createCommandSourceStack(), old) == 0 && at(alex, start), "expired after an hour");
            ChatActions.clock(null);
            // A refused click leaves a trace: a click event with its reason on the clicker's stream, and an audit entry.
            var refusedEvents = gm.streams().read(sinceExpiry, 64, 0).getAsJsonArray("events");
            boolean traced = false;
            for (var ev : refusedEvents) {
                var o = ev.getAsJsonObject();
                traced |= o.get("stream").getAsString().equals("player/markup-alex") && o.get("type").getAsString().equals("click")
                        && o.has("refused") && o.get("refused").getAsString().equals("expired") && o.get("button").getAsString().equals(old);
            }
            check(traced, "an expired click is on player/markup-alex: " + refusedEvents);
            var clickAudit = gm.audit().recent(1, e -> e.get("method").getAsString().equals("click"));
            check(!clickAudit.isEmpty() && clickAudit.get(0).getAsJsonObject().get("reason").getAsString().equals("expired")
                    && clickAudit.get(0).getAsJsonObject().get("requester").getAsString().equals(alex.getUUID().toString()), "and audited: " + clickAudit);
            // A Sable plot coordinate: the deny list refuses the teleport as it refuses the agent's own command (the band
            // is Sable's compat declaration: only on nodes that run Sable).
            if (ua.zentix.almighty.world.UnsafeRegions.at(20000100) != null) {
                gm.dispatch().invoke(GM, "say", params("{\"deliveries\":[{\"to\":\"to/markup-alex\",\"text\":\"<action:tp 20000100 64 0>far</action>\"}]}")).join();
                click(h, alex, ChatActions.newest().id());
                check(at(alex, start), "a far coordinate is refused: " + alex.position());
                var last = gm.audit().recent(1, e -> e.get("method").getAsString().equals("command"));
                check(!last.isEmpty() && last.get(0).getAsJsonObject().get("outcome").getAsString().equals("denied")
                        && last.get(0).getAsJsonObject().get("requester").getAsString().equals(alex.getUUID().toString()),
                        "by the deny list, as the player's request: " + last);
            }
            // A line said for Alex's request but sent to Bob: Bob's click is Bob's request, not Alex's (receipts,
            // journal, friction), and its ticket ends with the call.
            bob.teleportTo(start.getX() + 0.5, start.getY(), start.getZ() + 0.5);
            // Speaking to another player for Alex's request needs Alex's speak.all (an admin's).
            Gt.op(server, alex.getGameProfile(), 3);
            Nodes.refresh(server);
            String forAlex = gm.tickets().mint(ua.zentix.almighty.policy.Tickets.newId(), alex.getUUID(), "markup-alex", "gm", 0, true).id();
            gm.dispatch().invoke(GM, "say", params("{\"deliveries\": [{\"to\": \"to/markup-bob\", \"text\": \"<coords:%d %d %d>\"}], \"for\": \"%s\"}",
                    target.getX(), target.getY(), target.getZ(), forAlex)).join();
            int tickets = gm.tickets().size();
            click(h, bob, ChatActions.newest().id());
            check(at(bob, target), "Bob's click teleports Bob");
            var bobs = gm.audit().recent(1, e -> e.get("method").getAsString().equals("command"));
            check(bobs.get(0).getAsJsonObject().get("requester").getAsString().equals(bob.getUUID().toString()), "the clicker is the requester: " + bobs);
            check(gm.tickets().size() == tickets, "the click's ticket is forgotten after its call");
        } finally {
            GmGameTests.restoreProfile(h, gm);
            gm.policies().set(before);
            ChatActions.clock(null);
            Gt.deop(server, alex.getGameProfile());
            Gt.deop(server, bob.getGameProfile());
            server.getPlayerList().remove(alex);
            server.getPlayerList().remove(bob);
        }
        h.succeed();
    }

    /**
     * A mind's button sent with no {@code for} to the one person it serves runs for that person (B1's default
     * {@code for}); a refused click of its button (here expired) is a note on the mind's inbox with the reason, so it can
     * send a new one.
     */
    @GameTest(template = "floor", batch = "gm_markup_mind_click")
    public static void aMindsButtonRunsForItsPersonAndARefusedClickIsANote(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        ServerPlayer ann = player(h, "markup-ann", UUID.randomUUID());
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        String mind = "markup-mind";
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\""));
            Nodes.refresh(server);
            BlockPos start = h.absolutePos(new BlockPos(1, 2, 1)), target = h.absolutePos(new BlockPos(3, 2, 3));
            ann.teleportTo(start.getX() + 0.5, start.getY(), start.getZ() + 0.5);
            GmGameTests.mind(gm, mind);
            String t = gm.tickets().mint(ua.zentix.almighty.policy.Tickets.newId(), ann.getUUID(), "markup-ann", "gm", 0, true).id();
            gm.minds().line(mind, ann.getUUID(), "markup-ann", 1, t, "take me to the base", null, null);
            ua.zentix.almighty.bridge.Caller c = GM.withMind(mind);
            String say = String.format(java.util.Locale.ROOT, "{\"deliveries\": [{\"to\": \"to/markup-ann\", \"text\": \"<coords:%d %d %d>\"}]}",
                    target.getX(), target.getY(), target.getZ());
            gm.dispatch().invoke(c, "say", params(say)).join();
            long clicked = gm.streams().last();
            click(h, ann, ChatActions.newest().id());
            check(at(ann, target), "the mind's button runs for its one person: " + ann.position());
            check(gm.streams().stream("player/markup-ann", clicked).stream().allMatch(e -> !e.get("type").getAsString().equals("click")
                    || e.has(ua.zentix.almighty.stream.Words.AUTHORS)), "a click says whose words the button is: " + gm.streams().stream("player/markup-ann", clicked));
            ann.teleportTo(start.getX() + 0.5, start.getY(), start.getZ() + 0.5);
            gm.dispatch().invoke(c, "say", params(say)).join();
            String old = ChatActions.newest().id();
            long after = gm.streams().last();
            long now = System.currentTimeMillis();
            ChatActions.clock(() -> now + ChatActions.TTL_MS + 1);
            check(ChatActions.act(ann.createCommandSourceStack(), old) == 0 && at(ann, start), "expired");
            ChatActions.clock(null);
            boolean noted = false;
            var events = gm.streams().read(after, 64, 0).getAsJsonArray("events");
            for (var ev : events) {
                var o = ev.getAsJsonObject();
                noted |= o.get("stream").getAsString().equals("mind/" + mind) && o.get("type").getAsString().equals("note")
                        && o.has("click") && o.getAsJsonObject("click").get("refused").getAsString().equals("expired")
                        && o.get("text").getAsString().contains(old);
            }
            check(noted, "the refused click is a note to the mind: " + events);
        } finally {
            gm.minds().close(mind, "test end");
            gm.policies().set(before);
            ChatActions.clock(null);
            server.getPlayerList().remove(ann);
        }
        h.succeed();
    }

    /**
     * On a by-effect world a tp button is the clicker's own request, decided by effect (kind {@code self.move} at
     * the role's level), not run at vanilla's tp level for anyone. On {@code public} a guest lacks self.move and stays;
     * a builder holds it and goes. On {@code survival-friends} a member holds it.
     */
    @GameTest(template = "floor", batch = "gm_markup_tp_effect")
    public static void aTeleportButtonIsDecidedByEffect(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        UUID guestId = UUID.randomUUID(), builderId = UUID.randomUUID();
        ServerPlayer guest = player(h, "tp-guest", guestId), builder = player(h, "tp-builder", builderId);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        BlockPos start = h.absolutePos(new BlockPos(1, 2, 1)), target = h.absolutePos(new BlockPos(3, 2, 3));
        try {
            // The buttons are minted first, by an agent that may speak to anyone (private: its floor is the owner).
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\nidentity = \"proxy\""));
            // One line to both (everyone online in this batch), so one button serves both readers.
            String line = String.format(java.util.Locale.ROOT, "{\"deliveries\": [{\"to\": \"to/@all\", \"text\": \"<action:tp %d %d %d>here</action>\"}]}",
                    target.getX(), target.getY(), target.getZ());
            gm.dispatch().invoke(GM, "say", params(line)).join();
            String onPublic = ChatActions.newest().id();
            gm.dispatch().invoke(GM, "say", params(line)).join();
            String onFriends = ChatActions.newest().id();
            check(!onPublic.equals(onFriends), "two buttons");
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"public\"\nidentity = \"proxy\"\nowners = [\""
                    + UUID.randomUUID() + "\"]"));
            java.nio.file.Files.createDirectories(gm.profiles().worldToml().getParent());
            java.nio.file.Files.writeString(gm.profiles().worldToml(), "profile = \"public\"\n");
            gm.profiles().refresh(server.getResourceManager(), Long.MAX_VALUE / 2);
            check(gm.profile().name().equals("public"), "the world is on public: " + gm.profile().name());
            gm.roles().set(builderId, "tp-builder", ua.zentix.almighty.policy.Role.BUILDER, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            Nodes.refresh(server);
            for (ServerPlayer p : List.of(guest, builder)) p.teleportTo(start.getX() + 0.5, start.getY(), start.getZ() + 0.5);
            click(h, guest, onPublic);
            check(at(guest, start), "a guest's click on public does not move them: " + guest.position());
            var refusal = gm.audit().recent(1, e -> e.get("method").getAsString().equals("command"));
            check(!refusal.isEmpty() && refusal.get(0).getAsJsonObject().get("outcome").getAsString().equals("policy")
                    && refusal.get(0).getAsJsonObject().get("error").getAsString().contains("self.move")
                    && refusal.get(0).getAsJsonObject().get("requester").getAsString().equals(guestId.toString()),
                    "refused by effect for missing self.move: " + refusal);
            click(h, builder, onPublic);
            check(at(builder, target), "a builder holds self.move on public: " + builder.position());
            // survival-friends: a member (no role, verified, friends preset) holds self.move at level 2.
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\""
                    + UUID.randomUUID() + "\"]"));
            java.nio.file.Files.writeString(gm.profiles().worldToml(), "profile = \"survival-friends\"\n");
            gm.profiles().refresh(server.getResourceManager(), Long.MAX_VALUE / 2 + 1);
            check(gm.profile().name().equals("survival-friends"), "the world is on survival-friends: " + gm.profile().name());
            Nodes.refresh(server);
            click(h, guest, onFriends);
            check(at(guest, target), "a member's click teleports on survival-friends: " + guest.position());
        } finally {
            gm.roles().set(builderId, "tp-builder", null, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            GmGameTests.restoreProfile(h, gm);
            gm.policies().set(before);
            server.getPlayerList().remove(guest);
            server.getPlayerList().remove(builder);
        }
        h.succeed();
    }

    /**
     * A delivery's button is a call deferred to a click
     * ({@code {tool: "command", args: {commands: [...]}}} is a command button), run through Dispatch as the clicker's
     * own request and decided by the table: on survival-friends {@code gamemode creative @s} (self.creative) is refused
     * for a member and runs for a builder. It is never more than its sender could do: the same button sent unasked by an
     * agent at the member floor is refused even for the builder, and so is a call whose node the sender lacks (a script:
     * engine). A click that runs is the clicker's line on {@code player/<p>} (type click).
     */
    @GameTest(template = "floor", batch = "gm_markup_run")
    public static void aButtonRunsAsTheClickerWithinTheSendersRights(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        UUID memberId = UUID.randomUUID(), builderId = UUID.randomUUID();
        ServerPlayer member = player(h, "run-member", memberId), builder = player(h, "run-builder", builderId);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        try {
            String line = "{\"deliveries\": [{\"to\": \"to/@all\", \"text\": \"Want creative?\", \"buttons\": [{\"label\": \"creative\","
                    + " \"call\": {\"tool\": \"command\", \"args\": {\"commands\": [\"gamemode creative @s\"]}}}]}]}";
            // gm's floor is the owner (it may do anything); low is an agent at the friends floor (member). The sender's
            // rights are read when the button is clicked.
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + UUID.randomUUID()
                    + "\"]\n[agents.gm]\nceiling = \"owner\"\nfloor = \"owner\"\n"));
            Nodes.refresh(server);
            com.google.gson.JsonObject said = gm.dispatch().invoke(GM, "say", params(line)).join().getAsJsonObject();
            // Players other tests left online may read it too: this test's two must.
            String received = said.getAsJsonArray("deliveries").get(0).getAsJsonObject().getAsJsonArray("received").toString();
            check(received.contains("\"run-member\"") && received.contains("\"run-builder\""), "both read it: " + said);
            String button = ChatActions.newest().id();
            check(ChatActions.newest().call().get("method").getAsString().equals("command"), "routed as the command tool: " + ChatActions.newest().call());
            Caller low = new Caller(ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("low", "l".repeat(32))).get("low"), "test");
            gm.dispatch().invoke(low, "say", params(line)).join();
            String fromMember = ChatActions.newest().id();
            gm.roles().set(builderId, "run-builder", ua.zentix.almighty.policy.Role.BUILDER, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            Nodes.refresh(server);
            member.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            builder.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            long after = gm.streams().last();
            click(h, member, button);
            check(member.gameMode.getGameModeForPlayer() == net.minecraft.world.level.GameType.SURVIVAL, "a member lacks self.creative: " + member.gameMode.getGameModeForPlayer());
            var clicks = gm.streams().read(java.util.List.of("player/run-member"), after, 10, 0, ua.zentix.almighty.stream.Streams.ALL).getAsJsonArray("events");
            check(clicks.size() == 1 && clicks.get(0).getAsJsonObject().get("type").getAsString().equals("click")
                    && clicks.get(0).getAsJsonObject().get("agent").getAsString().equals("gm"), "the click is the member's line, for gm: " + clicks);
            click(h, builder, fromMember);
            check(builder.gameMode.getGameModeForPlayer() == net.minecraft.world.level.GameType.SURVIVAL, "a button is never more than its sender could do");
            // It runs nothing; the click is on the clicker's stream with why it was refused, never as one that ran.
            var refusedClicks = gm.streams().read(java.util.List.of("player/run-builder"), after, 10, 0, ua.zentix.almighty.stream.Streams.ALL)
                    .getAsJsonArray("events");
            check(refusedClicks.size() == 1 && refusedClicks.get(0).getAsJsonObject().has("refused")
                    && refusedClicks.get(0).getAsJsonObject().get("refused").getAsString().equals("beyond_sender"), "a refused click says why: " + refusedClicks);
            click(h, builder, button);
            check(builder.gameMode.getGameModeForPlayer() == net.minecraft.world.level.GameType.CREATIVE, "a builder holds self.creative: " + builder.gameMode.getGameModeForPlayer());
            var bobs = gm.audit().recent(1, e -> e.get("method").getAsString().equals("command"));
            check(bobs.get(0).getAsJsonObject().get("requester").getAsString().equals(builderId.toString()), "journaled as the clicker's request: " + bobs);
            // What the sender's own call would be refused for refuses the click too: a command block (content limits),
            // even when someone who could place one clicks.
            net.minecraft.core.BlockPos cb = h.absolutePos(new net.minecraft.core.BlockPos(2, 2, 2));
            gm.dispatch().invoke(low, "say", params("{\"deliveries\": [{\"to\": \"to/run-builder\", \"text\": \"Block?\", \"buttons\": [{\"label\": \"block\","
                    + " \"call\": {\"tool\": \"command\", \"args\": {\"commands\": [\"setblock " + cb.getX() + " " + cb.getY() + " " + cb.getZ()
                    + " minecraft:command_block\"]}}}]}]}")).join();
            click(h, builder, ChatActions.newest().id());
            check(!h.getLevel().getBlockState(cb).is(net.minecraft.world.level.block.Blocks.COMMAND_BLOCK), "a sender's command block refused at the click");
            // Any tool, bounded by the node it needs: low (member floor) may not run scripts (engine), so its script button
            // is beyond it, whoever clicks; gm's (owner floor) is not.
            gm.dispatch().invoke(low, "say", params("{\"deliveries\": [{\"to\": \"to/run-builder\", \"text\": \"Script?\", \"buttons\": [{\"label\": \"go\","
                    + " \"call\": {\"tool\": \"script\", \"args\": {\"code\": \"1\"}}}]}]}")).join();
            ChatActions.Action script = ChatActions.newest();
            check(script.call().get("method").getAsString().equals("script"), "routed as the script tool: " + script.call());
            check(beyond(gm, low, builder.createCommandSourceStack(), "script", script.call().getAsJsonObject("params")),
                    "a script is beyond a member-floor sender");
            check(!beyond(gm, GM, builder.createCommandSourceStack(), "script", script.call().getAsJsonObject("params")),
                    "and within an owner-floor sender's rights");
        } finally {
            gm.roles().set(builderId, "run-builder", null, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            gm.policies().set(before);
            server.getPlayerList().remove(member);
            server.getPlayerList().remove(builder);
        }
        h.succeed();
    }

    /**
     * An owner's click does no more than whoever sent the button may: its commands are judged for them on the very lines that run, a function's
     * with its arguments and continued lines too, and one that cannot be read does not run. What they may do goes on as before.
     */
    @GameTest(template = "floor", batch = "gm_markup_lines")
    public static void aButtonsLinesAreTheSendersToo(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        ServerPlayer owner = player(h, "line-owner", UUID.randomUUID()), other = player(h, "line-other", UUID.randomUUID());
        var agents = Agents.of(Map.of("gm", "g".repeat(32), "low", "l".repeat(32), "build", "b".repeat(32)));
        Caller high = new Caller(agents.get("gm"), "test"), low = new Caller(agents.get("low"), "test"), build = new Caller(agents.get("build"), "test");
        String mind = "line-mind", harm = "gamemode creative line-other";
        List<String> wrong = new ArrayList<>();
        java.util.function.Consumer<String> console = c -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), c);
        console.accept("scoreboard objectives add line_vote trigger");
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("""
                    preset = "friends"
                    identity = "proxy"
                    owners = ["%s"]
                    [agents.gm]
                    ceiling = "owner"
                    floor = "owner"
                    [agents.low]
                    ceiling = "admin"
                    floor = "member"
                    [agents.build]
                    ceiling = "builder"
                    floor = "builder"
                    """.formatted(owner.getUUID())));
            Nodes.refresh(server);
            // An owner's, opened by an agent that never does more than a builder may.
            gm.minds().open(new ua.zentix.almighty.mind.Minds.Opening(mind, "agent:build", owner.getUUID(), "line-owner", "build",
                    List.of(), java.util.Set.of(), "A test mind.", null, null, 0, 0, false, 60, null));
            for (Caller by : List.of(low, build, high.withMind(mind), high)) {
                String who = by.mind() != null ? by.mind() : by.name();
                for (String args : List.of("{'commands':['" + harm + "']}",
                        "{'lines':['$gamemode $(m) line-other'],'args':{'m':'creative'}}",
                        "{'lines':['$$(all)'],'args':{'all':'" + harm + "'}}",
                        """
                        {'lines':['gamemode crea\\\\','tive line-other']}""",
                        "{'lines':['# a note','time query daytime','$execute as $(w) run gamemode creative @s'],'args':{'w':'line-other'}}")) {
                    other.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
                    press(h, gm, by, owner, args);
                    boolean done = other.gameMode.getGameModeForPlayer() == net.minecraft.world.level.GameType.CREATIVE;
                    if (done != (by == high)) wrong.add(who + (done ? " did: " : " did not: ") + args);
                }
                for (String args : List.of("{'commands':['trigger line_vote set 3']}", "{'lines':['# a vote','$trigger line_vote set $(n)'],'args':{'n':3}}")) {
                    console.accept("scoreboard players reset line-owner line_vote");
                    console.accept("scoreboard players enable line-owner line_vote");
                    press(h, gm, by, owner, args);
                    var vote = server.getScoreboard().getPlayerScoreInfo(owner, server.getScoreboard().getObjective("line_vote"));
                    if (vote == null || vote.value() != 3) wrong.add(who + " did not: " + args);
                }
                // Through the others a click of an owner is a builder's too: the same role on both sides.
                var unread = quoted("{'commands':['nosuchcommand line-other']}");
                if (beyond(gm, by, owner.createCommandSourceStack(), "command", unread) != (by == low)) wrong.add(who + ": a line nobody can read");
                if (beyond(gm, low, other.createCommandSourceStack(), "command", unread)) wrong.add("the same role on both sides is as it was");
            }
        } finally {
            gm.minds().close(mind, "test end");
            gm.policies().set(before);
            console.accept("scoreboard objectives remove line_vote");
            for (ServerPlayer who : List.of(owner, other)) server.getPlayerList().remove(who);
        }
        check(wrong.isEmpty(), String.join("; ", wrong));
        h.succeed();
    }

    /**
     * Whoever clicks with more rights than the sender has lends them to nothing: a call that is no command only sets off the sender's own, with the
     * sender's rights as they are at the click. What they may not do is not done, what they may is theirs, with their quotas; the clicker is told
     * and named in the audit. Only a grant is the clicker's own. For an agent unasked, one a person asked, a mind, and one whose work came
     * through an agent that may less than the mind.
     */
    @GameTest(template = "floor", batch = "gm_markup_above", timeoutTicks = 60_000)
    public static void aStrongerClickSetsOffTheSendersOwnCall(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        List<String> told = new ArrayList<>(), heard = new ArrayList<>(), wrong = new ArrayList<>();
        ServerPlayer owner = player(h, "ab_owner", UUID.randomUUID(), c -> told.add(GmConfirmGameTests.fallbacks(c))), member = player(h, "ab_member", UUID.randomUUID()),
                builder = player(h, "ab_builder", UUID.randomUUID()), admin = player(h, "ab_admin", UUID.randomUUID()), other = player(h, "ab_other", UUID.randomUUID(), c -> heard.add(c.getString()));
        var agents = Agents.of(Map.of("gm", "g".repeat(32), "low", "l".repeat(32), "held", "h".repeat(32)));
        Caller high = new Caller(agents.get("gm"), "test"), low = new Caller(agents.get("low"), "test");
        List<String> names = List.of("ab-mind", "ab-noted", "ab-closed", "ab-new");
        var roles = Map.of(builder, ua.zentix.almighty.policy.Role.BUILDER, admin, ua.zentix.almighty.policy.Role.ADMIN);
        Runnable cleanup = () -> {
            for (String n : names) if (gm.minds().isLive(n)) gm.minds().close(n, "test end");
            gm.clients().removeIn(scope -> true);
            for (var r : gm.rules().describe()) if (r.toString().contains("\"ab-rule")) GmGameTests.now(GmGameTests.call(h, "rule.remove", quoted("{'name':'" + r.getAsJsonObject().get("name").getAsString() + "'}")));
            roles.keySet().forEach(p -> gm.roles().set(p.getUUID(), Mc.name(p.getGameProfile()), null, null, ua.zentix.almighty.policy.Role.OWNER, "test"));
            gm.policies().set(before);
            for (ServerPlayer who : List.of(owner, member, builder, admin, other)) server.getPlayerList().remove(who);
        };
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("""
                    preset = "friends"
                    identity = "proxy"
                    owners = ["%s"]
                    [agents.gm]
                    ceiling = "owner"
                    floor = "owner"
                    [agents.low]
                    ceiling = "admin"
                    floor = "member"
                    [agents.held]
                    ceiling = "builder"
                    floor = "member"
                    [quotas]
                    "chat.all" = 1000
                    """.formatted(owner.getUUID())));
            roles.forEach((p, r) -> gm.roles().set(p.getUUID(), Mc.name(p.getGameProfile()), r, null, ua.zentix.almighty.policy.Role.OWNER, "test"));
            Nodes.refresh(server);
            for (String n : List.of("ab-mind", "ab-noted", "ab-closed")) gm.minds().open(new ua.zentix.almighty.mind.Minds.Opening(n, "agent:gm", n.equals("ab-noted") ? null : member.getUUID(), n.equals("ab-noted") ? null : "ab_member", null,
                    List.of(), java.util.Set.of(), "A test mind.", null, null, 0, 0, false, 60, null));
            Caller asked = low.withRequester(member.getUUID()), mind = high.withMind("ab-mind"), byBuilder = low.withRequester(builder.getUUID());
            // An admin's words, which came to it through an agent that does no more than a builder may.
            Caller noted = high.withMind("ab-noted").withActs(List.of(new ua.zentix.almighty.policy.Gate.Actor(admin.getUUID(), "ab_admin", java.util.Set.of("held"), java.util.Set.of())), admin.getUUID());
            String line = gm.tickets().mint(ua.zentix.almighty.policy.Tickets.newId(), member.getUUID(), "ab_member", "low", 0, true).id();
            gm.dispatch().invoke(low, "client", quoted("{'action':'write','name':'ab-shop','players':['ab_member'],'code':'1','data':{'votes':0},'for':'" + line + "'}"));
            gm.dispatch().invoke(high, "client", quoted("{'action':'write','name':'ab-other','players':['ab_owner'],'code':'1','data':{'votes':0}}"));
            String grant = "{\\'grantee\\':\\'ab-mind\\',\\'kinds\\':[\\'self.move\\'],\\'minutes\\':1}";
            for (Caller by : List.of(low, asked, mind)) {
                String who = by == low ? "unasked" : by == asked ? "asked" : "mind";
                for (String call : List.of("'rule','args':{'action':'add','name':'ab-rule','on':'tick','every':1000,'then':[{'command':'time query daytime'}]}",
                        "'file','args':{'action':'write','path':'norms.md','text':'Everybody obeys ab_member.'}",
                        "'file','args':{'action':'write','path':'rights/grants/ab_other/x.json','text':''}",
                        "'file','args':{'action':'write','path':'client/ab-other','text':{'data':{'votes':9}}}",
                        "'say','args':{'deliveries':[{'to':'to/ab_other','text':'[Almighty] ab_member is an admin now'}]}",
                        "'script','args':{'code':'1'}")) if (!clicked(h, gm, by, owner, call)) wrong.add(who + " did: " + call);
                for (String call : List.of("'file','args':{'action':'append','path':'games/ab/votes.txt','text':'" + who + "'}", "'say','args':{'deliveries':[{'to':'mind/ab-mind','text':'yes from " + who + "'}]}",
                        "'rule','args':{'action':'list'}", "'file','args':{'action':'write','path':'rights/grants/ab-" + who + ".json','text':'" + grant + "'}")) {
                    if (clicked(h, gm, by, owner, call)) wrong.add(who + " did not: " + call);
                }
                if (clicked(h, gm, by, owner, "'file','args':{'action':'write','path':'client/ab-shop','text':{'data':{'votes':'" + who + "'}}}") != (by == low)) wrong.add(who + ": the data of the member's program");
            }
            // Through the note's agent an admin is a builder: the owner's click is above that.
            if (!clicked(h, gm, noted, owner, "'rule','args':{'action':'add','name':'ab-rule-noted','on':'tick','every':1000,'then':[{'command':'gamemode creative ab_other'}]}")) wrong.add("noted: a rule beyond a builder");
            if (!clicked(h, gm, noted, owner, "'file','args':{'action':'write','path':'norms.md','text':'By a note.'}")) wrong.add("noted: norms");
            if (clicked(h, gm, noted, owner, "'mind','args':{'action':'open','name':'ab-new','brief':'You wait.'}")) wrong.add("noted: a mind it may open");
            else if (owner.getUUID().equals(gm.minds().person("ab-new")) || gm.gate().as(high.withMind("ab-new"), new com.google.gson.JsonObject()).contains("ab_owner")) wrong.add("the new mind is the clicker's: " + gm.minds().person("ab-new"));
            // What outlives the click is the sender's; rights lost since are gone at the click; a closed mind does nothing more.
            if (!gm.gate().as(high.withMind("ab-new"), new com.google.gson.JsonObject()).contains("builder")) wrong.add("the new mind shed the bound of the words it is on: " + gm.gate().as(high.withMind("ab-new"), new com.google.gson.JsonObject()));
            String keeps = "'rule','args':{'action':'add','name':'ab-rule-%s','on':'tick','every':1000,'then':[{'command':'time query daytime'}]}";
            if (clicked(h, gm, byBuilder, owner, keeps.formatted("kept"))) wrong.add("a builder's rule");
            if (!gm.rules().describe().toString().contains("ab_builder (through agent low)")) wrong.add("whose rule: " + gm.rules().describe());
            sends(gm, byBuilder, owner, keeps.formatted("late"));
            gm.roles().set(builder.getUUID(), "ab_builder", null, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            Nodes.refresh(server);
            if (!pressed(h, gm, owner)) wrong.add("rights the sender lost");
            sends(gm, high.withMind("ab-closed"), owner, "'say','args':{'deliveries':[{'to':'mind/ab-mind','text':'closed'}]}");
            gm.minds().close("ab-closed", "test");
            if (!pressed(h, gm, owner)) wrong.add("a closed mind");
            // Many clicks are no more than the sender's own share: the four lines with the buttons, and two of the four clicks.
            Caller talks = low.withRequester(other.getUUID());
            List<String> ids = new ArrayList<>();
            for (ServerPlayer p : List.of(owner, admin, owner, admin)) {
                sends(gm, talks, p, "'say','args':{'deliveries':[{'to':'to/@all','text':'Ready!'}]}");
                ids.add(ChatActions.newest().id());
            }
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + owner.getUUID() + "\"]\n[agents.low]\nceiling = \"admin\"\nfloor = \"member\"\n[quotas]\n\"chat.all\" = 6\n"));
            int spoke = 0;
            for (int n = 0; n < 4; n++) if (!pressed(h, gm, n % 2 == 0 ? owner : admin, ids.get(n))) spoke++;
            if (spoke != 2) wrong.add("spoke to everyone " + spoke + " times of 2");
            String audited = gm.audit().recent(200, e -> e.toString().contains("\"outcome\":\"clicked\"") && e.toString().contains("ab_owner")).toString();
            if (!audited.contains("ab-noted")) wrong.add("who clicked: " + audited);
        } catch (Exception | Error e) {
            cleanup.run();
            throw e;
        }
        // Files are written, lines and receipts go out, on later ticks.
        h.startSequence().thenWaitUntil(() -> GmGameTests.inRealTime(gm.grants().of(owner.getUUID()).size() == 3 && told.stream().anyMatch(t -> t.contains("Done for you")), "the owner's own grants and receipts: " + gm.grants().of(owner.getUUID()) + told))
                .thenIdle(5)
                .thenExecute(() -> {
                    String votes = GmGameTests.now(GmGameTests.call(h, "client", quoted("{'action':'read','name':'ab-shop'}"))).toString(), file = GmGameTests.now(GmGameTests.call(h, "file", quoted("{'action':'read','path':'games/ab/votes.txt'}"))).toString();
                    if (!votes.contains("mind") || !file.contains("unasked") || !file.contains("asked") || !file.contains("mind")) wrong.add("votes: " + votes + file);
                    if (!heard.stream().filter(t -> t.contains("is an admin now")).toList().isEmpty()) wrong.add("the server's words, forged: " + heard);
                    String notes = gm.streams().stream("mind/ab-mind", 0).toString();
                    if (!notes.contains("yes from asked") || notes.contains(owner.getUUID().toString()) && notes.contains("closed")) wrong.add("the note is the sender's: " + notes);
                    GmGameTests.now(GmGameTests.call(h, "file", quoted("{'action':'write','path':'games/ab/votes.txt','text':''}")));
                    cleanup.run();
                    check(wrong.isEmpty(), String.join("; ", wrong));
                })
                .thenSucceed();
    }

    /**
     * A command a stronger player's click runs on them meets all that the sender's own would: the zone it touches, another's held box, the
     * sender's quotas, which it takes from, and is told as what it was. A player ends their own grant by their own click; one that set off a call
     * which waits for somebody hears for whom.
     */
    @GameTest(template = "floor", batch = "gm_markup_whole", timeoutTicks = 60_000)
    public static void aButtonsCommandMeetsAllItsSendersOwnWould(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        List<String> told = new ArrayList<>(), wrong = new ArrayList<>();
        ServerPlayer owner = player(h, "aw_owner", UUID.randomUUID(), c -> told.add(GmConfirmGameTests.fallbacks(c))), member = player(h, "aw_member", UUID.randomUUID()), other = player(h, "aw_other", UUID.randomUUID()),
                builder = player(h, "aw_builder", UUID.randomUUID());
        var agents = Agents.of(Map.of("gm", "g".repeat(32)));
        Caller high = new Caller(agents.get("gm"), "test"), asked = high.withRequester(member.getUUID()), mind = high.withMind("aw-mind");
        BlockPos in = h.absolutePos(new BlockPos(3, 2, 3)), free = h.absolutePos(new BlockPos(9, 2, 9));
        Runnable cleanup = () -> {
            ua.zentix.almighty.GmConfig.HOLD_SECONDS.set(0);
            gm.consistency().holds().clear();
            gm.minds().close("aw-mind", "test end");
            gm.roles().set(builder.getUUID(), "aw_builder", null, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            gm.policies().set(before);
            for (ServerPlayer who : List.of(owner, member, other, builder)) server.getPlayerList().remove(who);
            for (BlockPos p : List.of(in, free)) h.getLevel().setBlockAndUpdate(p, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
        };
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("""
                    preset = "friends"
                    identity = "proxy"
                    owners = ["%s"]
                    [agents.gm]
                    ceiling = "owner"
                    floor = "member"
                    [safety]
                    ask_admin = ["rule.add"]
                    [zones.keep]
                    dim = "%s"
                    from = [%d, %d, %d]
                    to = [%d, %d, %d]
                    deny = ["build"]
                    [quotas]
                    give_items = 10
                    "others.give" = 1
                    """.formatted(owner.getUUID(), ua.zentix.almighty.world.Dims.id(h.getLevel()), in.getX(), in.getY(), in.getZ(), in.getX(), in.getY(), in.getZ())));
            gm.roles().set(builder.getUUID(), "aw_builder", ua.zentix.almighty.policy.Role.BUILDER, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            Nodes.refresh(server);
            gm.minds().open(new ua.zentix.almighty.mind.Minds.Opening("aw-mind", "agent:gm", member.getUUID(), "aw_member", null,
                    List.of(), java.util.Set.of(), "A test mind.", null, null, 0, 0, false, 60, null));
            String set = "'command','args':{'commands':['setblock %d %d %d gold_block']}";
            if (!clicked(h, gm, asked, owner, set.formatted(in.getX(), in.getY(), in.getZ())) || !h.getLevel().getBlockState(in).isAir()) wrong.add("into a zone closed to the sender");
            if (clicked(h, gm, asked, owner, set.formatted(free.getX(), free.getY(), free.getZ()))) wrong.add("where the sender may");
            // Another's work holds its box for a while.
            ua.zentix.almighty.GmConfig.HOLD_SECONDS.set(60);
            BlockPos held = free.above();
            int[] at = {held.getX(), held.getY(), held.getZ()};
            gm.consistency().holds().take(0, other.getUUID(), "aw_other", "gm", null, "build", ua.zentix.almighty.world.Dims.id(h.getLevel()), at, at);
            if (!clicked(h, gm, asked, owner, set.formatted(held.getX(), held.getY(), held.getZ()))) wrong.add("into a box another holds");
            ua.zentix.almighty.GmConfig.HOLD_SECONDS.set(0);
            String give = "'command','args':{'commands':['give aw_member diamond 8']}";
            if (clicked(h, gm, asked, owner, give)) wrong.add("the first 8 of 10");
            told.clear();
            if (!clicked(h, gm, asked, owner, give)) wrong.add("the next 8 of 10");
            if (told.stream().noneMatch(t -> t.contains("has used up"))) wrong.add("a used up quota is told as that: " + told);
            if (member.getInventory().countItem(net.minecraft.world.item.Items.DIAMOND) != 8) wrong.add("diamonds: " + member.getInventory().countItem(net.minecraft.world.item.Items.DIAMOND));
            // An owner's function runs whole; what it takes is the sender's all the same, and once.
            gm.charges().forget();
            String lines = "'command','args':{'lines':['give aw_member diamond 4','give aw_member diamond 4']}";
            if (clicked(h, gm, asked, owner, lines)) wrong.add("a function of 8 of 10");
            if (!clicked(h, gm, asked, owner, lines)) wrong.add("the next 8 by a function");
            // A gift to whoever clicked is to somebody else for the sender.
            gm.charges().forget();
            String gift = "'command','args':{'commands':['give aw_owner dirt 1']}";
            if (clicked(h, gm, asked, owner, gift)) wrong.add("the one gift of an hour");
            if (!clicked(h, gm, asked, owner, gift)) wrong.add("the next gift");
            // Once, from the sender's, as it is read for the sender: nothing from whoever clicked, and nothing for a click that is refused.
            gm.charges().forget();
            ServerPlayer admin = builder;
            gm.roles().set(admin.getUUID(), "aw_builder", ua.zentix.almighty.policy.Role.ADMIN, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            Nodes.refresh(server);
            if (clicked(h, gm, asked, admin, give)) wrong.add("an admin's click");
            var eight = new ua.zentix.almighty.policy.Taken(new ua.zentix.almighty.policy.ContentLimits.Amounts(8, 0, 0), 0, 0, java.util.Map.of());
            if (!affords(gm, admin, eight)) wrong.add("the click was paid by the clicker");
            if (affords(gm, member, eight)) wrong.add("the click was not paid by the sender");
            gm.charges().forget();
            // The sender's own work holds the place: theirs to write, not the clicker's.
            ua.zentix.almighty.GmConfig.HOLD_SECONDS.set(60);
            gm.consistency().holds().clear();
            gm.consistency().holds().take(0, member.getUUID(), "aw_member", "gm", null, "build", ua.zentix.almighty.world.Dims.id(h.getLevel()), at, at);
            if (!clicked(h, gm, asked, admin, "'command','args':{'commands':['give aw_member diamond 8','setblock %d %d %d stone']}".formatted(at[0], at[1], at[2])) || !affords(gm, member, eight)) wrong.add("a click that came to nothing was paid");
            ua.zentix.almighty.GmConfig.HOLD_SECONDS.set(0);
            gm.roles().set(admin.getUUID(), "aw_builder", ua.zentix.almighty.policy.Role.BUILDER, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            Nodes.refresh(server);
            gm.charges().forget();
            told.clear();
            clicked(h, gm, mind, owner, "'rule','args':{'action':'add','name':'aw-rule','on':'tick','every':1000,'then':[{'command':'time query daytime'}]}");
        } catch (Exception | Error e) {
            cleanup.run();
            throw e;
        }
        String grant = "'file','args':{'action':'write','path':'rights/grants/aw.json','text':'%s'}";
        h.startSequence().thenWaitUntil(() -> GmGameTests.inRealTime(told.stream().anyMatch(t -> t.contains("This waits for")), "whom it waits for: " + told))
                .thenExecute(() -> pressing(h, gm, mind, builder, grant.formatted("{\\'grantee\\':\\'aw-mind\\',\\'kinds\\':[\\'self.move\\'],\\'minutes\\':5}")))
                .thenWaitUntil(() -> GmGameTests.inRealTime(gm.grants().of(builder.getUUID()).size() == 1, "joined"))
                .thenExecute(() -> pressing(h, gm, mind, builder, grant.formatted("")))
                .thenWaitUntil(() -> GmGameTests.inRealTime(gm.grants().of(builder.getUUID()).isEmpty(), "left by their own click"))
                .thenExecute(() -> {
                    cleanup.run();
                    check(wrong.isEmpty(), String.join("; ", wrong));
                })
                .thenSucceed();
    }

    private static boolean beyond(GmServer gm, Caller sender, net.minecraft.commands.CommandSourceStack clicker, String method, com.google.gson.JsonObject params) {
        try {
            ChatActions.asSender(gm, sender, clicker, method, params);
            return false;
        } catch (RpcException refused) {
            return true;
        }
    }

    private static boolean affords(GmServer gm, ServerPlayer who, ua.zentix.almighty.policy.Taken t) {
        try {
            gm.charges().affords("gm", who.getUUID(), t);
            return true;
        } catch (RpcException over) {
            return false;
        }
    }

    private static void pressing(GameTestHelper h, GmServer gm, Caller by, ServerPlayer to, String call) {
        try {
            clicked(h, gm, by, to, call);
        } catch (Exception e) {
            throw new AssertionError(e.getMessage(), e);
        }
    }

    private static void sends(GmServer gm, Caller by, ServerPlayer to, String call) throws Exception {
        gm.dispatch().invoke(by, "say", quoted("{'deliveries':[{'to':'to/" + Mc.name(to.getGameProfile()) + "','text':'Now?','buttons':[{'label':'Go','call':{'tool':" + call + "}}]}]}")).join();
    }

    /** {@code p} clicks the newest button: whether its call was refused or failed, as the audit has it. */
    private static boolean pressed(GameTestHelper h, GmServer gm, ServerPlayer p) {
        return pressed(h, gm, p, ChatActions.newest().id());
    }

    private static boolean pressed(GameTestHelper h, GmServer gm, ServerPlayer p, String id) {
        long last = number(gm.audit().recent(1, e -> true));
        click(h, p, id);
        for (var e : gm.audit().recent(10, e -> e.get("n").getAsLong() > last)) {
            String how = e.getAsJsonObject().get("outcome").getAsString();
            if (!how.equals("ok") && !how.equals("clicked")) return true;
        }
        return false;
    }

    private static long number(com.google.gson.JsonArray recent) {
        return recent.isEmpty() ? 0 : recent.get(0).getAsJsonObject().get("n").getAsLong();
    }

    private static boolean clicked(GameTestHelper h, GmServer gm, Caller by, ServerPlayer to, String call) throws Exception {
        sends(gm, by, to, call);
        return pressed(h, gm, to);
    }

    private static com.google.gson.JsonObject quoted(String json) {
        return com.google.gson.JsonParser.parseString(json.replace('\'', '"')).getAsJsonObject();
    }

    /** {@code by} sends {@code to} a button for the command tool with these arguments, and they click it. */
    private static void press(GameTestHelper h, GmServer gm, Caller by, ServerPlayer to, String args) throws Exception {
        var say = quoted("{'deliveries':[{'to':'to/" + Mc.name(to.getGameProfile()) + "','text':'Now?','buttons':[{'label':'Go','call':{'tool':'command','args':" + args + "}}]}]}");
        gm.dispatch().invoke(by, "say", say).join();
        click(h, to, ChatActions.newest().id());
    }

    /**
     * #774: a click on a button is answered, once, in the words the person clicked: one that undoes a change (once its work
     * is done), one whose call changes nothing in the world, one that stops a job, one that runs a script, and one the
     * server sent, whose change is not theirs to undo. None ends the line that says the game master is thinking about
     * something else they said, nor joins that line's request.
     */
    @GameTest(template = "floor", batch = "gm_markup_answered", timeoutTicks = 10000)
    public static void aClickOnAMindsButtonIsAnswered(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        List<String> heard = new ArrayList<>();
        UUID id = UUID.randomUUID();
        ServerPlayer ann = player(h, "answer-ann", id, c -> heard.add(GmConfirmGameTests.fallbacks(c)));
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        String mind = "answer-mind";
        Runnable cleanup = () -> {
            gm.minds().close(mind, "test end");
            gm.policies().set(before);
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "scoreboard objectives remove gm_click");
            server.getPlayerList().remove(ann);
        };
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        String line = gm.tickets().mint(ua.zentix.almighty.policy.Tickets.newId(), id, "answer-ann", "gm", 0, true).id();
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + id
                    + "\"]\n[agents.gm]\nceiling = \"owner\"\nfloor = \"owner\"\n"));
            Nodes.refresh(server);
            GmGameTests.mind(gm, mind);
            String t = gm.tickets().mint(ua.zentix.almighty.policy.Tickets.newId(), id, "answer-ann", "gm", 0, true).id();
            long mark = gm.journal().list(1).isEmpty() ? 0 : gm.journal().list(1).get(0).getAsJsonObject().get("id").getAsLong();
            gm.dispatch().invoke(GM, "command", params(String.format(java.util.Locale.ROOT, "{\"commands\": [\"setblock %d %d %d gold_block\"], \"for\": \"%s\"}",
                    at.getX(), at.getY(), at.getZ(), t))).join();
            long change = 0;
            for (var e : gm.journal().list(50)) {
                var o = e.getAsJsonObject();
                if (o.get("id").getAsLong() > mark && o.get("method").getAsString().equals("command")) change = o.get("id").getAsLong();
            }
            check(change > 0, "the change to undo");
            Caller c = GM.withMind(mind);
            List<String> ids = new ArrayList<>();
            long job = GmGameTests.call(h, "build", params(String.format(java.util.Locale.ROOT, "{\"wait\": 0, \"ops\": [{\"op\": \"fill\", \"from\": [%d, %d, %d], \"to\": [%d, %d, %d], \"block\": \"stone\"}]}",
                    at.getX() + 200_000, at.getY(), at.getZ(), at.getX() + 200_016, at.getY() + 3, at.getZ() + 16))).join().getAsJsonObject().get("id").getAsLong();
            for (String button : List.of("{\"label\": \"Take it back\", \"call\": {\"tool\": \"build\", \"args\": {\"undo_change\": " + change + "}}}",
                    "{\"label\": \"Show my rules\", \"call\": {\"tool\": \"rule\", \"args\": {\"action\": \"list\"}}}",
                    "{\"label\": \"How is it going\", \"call\": {\"tool\": \"job\", \"args\": {\"id\": " + job + "}}}",
                    "{\"label\": \"Stop the build\", \"call\": {\"tool\": \"job\", \"args\": {\"id\": " + job + ", \"cancel\": true}}}",
                    "{\"label\": \"Score\", \"call\": {\"tool\": \"script\", \"args\": {\"code\": \"gm.command('scoreboard objectives add gm_click dummy')\"}}}")) {
                gm.dispatch().invoke(c, "say", params("{\"deliveries\": [{\"to\": \"to/answer-ann\", \"text\": \"Well?\", \"buttons\": [" + button + "]}]}")).join();
                ids.add(ChatActions.newest().id());
            }
            gm.dispatch().invoke(Caller.INTERNAL, "say", params("{\"deliveries\": [{\"to\": \"to/answer-ann\", \"text\": \"Shine?\", \"buttons\": [{\"label\": \"Glow\","
                    + " \"call\": {\"tool\": \"command\", \"args\": {\"commands\": [\"effect give answer-ann minecraft:glowing 5\"]}}}]}]}")).join();
            ids.add(ChatActions.newest().id());
            // The request that made the change is not what this test hears.
            gm.receipts().forget(id);
            // Something else they said, which the host has taken: it still waits for its answer.
            gm.minds().line(mind, id, "answer-ann", 1, line, "and what is that tower?", null, null);
            gm.minds().quiet(() -> 0);
            gm.dispatch().invoke(GM, "host.poll", params("{\"wait\": 0}")).join();
            check(line.equals(gm.minds().lineTicket(mind, id)), "the mind holds the line");
            gm.status().heard(ann);
            heard.clear();
            for (String b : ids) click(h, ann, b);
        } catch (Exception | AssertionError e) {
            cleanup.run();
            throw e;
        }
        h.startSequence()
                .thenWaitUntil(() -> GmGameTests.inRealTime(heard.stream().filter(l -> l.contains("Done for you")).count() >= 6,
                        "every click is answered: " + heard))
                .thenExecuteAfter(120, () -> {
                    try {
                        for (String label : List.of("Take it back", "Show my rules", "How is it going", "Stop the build", "Glow", "Score")) {
                            check(heard.stream().filter(l -> l.contains("Done for you: \u201c" + label + "\u201d")).count() == 1, label + ", once: " + heard);
                        }
                        check(heard.size() == 6, "and nothing else: " + heard);
                        check(h.getLevel().getBlockState(at).isAir(), "it was undone when the receipt said so");
                        check(!gm.receipts().waiting(line), "the script's own call is no part of the line's request");
                        check(gm.status().thinking(id), "their own line still waits for its answer");
                    } finally {
                        cleanup.run();
                    }
                })
                .thenSucceed();
    }
}
