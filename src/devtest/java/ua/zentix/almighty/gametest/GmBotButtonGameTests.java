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
            return CompletableFuture.failedFuture(e);
        }
    }

    private static JsonArray results(CompletableFuture<JsonElement> f) {
        check(f.isDone(), "still running");
        return GmGameTests.steps(f.join().getAsJsonObject());
    }

    private static JsonObject at(JsonArray results, int i) {
        return results.get(i).getAsJsonObject();
    }

    /** The words on the button step {@code i} pressed; "" for none. */
    private static String pressed(JsonArray results, int i) {
        return ua.zentix.almighty.platform.JsonFields.string(at(results, i), "pressed", "");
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
                    check(pressed(r, 3).equals("creative") && mode == GameType.SURVIVAL, "a button gives no right the bot lacks: " + mode + " " + r);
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
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"offline\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"owner\"\n[agents.low]\nceiling = \"admin\"\nfloor = \"member\"\n"));
        Nodes.refresh(h.getLevel().getServer());
        Bot bot = spawn(h, low, "GmTestOwn");
        ServerPlayer p = bot.player();
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        List<GameType> modes = new ArrayList<>();
        BlockPos there = h.absolutePos(new BlockPos(5, GROUND, 5));
        BlockPos[] stood = new BlockPos[1];
        String creative = "gamemode creative @s", press = "[{\"wait\":2},{\"press_button\":\"Go\"}]";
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
     * presser's consent writes none, nor one of the server's own that would write somebody else's. The same button pressed by a person, and
     * the same consent written by the server itself, are written: it is the hand that makes the difference.
     */
    @GameTest(template = "field", batch = "gm_bot_button_consent", timeoutTicks = 300, skyAccess = true)
    public static void aBotsPressIsNobodysConsent(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        Caller high = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"offline\"\n[agents.gm]\nceiling = \"admin\"\nfloor = \"member\"\n"));
        Nodes.refresh(h.getLevel().getServer());
        String judge = "bb-judge";
        GmGameTests.mind(gm, judge);
        Bot bot = spawn(h, Caller.INTERNAL, "GmTestConsent");
        ServerPlayer p = bot.player();
        // Every right there is but the owner's: what is refused below is refused to the hand, not to its role.
        gm.roles().set(p.getUUID(), "GmTestConsent", Role.ADMIN, null, Role.OWNER, "test");
        Nodes.refresh(h.getLevel().getServer());
        ServerPlayer ann = GmGameTests.player(h, "bc_ann", java.util.UUID.randomUUID());
        String join = "{\"deliveries\":[{\"to\":\"to/%s\",\"text\":\"Join?\",\"buttons\":[{\"label\":\"Join\",\"call\":{\"tool\":\"file\",\"args\":{\"action\":\"write\",\"path\":\"rights/grants/bb.json\","
                + "\"text\":\"{\\\"grantee\\\":\\\"bb-judge\\\",\\\"kinds\\\":[\\\"self.move\\\"],\\\"minutes\\\":1}\"}}}]}]}";
        // Of the server's own: it names whose consent it is.
        String named = "{\"grantor\":\"bc_ann\",\"grantor_id\":\"" + ann.getUUID() + "\",\"grantee\":\"bb-judge\",\"kinds\":[\"self.move\"],\"minutes\":1}";
        JsonObject write = params("{\"action\":\"write\",\"path\":\"rights/grants/bc_ann/bb.json\"}");
        write.addProperty("text", named);
        JsonObject sign = params("{\"deliveries\":[{\"to\":\"to/GmTestConsent\",\"text\":\"Sign?\",\"buttons\":[{\"label\":\"Sign\",\"call\":{\"tool\":\"file\"}}]}]}");
        sign.getAsJsonArray("deliveries").get(0).getAsJsonObject().getAsJsonArray("buttons").get(0).getAsJsonObject().getAsJsonObject("call").add("args", write);
        List<CompletableFuture<JsonElement>> typed = new ArrayList<>();
        boolean[] wrote = new boolean[3];
        JsonObject asked = params("{\"commands\":[\"say consented\"]}");
        Confirmations.Pending question = gm.decisions().confirmations().ask(Confirmations.Kind.REQUESTER, high, "command", asked, p.getUUID(), Node.COMMAND, p.getUUID(), "GmTestConsent");
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        h.startSequence()
                .thenWaitUntil(() -> check(bot.ticks() >= 2, "its first ticks"))
                .thenExecute(() -> {
                    now(as(gm, high.withMind(judge), "say", params(join, "GmTestConsent")));
                    check(ChatActions.newest().recipients().contains(p.getUUID()), "the bot was sent the button");
                    now(as(gm, Caller.INTERNAL, "say", sign));
                    p.sendSystemMessage(button("Allow", Mc.runCommand("/almighty confirm " + question.nonce())));
                    f.add(act(h, Caller.INTERNAL, "GmTestConsent", "[{\"wait\":2},{\"press_button\":\"Join\"},{\"press_button\":\"Sign\"},{\"wait\":3},{\"press_button\":\"Allow\"}]"));
                })
                .thenWaitUntil(() -> results(f.get(0)))
                .thenExecute(() -> {
                    wrote[0] = !gm.grants().of(p.getUUID()).isEmpty() || !gm.grants().of(ann.getUUID()).isEmpty();
                    for (String as : List.of("", "execute as @s run ", "execute as bc_ann run ")) {
                        typed.add(act(h, Caller.INTERNAL, "GmTestConsent", "[{\"chat\":\"/" + as + "almighty confirm " + question.nonce() + "\"}]"));
                    }
                    // As a menu of a plugin would run it for whoever clicked there: past the steps.
                    for (String as : List.of("", "execute as @s run ", "execute as bc_ann run ")) {
                        h.getLevel().getServer().getCommands().performPrefixedCommand(Mc.withLevel(p.createCommandSourceStack(), 4), as + "almighty confirm " + question.nonce());
                    }
                    if (ua.zentix.almighty.platform.Dialogs.confirm(p, Component.literal("?"), Component.literal("Sure?"), "/almighty confirm " + question.nonce(), "/almighty deny " + question.nonce(),
                            Component.literal("Yes"), Component.literal("No"), Component.literal("Later"))) {
                        f.add(act(h, Caller.INTERNAL, "GmTestConsent", "[{\"wait\":2},{\"press_button\":\"Yes\"}]"));
                    }
                })
                .thenWaitUntil(() -> {
                    results(f.getLast());
                    check(typed.stream().allMatch(CompletableFuture::isDone), "still running");
                })
                .thenExecute(() -> {
                    now(as(gm, high.withMind(judge), "say", params(join, "bc_ann")));
                    h.getLevel().getServer().getCommands().performPrefixedCommand(ann.createCommandSourceStack(), "almighty act " + ChatActions.newest().id());
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    wrote[1] = !gm.grants().of(ann.getUUID()).isEmpty();
                    f.add(as(gm, Caller.INTERNAL, "file", write));
                })
                .thenWaitUntil(() -> check(f.getLast().isDone(), "still writing"))
                .thenIdle(2)
                .thenExecute(() -> {
                    var answer = gm.decisions().decide(question.nonce(), p, true);
                    wrote[2] = !gm.grants().of(ann.getUUID()).isEmpty();
                    var consents = gm.grants().of(p.getUUID());
                    boolean waits = question.state() == Confirmations.State.WAITING;
                    gm.decisions().decide(question.nonce(), null, false);
                    gm.roles().set(p.getUUID(), "GmTestConsent", null, null, Role.OWNER, "test");
                    List<String> audited = new ArrayList<>();
                    for (JsonElement e : now(call(h, "audit", params("{\"limit\":50,\"method\":\"file\"}"))).getAsJsonArray()) if (e.toString().contains(p.getUUID().toString())) audited.add(e.toString());
                    long turned = audited.stream().filter(e -> e.contains("written, changed or removed only by the person who grants it")).count();
                    now(call(h, "bot.remove", params("{\"name\":\"GmTestConsent\"}")));
                    gm.minds().close(judge, "test end");
                    gm.policies().set(before);
                    h.getLevel().getServer().getPlayerList().remove(ann);
                    JsonArray r = results(f.get(0));
                    check(pressed(r, 1).equals("[Join]") && pressed(r, 2).equals("[Sign]") && !wrote[0] && consents.isEmpty(),
                            "no consent is written: " + consents + r);
                    check(turned == 2, "both turned down as no person's own click: " + audited);
                    check(wrote[1] && wrote[2], "a person's click and the server's own word write it: " + java.util.Arrays.toString(wrote) + f.getLast());
                    check(at(r, 4).has("refused"), "not the button: " + r);
                    for (var t : typed) check(t.isCompletedExceptionally() || at(results(t), 0).has("refused"), "nor the words: " + t);
                    if (f.size() > 2) check(at(results(f.get(1)), 1).has("refused"), "nor the dialog: " + results(f.get(1)));
                    check(!answer.decided() && waits, "the question still waited for a person: " + answer.log());
                })
                .thenSucceed();
    }

    /** A button with this call to the bot, from {@code by}. */
    private static void sends(GmServer gm, Caller by, String bot, String label, String tool, JsonObject args) {
        JsonObject say = params("{\"deliveries\":[{\"to\":\"to/%s\",\"text\":\"Now?\",\"buttons\":[{\"label\":\"%s\",\"call\":{\"tool\":\"%s\"}}]}]}", bot, label, tool);
        say.getAsJsonArray("deliveries").get(0).getAsJsonObject().getAsJsonArray("buttons").get(0).getAsJsonObject().getAsJsonObject("call").add("args", args);
        now(as(gm, by, "say", say));
    }

    private static JsonObject rule(GmServer gm, String name) {
        for (JsonElement e : gm.rules().describe()) if (name.equals(ua.zentix.almighty.platform.JsonFields.string(e.getAsJsonObject(), "name"))) return e.getAsJsonObject();
        return null;
    }

    /**
     * The least of everybody a press takes bounds it, inside the method too: the bot (here with an admin's role), whoever sent the button and
     * whoever moves its hand. What outlives it is theirs, never the bot's, and a button of the server's own in a hand the server moves is not the
     * server's call. An operator bot's typed command is bounded the same way.
     */
    @GameTest(template = "field", batch = "gm_bot_button_least", timeoutTicks = 60_000, skyAccess = true)
    public static void aPressIsNoMoreThanAnyoneInItMay(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        var server = h.getLevel().getServer();
        Agents agents = Agents.of(Map.of("low", "l".repeat(32), "gm", "g".repeat(32)));
        Caller low = new Caller(agents.get("low"), "test"), high = new Caller(agents.get("gm"), "test");
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"offline\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"owner\"\n[agents.low]\nceiling = \"admin\"\nfloor = \"member\"\n"));
        ServerPlayer member = GmGameTests.player(h, "bl_member", java.util.UUID.randomUUID()), builder = GmGameTests.player(h, "bl_builder", java.util.UUID.randomUUID()),
                other = GmGameTests.player(h, "bl_other", java.util.UUID.randomUUID());
        for (ServerPlayer p : List.of(member, builder, other)) p.setGameMode(GameType.SURVIVAL);
        gm.roles().set(builder.getUUID(), "bl_builder", Role.BUILDER, null, Role.OWNER, "test");
        Bot bot = spawn(h, low, "GmTestLeast");
        ServerPlayer p = bot.player();
        gm.roles().set(p.getUUID(), "GmTestLeast", Role.ADMIN, null, Role.OWNER, "test");
        Nodes.refresh(server);
        Caller forMember = low.withRequester(member.getUUID()), forBuilder = low.withRequester(builder.getUUID());
        BlockPos there = h.absolutePos(new BlockPos(5, GROUND, 5)), stood = member.blockPosition();
        String go = "[{\"wait\":2},{\"press_button\":\"%s\"},{\"wait\":4}]";
        List<Runnable> steps = new ArrayList<>();
        List<String> wrong = new ArrayList<>();
        java.util.concurrent.atomic.AtomicReference<CompletableFuture<JsonElement>> f = new java.util.concurrent.atomic.AtomicReference<>();
        // Moved for a member: the bot goes, not the member, and nothing a builder may is done.
        steps.add(() -> {
            sends(gm, high, "GmTestLeast", "Tp", "command", params("{\"commands\":[\"tp @s %d %d %d\"]}", there.getX(), there.getY(), there.getZ()));
            f.set(gives(gm, forMember, String.format(Locale.ROOT, go, "Tp")));
        });
        steps.add(() -> {
            if (!p.blockPosition().equals(there) || !member.blockPosition().equals(stood)) wrong.add("the bot goes, nobody else: " + p.blockPosition() + " " + member.blockPosition() + bot.describe(0).get("inbox"));
            sends(gm, high, "GmTestLeast", "Mind", "mind", params("{\"action\":\"open\",\"name\":\"bl-mind\",\"brief\":\"You wait.\"}"));
            f.set(gives(gm, forMember, String.format(Locale.ROOT, go, "Mind")));
        });
        steps.add(() -> {
            // A member may have one mind open: it is theirs.
            if (!gm.minds().isLive("bl-mind") || !member.getUUID().equals(gm.minds().person("bl-mind"))) wrong.add("the member's mind: " + gm.minds().isLive("bl-mind") + " " + gm.minds().person("bl-mind") + bot.describe(0).get("inbox"));
            JsonObject looks = params("{\"action\":\"add\",\"name\":\"bl-looks\",\"on\":\"tick\",\"every\":20,\"then\":[{\"command\":\"data get entity bl_other Pos\"}]}");
            sends(gm, high, "GmTestLeast", "Looks", "rule", looks);
            f.set(gives(gm, forBuilder, String.format(Locale.ROOT, go, "Looks")));
        });
        steps.add(() -> {
            JsonObject r = rule(gm, "bl-looks");
            if (r != null) wrong.add("a rule beyond the builder: " + r);
            // One button that has another pressed: whoever moved the hand first is still in it.
            gm.roles().set(p.getUUID(), "GmTestLeast", Role.BUILDER, null, Role.OWNER, "test");
            Nodes.refresh(server);
            sends(gm, high, "GmTestLeast", "Creative", "command", params("{\"commands\":[\"gamemode creative @s\"]}"));
            sends(gm, low, "GmTestLeast", "Again", "bot", params("{\"action\":\"act\",\"name\":\"GmTestLeast\",\"wait\":0,\"actions\":[{\"press_button\":\"Creative\"},{\"wait\":2}]}"));
            f.set(gives(gm, low, String.format(Locale.ROOT, go, "Again")));
        });
        steps.add(() -> {
            if (p.gameMode.getGameModeForPlayer() != GameType.SURVIVAL) wrong.add("creative through a press of a press");
            gm.roles().set(p.getUUID(), "GmTestLeast", null, null, Role.OWNER, "test");
            Nodes.refresh(server);
            sends(gm, Caller.INTERNAL, "GmTestLeast", "Other", "command", params("{\"commands\":[\"gamemode creative bl_other\"]}"));
            sends(gm, Caller.INTERNAL, "GmTestLeast", "Rule", "rule", params("{\"action\":\"add\",\"name\":\"bl-owners\",\"on\":\"tick\",\"every\":1000,\"then\":[{\"command\":\"time query daytime\"}]}"));
            f.set(gives(gm, Caller.INTERNAL, "[{\"wait\":2},{\"press_button\":\"Other\"},{\"press_button\":\"Rule\"},{\"wait\":4}]"));
        });
        steps.add(() -> {
            if (other.gameMode.getGameModeForPlayer() != GameType.SURVIVAL) wrong.add("the server's button in the server's hand changed another player");
            if (rule(gm, "bl-owners") != null) wrong.add("a member bot's rule: " + rule(gm, "bl-owners"));
            Gt.op(server, p.getGameProfile(), 4);
            f.set(gives(gm, low, "[{\"chat\":\"/gamemode creative @s\"},{\"wait\":2}]"));
        });
        steps.add(() -> {
            if (p.gameMode.getGameModeForPlayer() != GameType.SURVIVAL) wrong.add("an operator bot goes beyond who moves it");
            f.set(gives(gm, Caller.INTERNAL, "[{\"chat\":\"/gamemode creative @s\"},{\"wait\":2}]"));
        });
        var seq = h.startSequence().thenWaitUntil(() -> check(bot.ticks() >= 2, "its first ticks"));
        for (Runnable step : steps) {
            seq = seq.thenExecute(step).thenWaitUntil(() -> GmGameTests.inRealTime(f.get().isDone(), "acted")).thenIdle(4);
        }
        seq.thenExecute(() -> {
            if (p.gameMode.getGameModeForPlayer() != GameType.CREATIVE) wrong.add("the owner's own hand on an operator bot: " + bot.describe(0).get("inbox"));
            Gt.deop(server, p.getGameProfile());
            for (String n : List.of("bl-looks", "bl-owners")) if (rule(gm, n) != null) now(call(h, "rule.remove", params("{\"name\":\"%s\"}", n)));
            gm.minds().close("bl-mind", "test end");
            gm.roles().set(builder.getUUID(), "bl_builder", null, null, Role.OWNER, "test");
            now(call(h, "bot.remove", params("{\"name\":\"GmTestLeast\"}")));
            for (ServerPlayer who : List.of(member, builder, other)) server.getPlayerList().remove(who);
            gm.policies().set(before);
            check(wrong.isEmpty(), String.join("; ", wrong));
        }).thenSucceed();
    }

    private static CompletableFuture<JsonElement> gives(GmServer gm, Caller by, String actions) {
        try {
            return gm.dispatch().invoke(by, "bot.act", params("{\"name\":\"GmTestLeast\",\"actions\":%s,\"wait\":50}", actions));
        } catch (RpcException e) {
            return CompletableFuture.failedFuture(e);
        }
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
