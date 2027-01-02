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
import ua.zentix.almighty.policy.Tickets;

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

    /**
     * The game master's own button, pressed by a bot, acts on the bot (here with no role of its own) by its driver's right; the audit says whose
     * call it was and that a bot pressed it. In a hand the server itself moves it does nothing, and the bot is told the way that works.
     */
    @GameTest(template = "field", batch = "gm_bot_button_own", timeoutTicks = 300, skyAccess = true)
    public static void theGameMastersButtonRunsAsTheBot(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        Caller high = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"offline\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"owner\"\n"));
        Nodes.refresh(h.getLevel().getServer());
        Bot bot = spawn(h, high, "GmTestOwn");
        ServerPlayer p = bot.player();
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        BlockPos there = h.absolutePos(new BlockPos(5, GROUND, 5));
        GameType[] mode = new GameType[1];
        String press = "[{\"wait\":2},{\"press_button\":\"Go\"},{\"wait\":4}]";
        h.startSequence()
                .thenWaitUntil(() -> check(bot.ticks() >= 2, "its first ticks"))
                .thenExecute(() -> {
                    say(gm, high, "gamemode creative @s");
                    f.add(act(h, Caller.INTERNAL, "GmTestOwn", press));
                })
                .thenWaitUntil(() -> results(f.get(0)))
                .thenExecute(() -> {
                    mode[0] = p.gameMode.getGameModeForPlayer();
                    say(gm, high, "gamemode creative @s\",\"tp @s " + there.getX() + " " + there.getY() + " " + there.getZ());
                    f.add(act(h, high, "GmTestOwn", press));
                })
                .thenWaitUntil(() -> results(f.get(1)))
                .thenExecute(() -> {
                    say(gm, high, "reload");
                    f.add(act(h, high, "GmTestOwn", press));
                })
                .thenWaitUntil(() -> results(f.get(2)))
                .thenExecute(() -> {
                    String told = bot.describe(0).get("inbox").toString(), audited = now(call(h, "audit", params("{\"limit\":20}"))).toString();
                    GameType then = p.gameMode.getGameModeForPlayer();
                    BlockPos stood = p.blockPosition();
                    now(call(h, "bot.remove", params("{\"name\":\"GmTestOwn\"}")));
                    gm.policies().set(before);
                    check(mode[0] == GameType.SURVIVAL && told.contains("calls the method itself"), "the server's hand: " + mode[0] + told);
                    check(told.contains("hold the server for the whole reload"), "a refusal's own words: " + told);
                    check(then == GameType.CREATIVE && stood.equals(there), "the driver's: " + then + stood + told);
                    check(audited.contains("\"driver\":\"agent:gm\",\"outcome\":\"clicked\"") && audited.contains("execute as GmTestOwn at @s run gamemode creative @s"), "the audit: " + audited);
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
     * Nothing a bot presses or types is a person's own word, whoever drives it (the server, a person who asked for it, an owner who did), though
     * the question was put to it: a yes to a question is not given (by the button, by the command however it came, by a dialog). A press is no
     * click of anybody's, so below the owner it writes no grant, the bot's, its driver's or another's; an owner's own call may write theirs, and so their own button pressed by
     * their bot, but not one of a sender who may less. The same button pressed by a person, and
     * the same consent written by the server itself, are written: it is the hand that makes the difference.
     */
    @GameTest(template = "field", batch = "gm_bot_button_consent", timeoutTicks = 300, skyAccess = true)
    public static void aBotsPressIsNobodysConsent(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        Caller high = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");
        ServerPlayer ann = GmGameTests.player(h, "bc_ann", java.util.UUID.randomUUID()), owner = GmGameTests.player(h, "bc_owner", java.util.UUID.randomUUID());
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + owner.getUUID() + "\"]\n[agents.gm]\nceiling = \"owner\"\nfloor = \"member\"\n"));
        Nodes.refresh(h.getLevel().getServer());
        String judge = "bb-judge";
        GmGameTests.mind(gm, judge);
        Bot bot = spawn(h, high, "GmTestConsent");
        ServerPlayer p = bot.player();
        // Every right there is but the owner's: what is refused below is refused to the hand, not to its role.
        gm.roles().set(p.getUUID(), "GmTestConsent", Role.ADMIN, null, Role.OWNER, "test");
        Nodes.refresh(h.getLevel().getServer());
        String join = "{\"deliveries\":[{\"to\":\"to/%s\",\"text\":\"Join?\",\"buttons\":[{\"label\":\"Join\",\"call\":{\"tool\":\"file\",\"args\":{\"action\":\"write\",\"path\":\"rights/grants/bb.json\","
                + "\"text\":\"{\\\"grantee\\\":\\\"bb-judge\\\",\\\"kinds\\\":[\\\"self.move\\\"],\\\"minutes\\\":1}\"}}}]}]}";
        // Of the server's own: it names whose consent it is.
        String named = "{\"grantor\":\"bc_ann\",\"grantor_id\":\"" + ann.getUUID() + "\",\"grantee\":\"bb-judge\",\"kinds\":[\"self.move\"],\"minutes\":1}";
        JsonObject write = params("{\"action\":\"write\",\"path\":\"rights/grants/bc_ann/bb.json\"}");
        write.addProperty("text", named);
        JsonObject sign = params("{\"deliveries\":[{\"to\":\"to/GmTestConsent\",\"text\":\"Sign?\",\"buttons\":[{\"label\":\"Sign\",\"call\":{\"tool\":\"file\"}}]}]}");
        sign.getAsJsonArray("deliveries").get(0).getAsJsonObject().getAsJsonArray("buttons").get(0).getAsJsonObject().getAsJsonObject("call").add("args", write);
        List<CompletableFuture<JsonElement>> typed = new ArrayList<>();
        boolean[] wrote = new boolean[5];
        // The audit has other tests' refused grants too: only what comes after this is this one's.
        var last = gm.audit().recent(1, e -> true);
        long since = last.isEmpty() ? 0 : last.get(0).getAsJsonObject().get("n").getAsLong();
        JsonObject asked = params("{\"commands\":[\"say consented\"]}");
        Confirmations.Pending question = gm.decisions().confirmations().ask(Confirmations.Kind.REQUESTER, high, "command", asked, p.getUUID(), Node.COMMAND, p.getUUID(), "GmTestConsent");
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        h.startSequence()
                .thenWaitUntil(() -> check(bot.ticks() >= 2, "its first ticks"))
                .thenExecute(() -> {
                    p.sendSystemMessage(button("Allow", Mc.runCommand("/almighty confirm " + question.nonce())));
                    // One after another, each with buttons of its own: one works once.
                    for (Caller by : List.of(Caller.INTERNAL, high, high.withRequester(ann.getUUID()), high.withRequester(owner.getUUID()))) {
                        int n = f.size();
                        now(as(gm, high.withMind(judge), "say", params(join.replace("\"Join\"", "\"Join" + n + "\""), "GmTestConsent")));
                        check(ChatActions.newest().recipients().contains(p.getUUID()), "the bot was sent the button");
                        now(as(gm, Caller.INTERNAL, "say", com.google.gson.JsonParser.parseString(sign.toString().replace("\"Sign\"", "\"Sign" + n + "\"")).getAsJsonObject()));
                        f.add(act(h, by, "GmTestConsent", "[{\"wait\":2},{\"press_button\":\"Join" + n + "\"},{\"press_button\":\"Sign" + n + "\"},{\"wait\":3},{\"press_button\":\"Allow\"}]"));
                    }
                })
                .thenWaitUntil(() -> f.forEach(GmBotButtonGameTests::results))
                .thenExecute(() -> {
                    for (ServerPlayer who : List.of(p, ann)) wrote[0] |= !gm.grants().of(who.getUUID()).isEmpty();
                    wrote[4] = !gm.grants().of(owner.getUUID()).isEmpty();
                    now(as(gm, high.withRequester(owner.getUUID()), "say", params(join.replace("\"Join\"", "\"Mine\""), "GmTestConsent")));
                    f.add(act(h, high.withRequester(owner.getUUID()), "GmTestConsent", "[{\"wait\":2},{\"press_button\":\"Mine\"},{\"wait\":3}]"));
                })
                .thenWaitUntil(() -> results(f.getLast()))
                .thenExecute(() -> {
                    wrote[3] = gm.grants().of(owner.getUUID()).size() == 1;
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
                    for (JsonElement e : gm.audit().recent(100, e -> e.get("n").getAsLong() > since)) if (e.toString().contains("server_bot") || e.toString().contains("only by the person who grants it")) audited.add(e.toString());
                    long turned = audited.stream().filter(e -> e.contains("rights/grants") && !e.contains("server_bot")).count(), server = audited.stream().filter(e -> e.contains("server_bot")).count();
                    now(call(h, "bot.remove", params("{\"name\":\"GmTestConsent\"}")));
                    gm.minds().close(judge, "test end");
                    gm.policies().set(before);
                    for (ServerPlayer who : List.of(ann, owner)) h.getLevel().getServer().getPlayerList().remove(who);
                    check(!wrote[0] && consents.isEmpty(), "no consent is written: " + consents);
                    check(turned == 5 && server == 2, "each turned down as no person's own click: " + audited);
                    check(wrote[3] && !wrote[4], "an owner's own button writes theirs by their bot, and a weaker sender's does not: " + java.util.Arrays.toString(wrote));
                    check(wrote[1] && wrote[2], "a person's click and the server's own word write it: " + java.util.Arrays.toString(wrote) + f.getLast());
                    for (var t : f.subList(0, 4)) {
                        JsonArray r = results(t);
                        check(pressed(r, 1).startsWith("[Join") && pressed(r, 2).startsWith("[Sign") && at(r, 4).has("refused"), "not the button: " + r);
                    }
                    for (var t : typed) check(t.isCompletedExceptionally() || at(results(t), 0).has("refused"), "nor the words: " + t);
                    if (f.size() > 6) check(at(results(f.get(5)), 1).has("refused"), "nor the dialog: " + results(f.get(5)));
                    check(!answer.decided() && waits, "the question still waited for a person: " + answer.log());
                })
                .thenSucceed();
    }

    /** What a button sent to a bot calls is read by whoever's bot it is and by who may read others' lines; anybody else reads its words. */
    @GameTest(template = "field", batch = "gm_bot_button_shows", timeoutTicks = 200, skyAccess = true)
    public static void whatAButtonCallsIsNotForEverybody(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        Caller high = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");
        ServerPlayer owner = GmGameTests.player(h, "bw_owner", java.util.UUID.randomUUID()), his = GmGameTests.player(h, "bw_his", java.util.UUID.randomUUID()), other = GmGameTests.player(h, "bw_other", java.util.UUID.randomUUID());
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + owner.getUUID() + "\"]\n[agents.gm]\nceiling = \"owner\"\nfloor = \"member\"\n"));
        Nodes.refresh(h.getLevel().getServer());
        Bot bot = spawn(h, high.withRequester(his.getUUID()), "GmTestShows");
        h.startSequence().thenWaitUntil(() -> check(bot.ticks() >= 2, "its first ticks")).thenExecute(() -> {
            sends(gm, high.withRequester(owner.getUUID()), "GmTestShows", "Save", "file", params("{\"action\":\"write\",\"path\":\"memory/bw_owner/p.md\",\"text\":\"kept-42\"}"));
        }).thenIdle(3).thenExecute(() -> {
            List<String> wrong = new ArrayList<>();
            for (ServerPlayer who : List.of(owner, his, other)) {
                String read = now(given(gm, new Press("", null, high, who, null, null, null, false), "bot", params("{\"name\":\"GmTestShows\"}"))).toString();
                if (!read.contains("[Save]") || read.contains("kept-42") == (who == other)) wrong.add(Mc.name(who.getGameProfile()) + ": " + read);
            }
            now(call(h, "bot.remove", params("{\"name\":\"GmTestShows\"}")));
            gm.policies().set(before);
            for (ServerPlayer who : List.of(owner, his, other)) h.getLevel().getServer().getPlayerList().remove(who);
            check(wrong.isEmpty(), String.join("; ", wrong));
        }).thenSucceed();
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

    /** One button and whoever drives the bot: {@code sees} tells what came of it ("" for nothing), {@code comes}: whether anything does. */
    private record Press(String what, Caller sender, Caller driver, ServerPlayer asks, String tool, String args, java.util.function.Supplier<String> sees, boolean comes) {}

    /**
     * A bot's press is its driver's own call: what the driver is refused directly they are refused by the press, and what they get by it is the
     * same and as much theirs, whoever sent the button and whatever role the bot has. Each row is made both ways, on the same words.
     */
    @GameTest(template = "field", batch = "gm_bot_button_driver", timeoutTicks = 60_000, skyAccess = true)
    public static void aPressIsItsDriversOwnCall(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        var server = h.getLevel().getServer();
        Map<String, String> tokens = new java.util.HashMap<>();
        for (String n : List.of("gm", "low", "held", "mid", "strong", "build")) tokens.put(n, n.substring(0, 1).repeat(31) + n.length());
        Agents agents = Agents.of(tokens);
        java.util.function.Function<String, Caller> agent = n -> new Caller(agents.get(n), "test");
        Caller high = agent.apply("gm"), low = agent.apply("low"), held = agent.apply("held"), mid = agent.apply("mid"), strong = agent.apply("strong"), build = agent.apply("build");
        gm.policies().set(Policy.parse("""
                preset = "friends"
                identity = "offline"
                [agents.gm]
                ceiling = "owner"
                floor = "owner"
                [agents.low]
                ceiling = "admin"
                floor = "member"
                [agents.held]
                ceiling = "builder"
                floor = "member"
                [agents.mid]
                ceiling = "admin"
                floor = "builder"
                [agents.strong]
                ceiling = "admin"
                floor = "admin"
                deny = ["world.shared", "minds", "world.rules"]
                [agents.build]
                ceiling = "builder"
                floor = "builder"
                """));
        ServerPlayer member = GmGameTests.player(h, "bl_member", java.util.UUID.randomUUID()), builder = GmGameTests.player(h, "bl_builder", java.util.UUID.randomUUID()),
                ann = GmGameTests.player(h, "bl_ann", java.util.UUID.randomUUID()), other = GmGameTests.player(h, "bl_other", java.util.UUID.randomUUID());
        for (ServerPlayer who : List.of(member, builder, ann, other)) who.setGameMode(GameType.SURVIVAL);
        gm.roles().set(builder.getUUID(), "bl_builder", Role.BUILDER, null, Role.OWNER, "test");
        gm.roles().set(ann.getUUID(), "bl_ann", Role.ADMIN, null, Role.OWNER, "test");
        // Each drives the bot it spawned.
        Map<String, Bot> bots = new java.util.HashMap<>();
        for (Caller by : List.of(high, low, mid, strong)) bots.put(by.name(), spawn(h, by, "GmTestBy_" + by.name()));
        Nodes.refresh(server);
        java.util.function.Supplier<String> mind = () -> gm.minds().isLive("bl-mind") ? "for " + gm.minds().person("bl-mind") + " by " + gm.minds().caps("bl-mind").capAgent() : "",
                rule = () -> rule(gm, "bl-rule") instanceof JsonObject r ? "rule of " + r.get("creator") : "",
                creative = () -> who(server, p -> p.gameMode.getGameModeForPlayer() == GameType.CREATIVE), tagged = () -> who(server, p -> Mc.tags(p).contains("bl_pressed")),
                warns = () -> server.overworld().getWorldBorder().getWarningBlocks() == 7 ? "warns" : "";
        String opens = "{'action':'open','name':'bl-mind','brief':'You wait.'}", looks = ruleOf("data get entity bl_other Pos"), border = "worldborder warning distance 7",
                turns = "{'action':'act','name':'GmTestBy_low','wait':0,'actions':[{'press_button':'Inner'},{'wait':2}]}";
        // Where zones or claims protect places, nobody below the owner sends a command by execute as, and so by no press.
        boolean guarded = gm.claims().active() || gm.policies().current().guardsPlaces();
        List<Press> table = List.of(
                // Each of them alone: the button's sender may all, the bot's driver less, and the bot's own role is no help.
                new Press("a member's mind", high, low, member, "mind", opens, mind, true),
                new Press("a rule on another player, for a builder", high, low, builder, "rule", looks, rule, false),
                new Press("a press that has another pressed", low, low, null, "bot", turns, creative, false),
                new Press("the server's command", Caller.INTERNAL, low, null, "command", commands("gamemode creative bl_other"), creative, false),
                new Press("the server's rule", Caller.INTERNAL, low, builder, "rule", ruleOf("time query daytime"), rule, true),
                // Equal roles of different people, and rights no role tells.
                new Press("a rule for a builder's floor, sent for an admin", held.withRequester(ann.getUUID()), mid, null, "rule", looks, rule, false),
                new Press("a mind for a builder's floor, sent for an admin", held.withRequester(ann.getUUID()), mid, null, "mind", opens, mind, true),
                new Press("a world setting denied to the driver", high, strong, null, "command", commands(border), warns, false),
                new Press("a mind denied to the driver", high, strong, null, "mind", opens, mind, false),
                new Press("a rule denied to the driver", high, strong, null, "rule", ruleOf(border), rule, false),
                // The bot itself may nothing: its driver could do it without it.
                new Press("the bot's own mode, by who may", high, high, null, "command", commands("gamemode creative @s"), creative, true),
                new Press("lines of a function", high, high, null, "command", "{'lines':['# a note','$tag @s add $(tag)'],'args':{'tag':'bl_pressed'}}", tagged, true),
                new Press("the bot's own tag", high, low, null, "command", commands("tag @s add bl_pressed"), tagged, !guarded));
        Runnable clean = () -> {
            if (gm.minds().isLive("bl-mind")) gm.minds().close("bl-mind", "test");
            if (rule(gm, "bl-rule") != null) now(call(h, "rule.remove", params("{\"name\":\"bl-rule\"}")));
            server(h, "worldborder warning distance 5");
            other.setGameMode(GameType.SURVIVAL);
            for (Bot b : bots.values()) {
                b.player().setGameMode(GameType.SURVIVAL);
                b.player().removeTag("bl_pressed");
            }
        };
        List<String> wrong = new ArrayList<>();
        java.util.concurrent.atomic.AtomicReference<CompletableFuture<JsonElement>> f = new java.util.concurrent.atomic.AtomicReference<>();
        String[] direct = new String[1];
        var seq = h.startSequence().thenWaitUntil(() -> check(bots.values().stream().allMatch(b -> b.ticks() >= 2), "their first ticks"));
        for (boolean operator : new boolean[] {false, true}) for (Press row : table) {
            Bot bot = bots.get(row.driver.name());
            ServerPlayer p = bot.player();
            seq = seq.thenExecute(() -> {
                if (operator) Gt.op(server, p.getGameProfile(), 4);
                gm.roles().set(p.getUUID(), bot.name(), row.comes ? null : Role.ADMIN, null, Role.OWNER, "test");
                Nodes.refresh(server);
                clean.run();
                sends(gm, high, bot.name(), "Inner", "command", quoted(commands("gamemode creative @s")));
                // The same by the driver's own call: a command is given the bot's body by its own words.
                JsonObject args = quoted(row.args);
                String method = row.tool;
                if (args.has("commands")) args = quoted(commands("execute as " + bot.name() + " at @s run " + args.getAsJsonArray("commands").get(0).getAsString()));
                else if (args.has("lines")) {
                    method = "function";
                    args = quoted("{'lines':['execute as " + bot.name() + " at @s run tag @s add bl_pressed']}");
                } else method += "." + args.remove("action").getAsString();
                f.set(given(gm, row, method, args));
            }).thenWaitUntil(() -> GmGameTests.inRealTime(f.get().isDone(), "called")).thenIdle(4).thenExecute(() -> {
                direct[0] = row.sees.get();
                if (direct[0].isEmpty() == row.comes) wrong.add(row.what + " directly: " + direct[0] + told(f.get()));
                clean.run();
                sends(gm, row.sender, bot.name(), "Row", row.tool, quoted(row.args));
                f.set(given(gm, row, "bot.act", quoted("{'name':'" + bot.name() + "','wait':50,'actions':[{'wait':2},{'press_button':'Row'},{'wait':4}]}")));
            }).thenWaitUntil(() -> GmGameTests.inRealTime(f.get().isDone(), "pressed")).thenIdle(4).thenExecute(() -> {
                String by = row.sees.get();
                if (!by.equals(direct[0])) wrong.add(row.what + (operator ? " (an operator bot)" : "") + ": directly \"" + direct[0] + "\", by a press \"" + by + "\" " + told(f.get()) + bot.describe(0).get("inbox"));
            });
        }
        // The sender bounds it too, as in a person's click: a command by its own right, and where the driver may do more, any other call is the sender's own.
        seq = seq.thenExecute(() -> {
            clean.run();
            sends(gm, build, "GmTestBy_gm", "Open", "mind", quoted(opens));
            sends(gm, build, "GmTestBy_gm", "Looks", "rule", quoted(looks));
            sends(gm, low, "GmTestBy_gm", "Row", "command", quoted(commands("gamemode creative bl_other")));
            f.set(as(gm, high, "bot.act", quoted("{'name':'GmTestBy_gm','wait':50,'actions':[{'wait':2},{'press_button':'Row'},{'press_button':'Open'},{'press_button':'Looks'},{'wait':25}]}")));
        }).thenWaitUntil(() -> GmGameTests.inRealTime(f.get().isDone(), "pressed")).thenIdle(4);
        seq.thenExecute(() -> {
            if (other.gameMode.getGameModeForPlayer() != GameType.SURVIVAL) wrong.add("beyond the button's sender");
            if (!mind.get().equals("for null by build")) wrong.add("the mind is the sender's: " + mind.get());
            if (!rule.get().isEmpty()) wrong.add("a stronger driver lent the sender their rights: " + rule.get());
            String inbox = bots.get("gm").describe(0).get("inbox").toString();
            if (!inbox.contains("as your own request") || !inbox.contains("Done for you") || !inbox.contains("others.observe")) wrong.add("what the button does, what became of it, and why not: " + inbox);
            clean.run();
            for (ServerPlayer who : List.of(builder, ann)) gm.roles().set(who.getUUID(), Mc.name(who.getGameProfile()), null, null, Role.OWNER, "test");
            for (Bot b : bots.values()) {
                Gt.deop(server, b.player().getGameProfile());
                gm.roles().set(b.player().getUUID(), b.name(), null, null, Role.OWNER, "test");
                now(call(h, "bot.remove", params("{\"name\":\"%s\"}", b.name())));
            }
            for (ServerPlayer who : List.of(member, builder, ann, other)) server.getPlayerList().remove(who);
            gm.policies().set(before);
            check(wrong.isEmpty(), String.join("; ", wrong));
        }).thenSucceed();
    }

    /** The names of the players {@code is} holds for; "" for none. */
    private static String who(net.minecraft.server.MinecraftServer server, java.util.function.Predicate<ServerPlayer> is) {
        return server.getPlayerList().getPlayers().stream().filter(is).map(p -> Mc.name(p.getGameProfile())).sorted().collect(java.util.stream.Collectors.joining(" "));
    }

    private static JsonObject quoted(String json) {
        return com.google.gson.JsonParser.parseString(json.replace('\'', '"')).getAsJsonObject();
    }

    private static String commands(String command) {
        return "{'commands':['" + command + "']}";
    }

    private static String ruleOf(String command) {
        return "{'action':'add','name':'bl-rule','on':'tick','every':1000,'then':[{'command':'" + command + "'}]}";
    }

    /** What the row's driver calls, for whoever asked them. */
    private static CompletableFuture<JsonElement> given(GmServer gm, Press row, String method, JsonObject args) {
        if (row.asks != null) args.addProperty("for", gm.tickets().mint(Tickets.newId(), row.asks.getUUID(), Mc.name(row.asks.getGameProfile()), row.driver.name(), 0, true).id());
        try {
            return gm.dispatch().invoke(row.driver, method, args);
        } catch (RpcException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private static String told(CompletableFuture<JsonElement> f) {
        return f.handle((v, e) -> " " + (e != null ? e.getMessage() : v)).join();
    }

    /**
     * An operator's level opens to a bot nothing its driver may not do by a command; what any player may type without it stays
     * the bot's own, as an ordinary bot's.
     */
    @GameTest(template = "field", batch = "gm_bot_operator", timeoutTicks = 200, skyAccess = true)
    public static void anOperatorBotIsBoundByItsDriver(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        var server = h.getLevel().getServer();
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"offline\"\n[agents.low]\nceiling = \"admin\"\nfloor = \"member\"\n"));
        Bot bot = spawn(h, Caller.INTERNAL, "GmTestOper");
        ServerPlayer p = bot.player();
        java.util.function.Function<String, String> typed = c -> gm.effectDecisions().botCommand(new ua.zentix.almighty.policy.Doer("low", null, null, java.util.Set.of()), p.createCommandSourceStack(), c);
        Map<String, String> without = new java.util.LinkedHashMap<>();
        for (String c : List.of("me waves", "msg GmTestOper hi", "list", "help", "gm hello there", "almighty act abcdef")) without.put(c, String.valueOf(typed.apply(c)));
        Gt.op(server, p.getGameProfile(), 4);
        Map<String, String> with = new java.util.LinkedHashMap<>();
        for (String c : without.keySet()) with.put(c, String.valueOf(typed.apply(c)));
        String beyond = typed.apply("gamemode creative @s"), servers = gm.effectDecisions().botCommand(new ua.zentix.almighty.policy.Doer("internal", null, null, java.util.Set.of()), p.createCommandSourceStack(), "gamemode creative @s");
        Gt.deop(server, p.getGameProfile());
        now(call(h, "bot.remove", params("{\"name\":\"GmTestOper\"}")));
        gm.policies().set(before);
        check(with.equals(without) && without.values().stream().allMatch("null"::equals), "what any player may type: " + without + with);
        check(beyond != null && servers == null, "beyond the driver: " + beyond + ", the owner's own hand: " + servers);
        h.succeed();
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
