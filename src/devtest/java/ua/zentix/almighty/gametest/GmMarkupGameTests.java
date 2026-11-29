package ua.zentix.almighty.gametest;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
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
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Nodes;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;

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

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    private static List<Style> styles(Component c, String text) {
        List<Style> out = new ArrayList<>();
        c.visit((style, t) -> {
            if (t.contains(text)) out.add(style);
            return Optional.empty();
        }, Style.EMPTY);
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
        boolean[] found = {false};
        c.visit((style, t) -> {
            if (Mc.runCommand(command).equals(style.getClickEvent())) found[0] = true;
            return Optional.empty();
        }, Style.EMPTY);
        return found[0];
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
            // Verified players (GameTest runs offline): their op levels count.
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\nidentity = \"proxy\""));
            // Not operators: vanilla's /tp needs level 2, which a button's own teleport has for its clicker.
            Nodes.refresh(server);
            BlockPos start = h.absolutePos(new BlockPos(1, 2, 1)), target = h.absolutePos(new BlockPos(3, 2, 3));
            alex.teleportTo(start.getX() + 0.5, start.getY(), start.getZ() + 0.5);
            bob.teleportTo(start.getX() + 0.5, start.getY(), start.getZ() + 0.5);
            gm.dispatch().invoke(GM, "say", params("{\"text\": \"Go <action:tp %d %d %d>here</action>\", \"to\": [\"markup-alex\"]}",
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
            gm.dispatch().invoke(GM, "say", params("{\"text\": \"<coords:%d %d %d>\"}", target.getX(), target.getY(), target.getZ())).join();
            String broadcast = ChatActions.newest().id();
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "execute as markup-bob run almighty act " + broadcast);
            check(at(bob, start), "only the player's own click");
            click(h, bob, broadcast);
            check(at(bob, target), "a broadcast's button works for each recipient");
            // Expiry.
            gm.dispatch().invoke(GM, "say", params("{\"text\": \"<coords:%d %d %d>\", \"to\": [\"markup-alex\"]}", target.getX(), target.getY(), target.getZ())).join();
            String old = ChatActions.newest().id();
            long now = System.currentTimeMillis();
            ChatActions.clock(() -> now + ChatActions.TTL_MS + 1);
            check(ChatActions.act(alex.createCommandSourceStack(), old) == 0 && at(alex, start), "expired after 10 minutes");
            ChatActions.clock(null);
            // A Sable plot coordinate: the deny list refuses the teleport as it refuses the agent's own command.
            gm.dispatch().invoke(GM, "say", params("{\"text\": \"<action:tp 20000100 64 0>far</action>\", \"to\": [\"markup-alex\"]}")).join();
            click(h, alex, ChatActions.newest().id());
            check(at(alex, start), "a far coordinate is refused: " + alex.position());
            var last = gm.audit().recent(1, e -> e.get("method").getAsString().equals("command"));
            check(!last.isEmpty() && last.get(0).getAsJsonObject().get("outcome").getAsString().equals("denied")
                    && last.get(0).getAsJsonObject().get("requester").getAsString().equals(alex.getUUID().toString()),
                    "by the deny list, as the player's request: " + last);
            // A line said for Alex's request but sent to Bob: Bob's click is Bob's request, not Alex's (receipts,
            // journal, refusal cool-down), and its ticket ends with the call.
            bob.teleportTo(start.getX() + 0.5, start.getY(), start.getZ() + 0.5);
            // Speaking to another player for Alex's request needs Alex's speak.all (an admin's).
            Gt.op(server, alex.getGameProfile(), 3);
            Nodes.refresh(server);
            String forAlex = gm.tickets().mint(ua.zentix.almighty.policy.Tickets.newId(), alex.getUUID(), "markup-alex", "gm", 0, true).id();
            gm.dispatch().invoke(GM, "say", params("{\"text\": \"<coords:%d %d %d>\", \"to\": [\"markup-bob\"], \"for\": \"%s\"}",
                    target.getX(), target.getY(), target.getZ(), forAlex)).join();
            int tickets = gm.tickets().size();
            click(h, bob, ChatActions.newest().id());
            check(at(bob, target), "Bob's click teleports Bob");
            var bobs = gm.audit().recent(1, e -> e.get("method").getAsString().equals("command"));
            check(bobs.get(0).getAsJsonObject().get("requester").getAsString().equals(bob.getUUID().toString()), "the clicker is the requester: " + bobs);
            check(gm.tickets().size() == tickets, "the click's ticket is forgotten after its call");
        } finally {
            gm.policies().set(before);
            ChatActions.clock(null);
            Gt.deop(server, alex.getGameProfile());
            Gt.deop(server, bob.getGameProfile());
            server.getPlayerList().remove(alex);
            server.getPlayerList().remove(bob);
        }
        h.succeed();
    }
}
