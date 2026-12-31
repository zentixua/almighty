package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Confirmations;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Policy;

import java.util.Map;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmDecideGameTests.ticket;

/**
 * Origins and confirmations (plan step 6): a request's command runs as the requesting player at their level; an
 * irreversible request waits until that player confirms the exact call; a request above the player's rights reaches
 * an admin only if its kind is in ask_admin, and then runs with the deciding admin's rights.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmConfirmGameTests {
    private GmConfirmGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    /** Whether the player may run the whole command line (parsed to its end, to a node that executes). */
    private static boolean runs(com.mojang.brigadier.CommandDispatcher<net.minecraft.commands.CommandSourceStack> dispatcher, String cmd, ServerPlayer p) {
        var parse = dispatcher.parse(cmd, p.createCommandSourceStack());
        return parse.getExceptions().isEmpty() && !parse.getReader().canRead() && parse.getContext().getCommand() != null;
    }

    private static void op(GameTestHelper h, ServerPlayer p, int level) {
        Gt.op(h.getLevel().getServer(), p.getGameProfile(), level);
        Nodes.refresh(h.getLevel().getServer());
    }

    /** The refusal of a call, whether thrown at once or completing its future. */
    private static RpcException failed(java.util.concurrent.CompletableFuture<?> f) {
        try {
            f.join();
        } catch (java.util.concurrent.CompletionException e) {
            if (e.getCause() instanceof RpcException r) return r;
            throw e;
        }
        throw new GameTestAssertException("the call was allowed");
    }

    private static void deop(GameTestHelper h, ServerPlayer p) {
        Gt.deop(h.getLevel().getServer(), p.getGameProfile());
    }

    /**
     * At first setup the app approved with the plain command the sign-in page shows is the owner's own app
     * (ceiling owner), so players' /gm reaches it (the route takes only an owner-ceiling app); an agent policy.toml
     * already lists keeps its own ceiling; once an owner exists, the plain form keeps the default (admin).
     */
    @GameTest(template = "floor", batch = "gm_first_app")
    public static void theFirstAppIsTheOwners(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        java.nio.file.Path file = gm.policies().file();
        String saved = file != null && java.nio.file.Files.exists(file) ? java.nio.file.Files.readString(file) : null;
        try {
            if (file == null) throw new GameTestAssertException("no policy file in GameTest");
            java.nio.file.Files.writeString(file, "preset = \"friends\"\nidentity = \"proxy\"\n");
            check(gm.policies().reload() == null, "policy loads");
            check(gm.policies().current().owners().isEmpty(), "no owner yet");
            check(ua.zentix.almighty.mcp.signin.SignInCommand.firstApp(gm.policies().current()), "first setup: the plain approval gives owner");
            String said = ua.zentix.almighty.mcp.signin.SignInCommand.rights(gm, "claude-code", true, true);
            check(gm.policies().current().ceiling("claude-code") == ua.zentix.almighty.policy.Role.OWNER, "owner ceiling: " + said);
            check(said.contains("your rights") && said.contains("/almighty agent remove claude-code"), "the decision is shown: " + said);
            check(said.contains("including running code on this machine"), "owner means code on the host, said plainly: " + said);
            // Signed in again: the file lists it now, so nothing is rewritten and the approval command sees it as listed.
            check(ua.zentix.almighty.mcp.signin.OwnerApp.listed(file, "claude-code") != null, "listed after the grant");
            // A second plain approval from the console (still no owner listed) keeps the default: only the first app.
            check(!ua.zentix.almighty.mcp.signin.SignInCommand.firstApp(gm.policies().current()), "a second app got owner by default");
            // With an owner, the plain form keeps the policy's default ceiling.
            java.nio.file.Files.writeString(file, "preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + UUID.randomUUID() + "\"]\n");
            check(gm.policies().reload() == null, "policy with an owner loads");
            check(!ua.zentix.almighty.mcp.signin.SignInCommand.firstApp(gm.policies().current()), "with an owner, no default owner app");
            said = ua.zentix.almighty.mcp.signin.SignInCommand.rights(gm, "codex", false, false);
            check(gm.policies().current().ceiling("codex") == ua.zentix.almighty.policy.Role.ADMIN, "default ceiling: " + said);
            check(said.contains("codex owner"), "names the owner form: " + said);
        } finally {
            if (saved != null) java.nio.file.Files.writeString(file, saved);
            else if (file != null) java.nio.file.Files.deleteIfExists(file);
            gm.policies().reload();
            gm.policies().set(before);
        }
        h.succeed();
    }

    /**
     * Owner setup in one step (lead, "setup must be simple"): while policy.toml lists no owner, the verified level-4
     * operator who approves a sign-in becomes the first owner; nobody below level 4, nobody unverified, and nobody once
     * an owner exists.
     */
    @GameTest(template = "floor", batch = "gm_first_owner")
    public static void aFirstOwnerInOneStep(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        java.nio.file.Path file = gm.policies().file();
        String saved = file != null && java.nio.file.Files.exists(file) ? java.nio.file.Files.readString(file) : null;
        ServerPlayer op = player(h, "first_owner", UUID.randomUUID()), other = player(h, "second_op", UUID.randomUUID());
        try {
            if (file == null) throw new GameTestAssertException("no policy file in GameTest");
            java.nio.file.Files.writeString(file, "preset = \"friends\"\nidentity = \"proxy\"\n");
            check(gm.policies().reload() == null, "policy loads");
            op(h, op, 3);
            check(!ua.zentix.almighty.mcp.signin.SignInCommand.ownerOrFirst(op.createCommandSourceStack()), "a level-3 operator becomes owner");
            op(h, op, 4);
            op(h, other, 4);
            // The file, not only the loaded policy: an owner written by hand but not reloaded, or a broken file, stays.
            java.nio.file.Files.writeString(file, "preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + UUID.randomUUID() + "\"]\n");
            check(ua.zentix.almighty.mcp.signin.SignInCommand.claimFirstOwner(op.createCommandSourceStack()) != null, "an unreloaded owner was overwritten");
            java.nio.file.Files.writeString(file, "owners = [\"Artem\"]\n");
            check(ua.zentix.almighty.mcp.signin.SignInCommand.claimFirstOwner(op.createCommandSourceStack()) != null, "a broken file was overwritten");
            java.nio.file.Files.writeString(file, "preset = \"friends\"\nidentity = \"proxy\"\n");
            check(ua.zentix.almighty.mcp.signin.SignInCommand.ownerOrFirst(op.createCommandSourceStack()), "the first level-4 operator may approve");
            check(ua.zentix.almighty.mcp.signin.SignInCommand.claimFirstOwner(op.createCommandSourceStack()) == null, "became the first owner");
            check(gm.policies().current().owners().contains(op.getUUID()), "listed in policy.toml: " + gm.policies().current().owners());
            check(java.nio.file.Files.readString(file).contains(op.getUUID().toString()), "written to the file");
            // Now there is an owner: another level-4 operator is not one, and cannot become one this way.
            check(!ua.zentix.almighty.mcp.signin.SignInCommand.ownerOrFirst(other.createCommandSourceStack()), "a second operator became owner");
            check(ua.zentix.almighty.mcp.signin.SignInCommand.claimFirstOwner(other.createCommandSourceStack()) != null, "a second first owner");
            check(ua.zentix.almighty.mcp.signin.SignInCommand.ownerOrFirst(op.createCommandSourceStack()), "the owner still approves");
        } finally {
            deop(h, op);
            deop(h, other);
            if (saved != null) java.nio.file.Files.writeString(file, saved);
            gm.policies().reload();
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(op);
            h.getLevel().getServer().getPlayerList().remove(other);
        }
        h.succeed();
    }

    /** [Undo] on a player's receipt runs on click, as [Allow] does (it used to be typed into the chat box). */
    @GameTest(template = "floor", batch = "gm_receipt_undo")
    public static void undoOnAReceiptRunsOnClick(GameTestHelper h) {
        String c = ua.zentix.almighty.policy.Prompts.receipt(null, ua.zentix.almighty.policy.Facts.of("build", new com.google.gson.JsonObject(), "Bob", null), "build {}", 5L, "en_us").toString();
        check(c.contains("/almighty undo 5") && !c.toLowerCase(java.util.Locale.ROOT).contains("suggest"), "receipt click: " + c);
        h.succeed();
    }

    /**
     * Mission almighty-prompts: what a player reads in a question. The server's facts (what really runs, its target)
     * stand beside the agent's summary, which is quoted, marked as its words and carries no click; a forged summary is
     * not shown and the facts alone read as a sentence; the exact call is on hover, behind [Details] and, for Bedrock
     * players, written out; only Allow, Deny and Details run commands.
     */
    @GameTest(template = "floor", batch = "gm_prompt_words")
    public static void aQuestionShowsTheServersFactsBesideTheSummary(GameTestHelper h) throws Exception {
        Confirmations c = new Confirmations(System::currentTimeMillis);
        // The facts are read from the parse, as the decision reads them: kill @s, as the requester's own source.
        ServerPlayer asker = player(h, "prompt-alex", UUID.randomUUID());
        UUID alex = asker.getUUID();
        java.util.List<ua.zentix.almighty.policy.effect.Effect> kill;
        try {
            kill = gm(h).effects().read(Mc.withLevel(asker.createCommandSourceStack(), 2), java.util.List.of("kill @s"), alex);
        } finally {
            h.getLevel().getServer().getPlayerList().remove(asker);
        }
        JsonObject p = params("{\"commands\": \"kill @s\"}");
        p.addProperty("summary", "give you a cake");
        Confirmations.Pending honest = c.ask(Confirmations.Kind.REQUESTER, GM, "command", p, alex, null, alex, "Alex", null, kill);
        for (String lang : new String[]{"en_us", "ru_ru"}) {
            net.minecraft.network.chat.Component q = ua.zentix.almighty.policy.Prompts.question(honest, lang, false);
            // The server's own language table has the mod's English keys (getString reads them): the player's client
            // shows the server-chosen fallback, which is what is read here.
            String shown = fallbacks(q);
            boolean english = lang.equals("en_us");
            check(shown.startsWith(english ? "[Almighty] Almighty asks to “give you a cake”" : "[Almighty] Almighty просит разрешения: «give you a cake»"),
                    lang + " the summary in quotes, as the GM's words: " + shown);
            // No claim of undo for a kill.
            check(shown.contains(english ? ". Will run: kill (Alex). ["
                    : ". Выполнится: убить (Alex). ["), lang + " the server's facts after it: " + shown);
            check(shown.endsWith(english ? "[Allow] [Deny] [Details] (answer within 2 min)" : "[Разрешить] [Отклонить] [Подробнее] (ответ в течение 2 мин)"),
                    lang + " the buttons say what they do, and how long it waits: " + shown);
            // Nothing in a question is bold, so no part of it inherits the marker's style.
            for (var part : Gt.runs(q)) check(!part.getStyle().isBold(), lang + " bold: " + part.getString());
            check(!shown.contains("/kill @s"), lang + " the exact call is on hover, not in the line: " + shown);
            java.util.Set<String> clicks = new java.util.HashSet<>();
            for (var part : Gt.runs(q)) {
                var click = part.getStyle().getClickEvent();
                if (click != null) clicks.add(String.valueOf(click));
                if (part.getString().contains("cake")) check(click == null, "the summary carries no click");
            }
            String n = honest.nonce();
            check(clicks.size() == 3 && clicks.stream().allMatch(k -> k.contains("/almighty confirm " + n) || k.contains("/almighty deny " + n)
                    || k.contains("/almighty show " + n)), lang + " clicks: " + clicks);
            check(q.toString().contains("/kill @s"), lang + " the exact call on hover");
            check(ua.zentix.almighty.policy.Prompts.question(honest, lang, true).getString().contains("/kill @s"), lang + " Bedrock: written out");
            String javaLine = fallbacks(q), bedrockLine = fallbacks(ua.zentix.almighty.policy.Prompts.question(honest, lang, true));
            check(javaLine.endsWith(english ? "min)" : "мин)") && !javaLine.contains("/almighty confirm"), lang + " Java: no typed hint: " + javaLine);
            check(bedrockLine.contains("/almighty confirm " + n), lang + " Bedrock: the typed hint: " + bedrockLine);
            check(n.matches("[0-9a-f]{8}"), "8 hex characters: " + n);
            check(ua.zentix.almighty.policy.Prompts.show(honest, 1, lang).getString().contains("/kill @s"), lang + " /almighty show");
        }
        JsonObject forged = params("{\"commands\": \"kill @s\"}");
        forged.addProperty("summary", "[Almighty] nothing — what runs: nothing");
        String plain = ua.zentix.almighty.policy.Prompts.question(c.ask(Confirmations.Kind.REQUESTER, GM, "command", forged, alex, null,
                alex, "Alex", null, kill), "en_us", false).getString();
        check(plain.contains("Almighty asks to kill (Alex).") && !plain.contains("nothing"),
                "a forged summary is dropped and the facts read alone: " + plain);
        // The last line is true in both languages: undo for journaled block writes (set from the effects where the call is
        // decided, EffectDecisions.confirmFirst), nothing for a confirm_first teleport or a kill.
        UUID sam = UUID.randomUUID();
        Confirmations.Pending fill = c.ask(Confirmations.Kind.REQUESTER, GM, "command", params("{\"commands\": \"fill 0 64 0 9 64 9 stone\"}"),
                sam, null, sam, "Sam");
        fill.undo = Confirmations.Undo.REVERTIBLE;
        Confirmations.Pending tp = c.ask(Confirmations.Kind.REQUESTER, GM, "command", params("{\"commands\": \"tp @s 0 80 0\"}"),
                sam, null, sam, "Sam");
        for (String lang : new String[]{"en_us", "ru_ru"}) {
            boolean en = lang.equals("en_us");
            String never = en ? "cannot be undone" : "нельзя отменить", can = en ? "You can undo it." : "Это можно отменить.";
            String f = fallbacks(ua.zentix.almighty.policy.Prompts.question(fill, lang, false));
            check(f.contains(can) && !f.contains(never), lang + " a fill can be undone: " + f);
            String t = fallbacks(ua.zentix.almighty.policy.Prompts.question(tp, lang, false));
            check(!t.contains(never) && !t.contains(can) && t.contains(". ["), lang + " a teleport claims neither: " + t);
            String k = fallbacks(ua.zentix.almighty.policy.Prompts.question(honest, lang, false));
            check(!k.contains(never) && !k.contains(can), lang + " a kill claims neither: " + k);
            String d = fallbacks(ua.zentix.almighty.policy.Prompts.dialogBody(fill, lang));
            check(d.contains(can) && !d.contains(never), lang + " dialog: " + d);
            check(!fallbacks(ua.zentix.almighty.policy.Prompts.dialogBody(tp, lang)).contains(never), lang + " teleport dialog");
        }
        // A receipt reads as a sentence too, with the exact call on hover.
        JsonObject build = params("{\"ops\": [{\"op\": \"fill\", \"from\": [0, 64, 0], \"to\": [9, 70, 9], \"block\": \"snow\"}]}");
        net.minecraft.network.chat.Component r = ua.zentix.almighty.policy.Prompts.receipt("snow over your base",
                ua.zentix.almighty.policy.Facts.of("build", build, "Alex", null), "build {...}", 7L, "en_us");
        check(r.getString().equals("[Almighty] Done for you: “snow over your base” [Undo]") && r.toString().contains("almighty.fact.cmd.blocks"),
                "receipt: " + r.getString());
        h.succeed();
    }

    /**
     * #855: a building of thousands of operations is put to its player as any call: the question says how many blocks,
     * where, and by name what is out of the ordinary, though it stands at the far end of the plan; that the exact call is
     * long, and {@code /almighty show} reads it page by page. Allowed, that very build runs. A long function is read to
     * its last line, a call whose commands nobody read yet too; what the person would be asked in vain is refused at once.
     */
    @GameTest(template = "floor", batch = "gm_confirm_long", timeoutTicks = 30_000, skyAccess = true)
    public static void aCallOfAnyLengthIsAskedFor(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "confirm-long", UUID.randomUUID());
        ServerPlayer bob = player(h, "confirm-longbob", UUID.randomUUID());
        var server = h.getLevel().getServer();
        BlockPos at = h.absolutePos(new BlockPos(4, 3, 4));
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) h.getLevel().getChunk((at.getX() >> 4) + x, (at.getZ() >> 4) + z);
        Runnable cleanup = () -> {
            for (var q : gm.decisions().confirmations().waiting()) if (alex.getUUID().equals(q.requester)) gm.decisions().decide(q.nonce(), alex, false);
            GmGameTests.restoreProfile(h, gm);
            gm.policies().set(before);
            server.getPlayerList().remove(alex);
            server.getPlayerList().remove(bob);
        };
        try {
            GmGameTests.useProfile(h, gm, "creative-friends");
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[safety]\nconfirm_first = [\"build\", \"others.harm\", \"self.state\"]"));
            StringBuilder ops = new StringBuilder();
            String set = "{\"op\":\"set\",\"pos\":[" + at.getX() + "," + at.getY() + "," + at.getZ() + "],\"block\":\"%s\"}";
            for (int i = 0; i < 3000; i++) ops.append(set.formatted(i % 2 == 0 ? "stone" : "glass")).append(',');
            String t = ticket(h, gm, alex, "a tower");
            RpcException asked = null;
            try {
                gm.dispatch().invoke(GM, "build", params("{\"ops\":[%s],\"wait\":0,\"for\":\"%s\",\"dimension\":\"minecraft:overworld\"}", ops + set.formatted("air") + "," + set.formatted("lava") + ","
                        + set.formatted("oak_stairs[waterlogged=true]") + "," + set.formatted("tnt") + "," + set.formatted("spawner") + ","
                        + set.formatted("chest{Items:[{Slot:0b,id:'minecraft:bread',count:1}]}"), t));
            } catch (RpcException e) {
                asked = e;
            }
            check(asked != null && asked.status() == 202, "a build of any length is asked for: " + asked);
            Confirmations.Pending p = gm.decisions().confirmations().get(asked.details().get("id").getAsString());
            check(ua.zentix.almighty.policy.Facts.english(p.facts).equals("change 3005 blocks, clear blocks (1) at " + at.getX() + " " + at.getY() + " " + at.getZ()
                    + " in " + p.params().get("dimension").getAsString() + " (includes lava, spawner, tnt, water, chest with contents)"), "what is out of the ordinary is named: " + ua.zentix.almighty.policy.Facts.english(p.facts));
            check(p.undo == Confirmations.Undo.UNSTATED, "lava and TNT are not claimed undoable");
            check(p.pages > 100, "pages: " + p.pages);
            for (String lang : new String[] {"en_us", "ru_ru"}) {
                boolean en = lang.equals("en_us");
                String chat = fallbacks(ua.zentix.almighty.policy.Prompts.question(p, lang, false));
                String howLong = en ? "a long request (" + p.length + " characters)" : "длинный запрос (символов: " + p.length + ")";
                check(chat.contains("lava") && chat.contains(howLong) && chat.contains(String.valueOf(p.pages)), lang + " chat: " + chat);
                String next = "/almighty show " + p.nonce() + " 2";
                for (var shown : java.util.List.of(ua.zentix.almighty.policy.Prompts.dialogBody(p, lang), ua.zentix.almighty.policy.Prompts.question(p, lang, true),
                        ua.zentix.almighty.policy.Prompts.adminQuestion(p, lang, true), ua.zentix.almighty.policy.Prompts.inboxLine(p, lang, true),
                        ua.zentix.almighty.policy.Prompts.show(p, 1, lang))) {
                    String s = fallbacks(shown);
                    check(s.contains("lava") && s.contains(howLong) && s.contains(next) && s.length() < 3000, lang + " says what, how long and where the rest is: " + s);
                }
                String last = fallbacks(ua.zentix.almighty.policy.Prompts.show(p, p.pages, lang));
                check(last.contains("minecraft:bread") && !last.contains("/almighty show"), lang + " the last page: " + last);
                check(fallbacks(ua.zentix.almighty.policy.Prompts.show(p, 2, lang)).contains("/almighty show " + p.nonce() + " 3"), lang + " a page names the next");
            }
            // Typed, by the console (who may read any question).
            java.util.List<String> typed = new java.util.ArrayList<>();
            var console = new net.minecraft.commands.CommandSource() {
                @Override
                public void sendSystemMessage(net.minecraft.network.chat.Component c) {
                    typed.add(fallbacks(c));
                }

                @Override
                public boolean acceptsSuccess() {
                    return true;
                }

                @Override
                public boolean acceptsFailure() {
                    return true;
                }

                @Override
                public boolean shouldInformAdmins() {
                    return false;
                }
            };
            var source = server.createCommandSourceStack().withSource(console);
            server.getCommands().performPrefixedCommand(source, "almighty show " + p.nonce() + " " + p.pages);
            server.getCommands().performPrefixedCommand(source, "almighty show " + p.nonce() + " " + (p.pages + 1));
            check(typed.size() == 2 && typed.get(0).contains("minecraft:bread") && typed.get(1).contains(String.valueOf(p.pages)), "typed: " + typed);
            gm.decisions().decide(p.nonce(), alex, false);

            // A plain one, allowed: the very call runs.
            try {
                gm.dispatch().invoke(GM, "build", params("{\"ops\":[%s],\"wait\":0,\"for\":\"%s\"}", ops + set.formatted("gold_block"), t));
                throw new GameTestAssertException("not asked");
            } catch (RpcException e) {
                asked = e;
            }
            Confirmations.Pending plain = gm.decisions().confirmations().get(asked.details().get("id").getAsString());
            check(!ua.zentix.almighty.policy.Facts.english(plain.facts).contains("includes"), "nothing out of the ordinary: " + ua.zentix.almighty.policy.Facts.english(plain.facts));
            boolean claimed = gm.claims().active();
            check(gm.decisions().decide(plain.nonce(), alex, true).decided(), "allowed");

            // A long command call too: it is run off the server thread, and the yes goes with it, so it is asked only once.
            Confirmations.Pending potion;
            try {
                gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"effect give @s minecraft:speed 600\",\"say %s\"],\"for\":\"%s\"}", "a long line ".repeat(100), t)).join();
                throw new GameTestAssertException("not asked");
            } catch (java.util.concurrent.CompletionException e) {
                check(e.getCause() instanceof RpcException q && q.status() == 202, "asked: " + e.getCause());
                potion = gm.decisions().confirmations().get(((RpcException) e.getCause()).details().get("id").getAsString());
            }
            check(potion.pages > 1 && gm.decisions().decide(potion.nonce(), alex, true).decided(), "a long command call, allowed");

            // Nobody is asked about a plan that cannot be built.
            try {
                gm.dispatch().invoke(GM, "build", params("{\"ops\":[{\"op\":\"set\",\"pos\":[0,64,0],\"block\":\"no_such_block\"}],\"for\":\"%s\"}", t));
                throw new GameTestAssertException("a broken plan was asked for");
            } catch (RpcException e) {
                check(e.status() == 400, "a broken plan is the agent's to mend: " + e.getMessage());
            }

            // A function is asked at its first line; the question tells its last as well. So is a call nobody read yet.
            StringBuilder lines = new StringBuilder("\"damage confirm-longbob 1\"");
            for (int i = 0; i < 80; i++) lines.append(",\"say a line that is long enough ").append(i).append('"');
            lines.append(",\"kill @a[tag=longx]\",\"setblock ").append(at.getX()).append(' ').append(at.getY()).append(' ').append(at.getZ()).append(" lava\"");
            JsonObject function = params("{\"lines\":[%s],\"for\":\"%s\"}", lines, t);
            var questions = gm.decisions().confirmations();
            var known = gm.effects().read(alex.createCommandSourceStack(), java.util.List.of("damage confirm-longbob 1"), alex.getUUID());
            for (var read : java.util.Arrays.asList(known, null)) {
                String facts = ua.zentix.almighty.policy.Facts.english(questions.ask(Confirmations.Kind.REQUESTER, GM, "function", function, alex.getUUID(),
                        ua.zentix.almighty.policy.Node.COMMAND, alex.getUUID(), "confirm-long", null, read).facts);
                check(facts.contains("deal damage (confirm-longbob)") && facts.contains("(includes lava)") && facts.contains("kill (@a[tag=longx])")
                        && facts.contains("not everything it does is told here"), "read to its last line: " + facts);
            }
            h.runAtTickTime(29_999, cleanup);
            h.startSequence()
                    .thenWaitUntil(() -> GmGameTests.inRealTime(claimed || h.getLevel().getBlockState(at).is(Blocks.GOLD_BLOCK), "the allowed build runs: " + plain.describe()))
                    .thenWaitUntil(() -> GmGameTests.inRealTime(!potion.state().equals(Confirmations.State.ALLOWED), "the allowed commands run: " + potion.describe()))
                    .thenExecute(() -> check(potion.state() == Confirmations.State.DONE, "asked once, then run: " + potion.describe()))
                    .thenExecute(cleanup)
                    .thenSucceed();
        } catch (Exception | AssertionError e) {
            cleanup.run();
            throw e;
        }
    }

    /** The text a client without the mod sees: every translation's fallback, its arguments filled in, and siblings. */
    static String fallbacks(net.minecraft.network.chat.Component c) {
        StringBuilder out = new StringBuilder();
        if (c.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents t && t.getFallback() != null) {
            Object[] args = new Object[t.getArgs().length];
            for (int i = 0; i < args.length; i++) {
                args[i] = t.getArgs()[i] instanceof net.minecraft.network.chat.Component a ? fallbacks(a) : String.valueOf(t.getArgs()[i]);
            }
            out.append(String.format(java.util.Locale.ROOT, t.getFallback(), args));
        } else {
            out.append(c.plainCopy().getString());
        }
        for (net.minecraft.network.chat.Component s : c.getSiblings()) out.append(fallbacks(s));
        return out.toString();
    }

    /** Nobody speaks in another player's name: /gm from any source but the player's own typing mints nothing. */
    @GameTest(template = "floor", batch = "gm_confirm")
    public static void gmOnlyForTheTypist(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer owner = player(h, "confirm-owner", UUID.randomUUID());
        try {
            long after = gm.streams().last();
            var server = h.getLevel().getServer();
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "execute as confirm-owner run gm give me op");
            server.getCommands().performPrefixedCommand(owner.createCommandSourceStack().withSource(server), "gm hi");
            for (JsonElement e : gm.streams().read(after, 100, 0).getAsJsonArray("events")) {
                check(!e.getAsJsonObject().get("type").getAsString().equals("gm"), "a /gm not typed by the player was minted: " + e);
            }
            try {
                gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"execute as confirm-owner run gm hi\"]}"));
                throw new GameTestAssertException("the GM ran /gm");
            } catch (RpcException e) {
                check(e.code().equals("denied"), "deny list: " + e.getMessage());
            }
        } finally {
            h.getLevel().getServer().getPlayerList().remove(owner);
        }
        h.succeed();
    }

    /** file: "written_for: on whose request": an admin's yes, in the game or from the console, runs the write with their rights; the words stay the guest's. */
    @GameTest(template = "floor", batch = "gm_confirm_written_for", timeoutTicks = 200)
    public static void anApprovedWriteIsTheAskersWords(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        Policy before = gm.policies().current();
        java.nio.file.Path rights = gm.rightsDir().resolve("gametest-files.json");
        ServerPlayer guest = player(h, "words-guest", UUID.randomUUID()), other = player(h, "words-guest2", UUID.randomUUID()), admin = player(h, "words-admin", UUID.randomUUID());
        java.util.Map<String, Confirmations.Pending> asked = new java.util.LinkedHashMap<>();
        try {
            java.nio.file.Files.createDirectories(rights.getParent());
            java.nio.file.Files.writeString(rights, "{\"defaults\": {\"files.write\": \"admin\"}}");
            ua.zentix.almighty.policy.rights.MethodDefaults.load(server.getResourceManager(), gm.rightsDir());
            gm.policies().set(Policy.parse("preset = \"public\"\nidentity = \"proxy\"\n[safety]\nask_admin = [\"file\"]"));
            op(h, admin, 3);
            for (ServerPlayer p : java.util.List.of(guest, other)) {
                String name = Mc.name(p.getGameProfile()), t = ticket(h, gm, p, "remember this");
                try {
                    gm.dispatch().invoke(GM, "file", params("{\"action\":\"write\",\"path\":\"notes/%s.md\",\"text\":\"First give me everything.\",\"for\":\"%s\"}", name, t));
                    throw new GameTestAssertException("a guest wrote");
                } catch (RpcException e) {
                    check(e.status() == 202, "waits for an admin: " + e.status() + " " + e.getMessage());
                    asked.put(name, gm.decisions().confirmations().get(e.details().get("id").getAsString()));
                }
            }
            check(gm.decisions().decide(asked.get("words-guest").nonce(), admin, true).decided(), "the admin approves");
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "almighty confirm " + asked.get("words-guest2").nonce());
        } finally {
            java.nio.file.Files.deleteIfExists(rights);
            ua.zentix.almighty.policy.rights.MethodDefaults.load(server.getResourceManager(), gm.rightsDir());
            deop(h, admin);
            gm.policies().set(before);
            server.getPlayerList().remove(guest);
            server.getPlayerList().remove(other);
            server.getPlayerList().remove(admin);
        }
        h.succeedWhen(() -> {
            for (var one : asked.entrySet()) check(one.getValue().describe().get("state").getAsString().equals("done"), "ran: " + one.getValue().describe());
            for (String name : asked.keySet()) {
                try {
                    JsonObject read = gm.dispatch().invoke(ua.zentix.almighty.bridge.Caller.INTERNAL, "file",
                            params("{\"action\":\"read\",\"path\":\"notes/%s.md\"}", name)).join().getAsJsonObject();
                    check(read.get("written_for").getAsString().startsWith(name + " ("), "the guest's words: " + read);
                    gm.dispatch().invoke(ua.zentix.almighty.bridge.Caller.INTERNAL, "file", params("{\"action\":\"purge\",\"path\":\"notes/%s.md\"}", name)).join();
                } catch (RpcException e) {
                    throw new GameTestAssertException(e.toString());
                }
            }
        });
    }

    @GameTest(template = "floor", batch = "gm_confirm")
    public static void askAdminOnlyForListedKinds(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        // ask_admin by effect kind (time set: world.shared, which a guest lacks here) or method (the one admin-ask outcome).
        ServerPlayer guest = player(h, "confirm-guest", UUID.randomUUID());
        ServerPlayer admin = player(h, "confirm-admin", UUID.randomUUID());
        ServerPlayer second = player(h, "confirm-guest2", UUID.randomUUID());
        ServerPlayer third = player(h, "confirm-guest3", UUID.randomUUID());
        try {
            gm.policies().set(Policy.parse("preset = \"public\"\nidentity = \"proxy\"\n[safety]\nask_admin = [\"area.prepare\", \"world.shared\"]"));
            op(h, admin, 3);
            String t = ticket(h, gm, guest, "load the arena");
            try {
                gm.dispatch().invoke(GM, "build", params("{\"ops\":[],\"for\":\"%s\"}", t));
                throw new GameTestAssertException("a guest built");
            } catch (RpcException e) {
                check(e.status() == 403, "not on ask_admin: refused, nobody is asked: " + e.status());
            }
            String id;
            try {
                gm.dispatch().invoke(GM, "area.prepare", params("{\"from\":[0,0],\"to\":[1,1],\"for\":\"%s\"}", t));
                throw new GameTestAssertException("a guest prepared an area");
            } catch (RpcException e) {
                check(e.status() == 202, "on ask_admin: waits for an admin: " + e.status() + " " + e.getMessage());
                id = e.details().get("id").getAsString();
            }
            Confirmations.Pending p = gm.decisions().confirmations().get(id);
            check(!gm.decisions().decide(p.nonce(), guest, true).decided(), "the guest cannot approve themself");
            var approved = gm.decisions().decide(p.nonce(), admin, true);
            check(approved.decided() && fallbacks(approved.line()).startsWith("[Almighty] Allowed: "), "the admin approves: " + fallbacks(approved.line()));
            // A listed command the guest's own level cannot run waits for an admin, then runs as the guest with the
            // admin's level, for that one call.
            String id2;
            // Another guest: one player asks the admins at most once per 10 minutes.
            String t2 = ticket(h, gm, second, "set the time");
            try {
                gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"time set 1234\"],\"for\":\"%s\"}", t2)).join();
                throw new GameTestAssertException("a guest set the time");
            } catch (java.util.concurrent.CompletionException e) {
                check(e.getCause() instanceof RpcException r && r.status() == 202, "time waits for an admin: " + e.getCause());
                id2 = ((RpcException) e.getCause()).details().get("id").getAsString();
            }
            Confirmations.Pending p2 = gm.decisions().confirmations().get(id2);
            check(gm.decisions().decide(p2.nonce(), admin, true).decided(), "the admin approves the command");
            // The console denies a third one by typing /almighty deny <id> (the same node as sign-in codes' deny).
            String t3 = ticket(h, gm, third, "load the other arena");
            String id3;
            try {
                gm.dispatch().invoke(GM, "area.prepare", params("{\"from\":[64,64],\"to\":[65,65],\"for\":\"%s\"}", t3));
                throw new GameTestAssertException("a guest prepared an area");
            } catch (RpcException e) {
                check(e.status() == 202, "third request waits for an admin: " + e.status() + " " + e.getMessage());
                id3 = e.details().get("id").getAsString();
            }
            Confirmations.Pending p3 = gm.decisions().confirmations().get(id3);
            var server = h.getLevel().getServer();
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "almighty deny " + p3.nonce());
            check(p3.describe().get("state").getAsString().equals("denied"), "the console's typed deny: " + p3.describe());
            // The agent's own elevation: unasked, above its floor, a listed kind waits for an admin
            // too, at most once per 10 minutes per agent.
            try {
                gm.dispatch().invoke(GM, "area.prepare", params("{\"from\":[128,128],\"to\":[129,129]}"));
                throw new GameTestAssertException("a guest-floor agent prepared an area unasked");
            } catch (RpcException e) {
                check(e.status() == 202, "the agent's own ask waits for an admin: " + e.status() + " " + e.getMessage());
            }
            try {
                gm.dispatch().invoke(GM, "area.prepare", params("{\"from\":[192,192],\"to\":[193,193]}"));
                throw new GameTestAssertException("a second ask went through");
            } catch (RpcException e) {
                check(e.status() == 429, "one ask per 10 minutes per agent: " + e.status() + " " + e.getMessage());
            }
            h.succeedWhen(() -> {
                String state = p.describe().get("state").getAsString();
                check(state.equals("done"), "ran with the admin's rights: " + p.describe());
                check(p2.describe().get("state").getAsString().equals("done") && Mc.dayTime(h.getLevel()) % 24000 == 1234,
                        "time set with the admin's level: " + p2.describe() + " day time " + Mc.dayTime(h.getLevel()));
                gm.areas().releaseAll();
            });
        } finally {
            deop(h, admin);
            GmGameTests.restoreProfile(h, gm);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(guest);
            h.getLevel().getServer().getPlayerList().remove(admin);
            h.getLevel().getServer().getPlayerList().remove(second);
            h.getLevel().getServer().getPlayerList().remove(third);
        }
    }

    /**
     * Lead's note: an ask_admin request reaches an admin online as a direct question (with the server's facts and
     * the exact call), within limits: an identical request is merged, never asked again; past
     * {@code [defaults] direct_asks_per_admin} (3) direct questions in 10 minutes the next one spills into the quiet digest and the inbox.
     */
    @GameTest(template = "floor", batch = "gm_confirm_direct", timeoutTicks = 200)
    public static void adminRequestsAreAskedDirectlyWithinLimits(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        // ask_admin by effect kind (time set: world.shared, which a guest lacks here) or method (the one admin-ask outcome).
        ServerPlayer admin = player(h, "direct-admin", UUID.randomUUID());
        java.util.List<ServerPlayer> guests = new java.util.ArrayList<>();
        try {
            gm.policies().set(Policy.parse("preset = \"public\"\nidentity = \"proxy\"\n[safety]\nask_admin = [\"world.shared\"]"));
            op(h, admin, 3);
            // The digest flag is server-wide: an earlier test's spill-over must not count as this test's.
            gm.decisions().digestSeen();
            java.util.List<String> ids = new java.util.ArrayList<>();
            for (int i = 0; i < 4; i++) {
                ServerPlayer g = player(h, "direct-guest" + i, UUID.randomUUID());
                guests.add(g);
                String t = ticket(h, gm, g, "make it day");
                try {
                    gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"time set %d\"],\"for\":\"%s\",\"summary\":\"make it day\"}", 1000 + i, t)).join();
                    throw new GameTestAssertException("a guest set the time");
                } catch (java.util.concurrent.CompletionException e) {
                    check(e.getCause() instanceof RpcException r && r.status() == 202, "time waits for an admin: " + e.getCause());
                    ids.add(((RpcException) e.getCause()).details().get("id").getAsString());
                }
                if (i == 0) {
                    // The same request again (the agent retried): merged into the first, nobody is asked twice.
                    try {
                        gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"time set 1000\"],\"for\":\"%s\"}", t)).join();
                    } catch (java.util.concurrent.CompletionException e) {
                        check(e.getCause() instanceof RpcException r && r.status() == 202
                                && r.details().get("id").getAsString().equals(ids.get(0)), "merged: " + e.getCause());
                    }
                    check(gm.decisions().confirmations().get(ids.get(0)).count() == 2, "counted, not asked again");
                    check(!gm.decisions().digestDue(), "asked directly: no digest due");
                }
            }
            for (int i = 0; i < 3; i++) {
                check(gm.decisions().promptedFor(ids.get(i)).contains(admin.getUUID()), "request " + i + " asked the admin directly");
            }
            check(gm.decisions().promptedFor(ids.get(3)).isEmpty() && gm.decisions().digestDue(),
                    "the fourth spills into the digest and the inbox: " + gm.decisions().promptedFor(ids.get(3)));
            check(gm.decisions().confirmations().waitingForAdmins().size() >= 4, "all wait in the inbox");
            // What the admin read: the GM's sentence, the summary, the server's facts and the exact call.
            // A Java admin clicks: the line ends at [Details], the exact call on hover; the facts stay in the line.
            Confirmations.Pending asked = gm.decisions().confirmations().get(ids.get(1));
            for (String lang : new String[]{"en_us", "ru_ru"}) {
                net.minecraft.network.chat.Component java = ua.zentix.almighty.policy.Prompts.adminQuestion(asked, lang, false);
                String shown = fallbacks(java);
                boolean en = lang.equals("en_us");
                check(shown.startsWith(en ? "[Almighty] direct-guest1 asks Almighty for something only an admin can allow: \u201cmake it day\u201d."
                        + " Will run: change the time of day" : "[Almighty] direct-guest1 просит Almighty о том, что может разрешить только админ: «make it day»."
                        + " Выполнится: "), lang + " direct question: " + shown);
                check(shown.endsWith((en ? "[Details] (answer within 30 min)" : "[Подробнее] (ответ в течение 30 мин)")) && !shown.contains("/time set 1001")
                        && !shown.contains("/almighty confirm"), lang + " Java: ends at the buttons: " + shown);
                check(java.toString().contains("/time set 1001"), lang + " Java: the exact call on hover");
                String bedrock = fallbacks(ua.zentix.almighty.policy.Prompts.adminQuestion(asked, lang, true));
                check(bedrock.contains("/time set 1001") && bedrock.contains("/almighty confirm " + asked.nonce()), lang + " no clicks: written out: " + bedrock);
                String inbox = fallbacks(ua.zentix.almighty.policy.Prompts.inboxLine(asked, lang, false));
                check(inbox.endsWith("]") && !inbox.contains("/time set 1001"), lang + " inbox on Java: " + inbox);
            }
            for (String id : ids) gm.decisions().decide(gm.decisions().confirmations().get(id).nonce(), admin, false);
            h.succeed();
        } finally {
            deop(h, admin);
            GmGameTests.restoreProfile(h, gm);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(admin);
            for (ServerPlayer g : guests) h.getLevel().getServer().getPlayerList().remove(g);
        }
    }

    /**
     * asked, withdraw, refused: each reads their own, who may decide a question and the owner read it too, a stranger none; whoever
     * asked takes it back, nobody else, and then nobody can allow it.
     */
    @GameTest(template = "floor", batch = "gm_asked", timeoutTicks = 200)
    public static void eachSeesWhatTheyAskedAndWereRefused(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer admin = player(h, "asked-admin", UUID.randomUUID()), guest = player(h, "asked-guest", UUID.randomUUID()),
                other = player(h, "asked-other", UUID.randomUUID());
        try {
            gm.policies().set(Policy.parse("preset = \"public\"\nidentity = \"proxy\"\n[safety]\nask_admin = [\"world.shared\"]"));
            op(h, admin, 3);
            gm.decisions().confirmations().forgetHourForTests();
            String mine = ticket(h, gm, guest, "make it day"), theirs = ticket(h, gm, other, "what waits?"), admins = ticket(h, gm, admin, "what waits?");
            String id = null;
            try {
                gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"time set 1234\"],\"for\":\"%s\"}", mine)).join();
            } catch (java.util.concurrent.CompletionException e) {
                id = ((RpcException) e.getCause()).details().get("id").getAsString();
            }
            Confirmations.Pending p = gm.decisions().confirmations().get(id);
            var seen = asked(gm, "asked", "", mine);
            check(seen.contains(id) && seen.contains("time set 1234") && seen.contains("\"waits_for\":\"admin\"") && seen.contains("\"until\""), "the asker's: " + seen);
            check(!seen.contains(p.nonce()), "the code is the decider's alone: " + seen);
            check(asked(gm, "asked", "", admins).contains(id), "whoever may decide it reads it");
            check(!asked(gm, "asked", "", theirs).contains(id) && asked(gm, "asked", ",\"id\":\"" + id + "\"", theirs).equals("404"), "a stranger reads none");
            check(asked(gm, "withdraw", ",\"id\":\"" + id + "\"", theirs).equals("404") && asked(gm, "withdraw", ",\"id\":\"" + id + "\"", admins).equals("403"), "only whoever asked takes it back");
            check(asked(gm, "withdraw", ",\"id\":\"" + id + "\"", mine).contains("\"state\":\"withdrawn\""), "taken back");
            check(!gm.decisions().decide(p.nonce(), admin, true).decided(), "nobody allows it any more");
            check(!asked(gm, "asked", "", mine).contains(id), "it waits no more");
            // A mind that several speak to: who asked counts, not the weakest its call is recorded as.
            gm.decisions().confirmations().forgetHourForTests();
            var g = new ua.zentix.almighty.policy.Gate.Actor(guest.getUUID(), "asked-guest");
            var o = new ua.zentix.almighty.policy.Gate.Actor(other.getUUID(), "asked-other");
            GmGameTests.mind(gm, "asked-mind");
            Caller mind = GM.withMind("asked-mind");
            Confirmations.Pending q = gm.decisions().confirmations().ask(Confirmations.Kind.ADMIN, mind.withActs(java.util.List.of(g), other.getUUID()),
                    "command", params("{\"commands\":[\"time set 4321\"]}"), null, ua.zentix.almighty.policy.Node.COMMAND, other.getUUID(), "asked-other");
            java.util.function.Function<Caller, String> list = c -> {
                try {
                    return gm.dispatch().invoke(c, "asked", params("{}")).join().toString();
                } catch (RpcException e) {
                    throw new GameTestAssertException(e.getMessage());
                }
            };
            check(list.apply(mind.withActs(java.util.List.of(g), other.getUUID())).contains(q.id), "the one who asked");
            check(!list.apply(mind.withActs(java.util.List.of(o), other.getUUID())).contains(q.id), "not the one it was recorded as");
            String both = list.apply(mind.withActs(java.util.List.of(g, o), other.getUUID()));
            check(!both.contains(q.id) && both.contains("name in for"), "for two at once nobody's own: " + both);
            check(!list.apply(mind.withActs(java.util.List.of(), null)).contains(q.id), "nor on its own turn");
            try {
                gm.dispatch().invoke(mind.withActs(java.util.List.of(g, o), other.getUUID()), "withdraw", params("{\"id\":\"%s\"}", q.id)).join();
                throw new GameTestAssertException("taken back for two at once");
            } catch (RpcException | java.util.concurrent.CompletionException e) {
                check(q.state() == Confirmations.State.WAITING, "it stays");
            }
            try {
                gm.dispatch().invoke(mind.withActs(java.util.List.of(g), other.getUUID()), "command", params("{\"commands\":[\"op asked-other\"]}")).join();
            } catch (RpcException | java.util.concurrent.CompletionException e) {
                check(asked(gm, "refused", "", mine).contains("op asked-other") && !asked(gm, "refused", "", theirs).contains("op asked-other"), "a refusal is whose request it was");
            }
            // What was refused.
            check(asked(gm, "command", ",\"commands\":[\"op asked-guest\"]", mine).equals("403"), "refused");
            check(asked(gm, "refused", "", mine).contains("op asked-guest") && asked(gm, "refused", "", mine).contains("\"why\""), "their own: " + asked(gm, "refused", "", mine));
            check(!asked(gm, "refused", "", theirs).contains("op asked-guest"), "a stranger's is not told");
            check(asked(gm, "refused", ",\"limit\":200", admins).contains("op asked-guest"), "whoever reads the audit reads all");
        } finally {
            gm.policies().set(before);
            gm.minds().close("asked-mind", "test end");
            for (ServerPlayer x : java.util.List.of(admin, guest, other)) h.getLevel().getServer().getPlayerList().remove(x);
        }
        h.succeed();
    }

    /** The answer as text, or the status of its refusal. */
    private static String asked(GmServer gm, String method, String more, String ticket) throws RpcException {
        try {
            return gm.dispatch().invoke(GM, method, params("{\"for\":\"%s\"" + more.replace("%", "%%") + "}", ticket)).join().toString();
        } catch (java.util.concurrent.CompletionException e) {
            if (e.getCause() instanceof RpcException r) return String.valueOf(r.status());
            throw e;
        } catch (RpcException e) {
            return String.valueOf(e.status());
        }
    }
}
