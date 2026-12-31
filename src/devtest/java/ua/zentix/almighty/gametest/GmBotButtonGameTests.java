package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.act.ChatActions;
import ua.zentix.almighty.bot.Bot;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Confirmations;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.Role;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static ua.zentix.almighty.gametest.GmGameTests.call;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.now;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/** Bots and what is clicked: buttons in the chat, a dialog's, the game master's own; and that no press of theirs is a person's word. */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmBotButtonGameTests {
    private GmBotButtonGameTests() {}

    private static final int GROUND = 2;

    private static Bot spawn(GameTestHelper h, Caller by, String name) throws Exception {
        Vec3 v = h.absoluteVec(new Vec3(10.5, GROUND, 10.5));
        now(gm(h).dispatch().invoke(by, "bot.spawn", params("{\"name\":\"%s\",\"pos\":%s,\"gamemode\":\"survival\"}", name,
                String.format(Locale.ROOT, "[%.4f,%.4f,%.4f]", v.x, v.y, v.z))));
        Bot bot = gm(h).bots().find(name);
        check(bot != null && bot.online(), "bot is missing from the list");
        return bot;
    }

    private static CompletableFuture<JsonElement> act(GameTestHelper h, Caller by, String name, String actions) {
        try {
            return gm(h).dispatch().invoke(by, "bot.act", params("{\"name\":\"%s\",\"actions\":%s,\"wait\":50}", name, actions));
        } catch (RpcException e) {
            throw new AssertionError(e.getMessage(), e);
        }
    }

    private static JsonArray results(CompletableFuture<JsonElement> f) {
        check(f.isDone(), "still running");
        return GmGameTests.steps(f.join().getAsJsonObject());
    }

    private static JsonObject at(JsonArray results, int i) {
        return results.get(i).getAsJsonObject();
    }

    private static Component button(String label, ClickEvent click) {
        return Component.literal(label).withStyle(s -> s.withClickEvent(click));
    }

    private static void server(GameTestHelper h, String command) {
        var server = h.getLevel().getServer();
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), command);
    }

    private static int score(GameTestHelper h, ServerPlayer p, String objective) {
        var board = h.getLevel().getScoreboard();
        var info = board.getPlayerScoreInfo(p, board.getObjective(objective));
        return info == null ? 0 : info.value();
    }

    /** A bot reads what can be clicked in a line and presses it by its words or its number: with its own rights, whoever wrote the button. */
    @GameTest(template = "field", batch = "gm_bot_button", timeoutTicks = 200, skyAccess = true)
    public static void aBotPressesAButtonInTheChat(GameTestHelper h) throws Exception {
        Bot bot = spawn(h, Caller.INTERNAL, "GmTestPress");
        ServerPlayer p = bot.player();
        server(h, "scoreboard objectives add gm_press trigger");
        server(h, "scoreboard players enable GmTestPress gm_press");
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        JsonObject[] line = new JsonObject[1];
        h.startSequence()
                .thenWaitUntil(() -> check(bot.ticks() >= 2, "its first ticks"))
                .thenExecute(() -> {
                    ClickEvent vote = Mc.runCommand("/trigger gm_press set 7");
                    p.sendSystemMessage(Component.literal("Vote: ").append(button("Yes, ", vote).copy().withStyle(ChatFormatting.GREEN)).append(button("please", vote))
                            .append(" or ").append(button("the rules", Mc.openUrl("https://example.org/rules"))));
                    p.sendSystemMessage(Component.literal("Free: ").append(button("creative", Mc.runCommand("/gamemode creative"))));
                    f.add(act(h, Caller.INTERNAL, "GmTestPress", "[{\"wait\":2},{\"press_button\":\"yes, PLEASE\"},{\"press_button\":\"the rules\"},{\"press_button\":0},{\"press_button\":\"no such\"}]"));
                })
                .thenWaitUntil(() -> results(f.get(0)))
                .thenExecute(() -> {
                    for (JsonElement e : bot.describe(0).getAsJsonArray("inbox")) if (e.getAsJsonObject().get("text").getAsString().startsWith("Vote")) line[0] = e.getAsJsonObject();
                    int score = score(h, p, "gm_press");
                    GameType mode = p.gameMode.getGameModeForPlayer();
                    server(h, "scoreboard objectives remove gm_press");
                    now(call(h, "bot.remove", params("{\"name\":\"GmTestPress\"}")));
                    JsonArray r = results(f.get(0));
                    check(line[0].getAsJsonArray("buttons").size() == 2 && line[0].getAsJsonArray("buttons").get(0).getAsJsonObject().get("label").getAsString().equals("Yes, please"), "one button of two parts, and a link: " + line[0]);
                    check(score == 7, "its command ran as the bot: " + score + " " + r);
                    check(at(r, 2).has("only_shown") && at(r, 2).get("value").getAsString().equals("https://example.org/rules"), "a link is told: " + r);
                    check(at(r, 3).get("pressed").getAsString().equals("creative") && mode == GameType.SURVIVAL, "a button gives no right the bot lacks: " + mode + " " + r);
                    check(at(r, 4).has("ignored") && at(r, 4).get("buttons").toString().contains("creative"), "what there is instead: " + r);
                })
                .thenSucceed();
    }

    /** The game master's own button, pressed by a bot, acts on the bot with the bot's rights, and never beyond whoever drives it. */
    @GameTest(template = "field", batch = "gm_bot_button_own", timeoutTicks = 300, skyAccess = true)
    public static void theGameMastersButtonRunsAsTheBot(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        Caller low = new Caller(Agents.of(Map.of("low", "l".repeat(32))).get("low"), "test");
        Caller high = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"owner\"\n[agents.low]\nceiling = \"admin\"\nfloor = \"member\"\n"));
        Nodes.refresh(h.getLevel().getServer());
        Bot bot = spawn(h, low, "GmTestOwn");
        ServerPlayer p = bot.player();
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        List<GameType> modes = new ArrayList<>();
        BlockPos there = h.absolutePos(new BlockPos(5, GROUND, 5));
        BlockPos[] stood = new BlockPos[1];
        String creative = "gamemode creative @s", press = "[{\"wait\":2},{\"press_button\":\"Go\"},{\"wait\":3}]";
        Runnable done = () -> {
            gm.roles().set(p.getUUID(), "GmTestOwn", null, null, Role.OWNER, "test");
            now(call(h, "bot.remove", params("{\"name\":\"GmTestOwn\"}")));
            gm.policies().set(before);
        };
        h.startSequence()
                .thenWaitUntil(() -> check(bot.ticks() >= 2, "its first ticks"))
                .thenExecute(() -> {
                    say(gm, high, "tp @s " + there.getX() + " " + there.getY() + " " + there.getZ());
                    f.add(act(h, low, "GmTestOwn", press));
                })
                .thenWaitUntil(() -> results(f.get(0)))
                .thenExecute(() -> {
                    stood[0] = p.blockPosition();
                    // The owner's own hand on the bot lends it nothing.
                    say(gm, high, creative);
                    f.add(act(h, Caller.INTERNAL, "GmTestOwn", press));
                })
                .thenWaitUntil(() -> results(f.get(1)))
                .thenExecute(() -> {
                    modes.add(p.gameMode.getGameModeForPlayer());
                    gm.roles().set(p.getUUID(), "GmTestOwn", Role.BUILDER, null, Role.OWNER, "test");
                    Nodes.refresh(h.getLevel().getServer());
                    say(gm, high, creative);
                    f.add(act(h, low, "GmTestOwn", press));
                })
                .thenWaitUntil(() -> results(f.get(2)))
                .thenExecute(() -> {
                    modes.add(p.gameMode.getGameModeForPlayer());
                    say(gm, high, creative);
                    f.add(act(h, Caller.INTERNAL, "GmTestOwn", press));
                })
                .thenWaitUntil(() -> results(f.get(3)))
                .thenExecute(() -> {
                    modes.add(p.gameMode.getGameModeForPlayer());
                    String told = bot.describe(0).get("inbox").toString();
                    done.run();
                    check(stood[0].equals(there), "the bot itself went there: " + stood[0] + " " + f.get(0).join() + told);
                    check(modes.equals(List.of(GameType.SURVIVAL, GameType.SURVIVAL, GameType.CREATIVE)),
                            "a member's hand, then a builder's moved by a member, then a builder's: " + modes + told);
                })
                .thenSucceed();
    }

    private static void say(GmServer gm, Caller by, String command) {
        try {
            now(gm.dispatch().invoke(by, "say", params("{\"deliveries\":[{\"to\":\"to/GmTestOwn\",\"text\":\"Now?\",\"buttons\":[{\"label\":\"Go\",\"call\":{\"tool\":\"command\",\"args\":{\"commands\":[\"%s\"]}}}]}]}", command)));
        } catch (RpcException e) {
            throw new AssertionError(e.getMessage(), e);
        }
    }

    /**
     * Nothing a bot presses or types is a person's own word, though the question was put to it and the owner drives it: a yes to
     * a question is not given (by the button, by the command however it came, by a dialog), and a button that would write the
     * presser's consent writes none.
     */
    @GameTest(template = "field", batch = "gm_bot_button_consent", timeoutTicks = 300, skyAccess = true)
    public static void aBotsPressIsNobodysConsent(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        Caller high = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"admin\"\nfloor = \"member\"\n"));
        Nodes.refresh(h.getLevel().getServer());
        String judge = "bb-judge";
        GmGameTests.mind(gm, judge);
        Bot bot = spawn(h, Caller.INTERNAL, "GmTestConsent");
        ServerPlayer p = bot.player();
        CompletableFuture<?>[] typed = new CompletableFuture<?>[1];
        JsonObject asked = params("{\"commands\":[\"say consented\"]}");
        Confirmations.Pending question = gm.decisions().confirmations().ask(Confirmations.Kind.REQUESTER, high, "command", asked, p.getUUID(), Node.COMMAND, p.getUUID(), "GmTestConsent");
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        h.startSequence()
                .thenWaitUntil(() -> check(bot.ticks() >= 2, "its first ticks"))
                .thenExecute(() -> {
                    now(as(gm, high.withMind(judge), "say", params("{\"deliveries\":[{\"to\":\"to/GmTestConsent\",\"text\":\"Join?\",\"buttons\":[{\"label\":\"Join\",\"call\":{\"tool\":\"file\",\"args\":"
                            + "{\"action\":\"write\",\"path\":\"rights/grants/bb.json\",\"text\":\"{\\\"grantee\\\":\\\"bb-judge\\\",\\\"kinds\\\":[\\\"self.move\\\"],\\\"minutes\\\":1}\"}}}]}]}")));
                    check(ChatActions.newest().recipients().contains(p.getUUID()), "the bot was sent the button");
                    p.sendSystemMessage(button("Allow", Mc.runCommand("/almighty confirm " + question.nonce())));
                    f.add(act(h, Caller.INTERNAL, "GmTestConsent", "[{\"wait\":2},{\"press_button\":\"Join\"},{\"wait\":3},{\"press_button\":\"Allow\"}]"));
                })
                .thenWaitUntil(() -> results(f.get(0)))
                .thenExecute(() -> {
                    typed[0] = act(h, Caller.INTERNAL, "GmTestConsent", "[{\"chat\":\"/almighty confirm " + question.nonce() + "\"}]");
                    // As a menu of a plugin would run it for whoever clicked there: past the steps.
                    h.getLevel().getServer().getCommands().performPrefixedCommand(p.createCommandSourceStack(), "almighty confirm " + question.nonce());
                    if (ua.zentix.almighty.platform.Dialogs.confirm(p, Component.literal("?"), Component.literal("Sure?"), "/almighty confirm " + question.nonce(), "/almighty deny " + question.nonce(),
                            Component.literal("Yes"), Component.literal("No"), Component.literal("Later"))) {
                        f.add(act(h, Caller.INTERNAL, "GmTestConsent", "[{\"wait\":2},{\"press_button\":\"Yes\"}]"));
                    }
                })
                .thenWaitUntil(() -> {
                    results(f.getLast());
                    check(typed[0].isDone(), "still running");
                })
                .thenExecute(() -> {
                    var answer = gm.decisions().decide(question.nonce(), p, true);
                    var consents = gm.grants().of(p.getUUID());
                    boolean waits = gm.decisions().decide(question.nonce(), null, false).decided();
                    now(call(h, "bot.remove", params("{\"name\":\"GmTestConsent\"}")));
                    gm.minds().close(judge, "test end");
                    gm.policies().set(before);
                    JsonArray r = results(f.get(0));
                    check(at(r, 1).get("pressed").getAsString().equals("Join") && consents.isEmpty(), "no consent is written: " + consents + r);
                    check(at(r, 3).has("refused") && typed[0].isCompletedExceptionally(), "neither the button nor the words: " + r);
                    if (f.size() > 1) check(at(results(f.get(1)), 1).has("refused"), "nor the dialog: " + results(f.get(1)));
                    check(!answer.decided() && waits, "the question still waited for a person: " + answer.log());
                })
                .thenSucceed();
    }

    private static CompletableFuture<JsonElement> as(GmServer gm, Caller by, String method, JsonObject p) {
        try {
            return gm.dispatch().invoke(by, method, p);
        } catch (RpcException e) {
            throw new AssertionError(e.getMessage(), e);
        }
    }

    //? if >=26.1 {
    /*// A bot reads a dialog and answers it as its screen would: what the inputs hold goes where the button's template puts it; Escape closes it.
    @GameTest(template = "field", batch = "gm_bot_dialog", timeoutTicks = 200, skyAccess = true)
    public static void aBotAnswersADialog(GameTestHelper h) throws Exception {
        Bot bot = spawn(h, Caller.INTERNAL, "GmTestDialog");
        ServerPlayer p = bot.player();
        server(h, "scoreboard objectives add gm_dialog trigger");
        server(h, "scoreboard players enable GmTestDialog gm_dialog");
        String dialog = "dialog show GmTestDialog {type:\"minecraft:multi_action\",title:\"Shop\",body:{type:\"minecraft:plain_message\",contents:\"How many?\"},"
                + "inputs:[{type:\"minecraft:number_range\",key:\"n\",label:\"n\",start:1,end:9,step:1}],"
                + "actions:[{label:\"Buy\",action:{type:\"minecraft:dynamic/run_command\",template:\"trigger gm_dialog set $(n)\"}}]}";
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        JsonObject[] seen = new JsonObject[2];
        h.startSequence()
                .thenWaitUntil(() -> check(bot.ticks() >= 2, "its first ticks"))
                .thenExecute(() -> server(h, dialog))
                .thenIdle(3)
                .thenExecute(() -> {
                    seen[0] = bot.describe(0);
                    f.add(act(h, Caller.INTERNAL, "GmTestDialog", "[{\"press_button\":\"buy\",\"with\":{\"n\":4}}]"));
                })
                .thenWaitUntil(() -> results(f.get(0)))
                .thenExecute(() -> {
                    seen[1] = bot.describe(0);
                    server(h, dialog);
                    f.add(act(h, Caller.INTERNAL, "GmTestDialog", "[{\"wait\":2},{\"close\":true},{\"close\":true}]"));
                })
                .thenWaitUntil(() -> results(f.get(1)))
                .thenExecute(() -> {
                    int score = score(h, p, "gm_dialog");
                    server(h, "scoreboard objectives remove gm_dialog");
                    now(call(h, "bot.remove", params("{\"name\":\"GmTestDialog\"}")));
                    JsonObject d = seen[0].getAsJsonObject("dialog");
                    check(d.get("title").getAsString().equals("Shop") && d.get("text").toString().contains("How many?") && d.get("inputs").toString().contains("\"to\":9"), "read: " + d);
                    check(score == 4 && !seen[1].has("dialog"), "four, and it closed: " + score + " " + f.get(0).join());
                    check(!at(results(f.get(1)), 1).has("ignored") && at(results(f.get(1)), 2).has("ignored"), "closed once: " + f.get(1).join());
                })
                .thenSucceed();
    }
    *///?}
}
