package ua.zentix.almighty.clients;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.Api;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Method;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.rules.Declarative.Creator;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * The bridge's methods for programs on clients: {@code client} (what {@code file} does on {@code client/<name>}: write,
 * read, list, history, undo, remove, purge) and {@code client.run} ({@code script {on, code | path, args}}); and a rule's write.
 */
public final class ClientMethods {
    private ClientMethods() {}

    public static void add(GmServer gm, Map<String, Method> m) {
        m.put("client", a -> client(gm, a));
        m.put("client.run", a -> {
            String player = a.string("on"), code = a.string("code");
            // As a script reads them; on the first line, so an error's line stays the code's own.
            if (a.has("args")) code = "const args = " + a.object("args") + "; " + code;
            String runs = code;
            if (code.length() > Program.MAX_CODE) throw RpcException.badRequest("code: at most " + Program.MAX_CODE / 1024 + " KB; a picture or other large data goes by name: write it as a file under media/ (note client_programs)");
            int wait = Math.clamp(a.integer("wait", Clients.RUN_S, 0, 50), 1, Clients.RUN_S);
            Clients.Who who = who(gm, a);
            return gm.onMain(() -> {
                ServerPlayer p = Logins.byName(gm.server(), player);
                if (p == null || !Logins.here(p)) throw RpcException.notFound("No player " + player + " online");
                if (gm.bots().of(p) != null) throw RpcException.badRequest(player + " is a bot: it has no client");
                boolean own = p.getUUID().equals(who.me().player());
                who.require(own ? Node.CLIENT_SELF : Node.CLIENT, own ? "a program on the player's own client" : "a program on another player's client");
                return gm.clients().run(p, who.me(), runs, wait);
            }).thenCompose(f -> f).thenApply(o -> (JsonElement) o);
        });
    }

    private static CompletableFuture<JsonElement> client(GmServer gm, Args a) throws RpcException {
        String action = a.string("action", "list");
        Clients.Who who = who(gm, a);
        if (action.equals("list")) return gm.onMain(() -> gm.clients().list(who));
        String name = a.string("name");
        return switch (action) {
            case "read" -> gm.onMain(() -> gm.clients().read(who, name));
            case "history" -> gm.onMain(() -> gm.clients().history(who, name));
            case "remove", "purge" -> gm.onMain(() -> gm.clients().remove(who, name, action.equals("purge")));
            case "undo" -> answered(gm, name, gm.onMain(() -> gm.clients().undo(who, name)));
            case "write" -> {
                Text t = Text.of(a.raw());
                yield answered(gm, name, gm.onMain(() -> write(gm, who, name, t)));
            }
            default -> throw RpcException.badRequest("action: write, read, list, history, undo, remove or purge");
        };
    }

    /** The report once every client has answered, at the latest after {@link Clients#START_S} seconds. */
    private static CompletableFuture<JsonElement> answered(GmServer gm, String name, CompletableFuture<CompletableFuture<Void>> work) {
        return work.thenCompose(done -> done.completeOnTimeout(null, Clients.START_S, TimeUnit.SECONDS))
                .thenCompose(v -> gm.onMain(() -> gm.clients().report(name)));
    }

    /** What a write says; {@code players} null: not given. */
    private record Text(boolean all, List<String> players, String code, JsonObject data) {
        static Text of(JsonObject o) throws RpcException {
            if (JsonFields.has(o, "code") && JsonFields.string(o, "code") == null) throw RpcException.badRequest("code: JavaScript text");
            JsonElement data = o.get("data");
            if (JsonFields.has(o, "data") && !data.isJsonObject()) throw RpcException.badRequest("data: an object");
            boolean all = "all".equals(JsonFields.string(o, "players"));
            List<String> names = null;
            if (!all && JsonFields.has(o, "players")) {
                names = o.get("players").isJsonArray() ? JsonFields.strings(o.get("players")) : List.of();
                if (names.isEmpty()) throw RpcException.badRequest("players: \"all\" or a list of names (to end the program, write an empty text)");
            }
            Text t = new Text(all, names, JsonFields.string(o, "code"), data instanceof JsonObject d ? d : null);
            if (!all && names == null && t.code == null && t.data == null) throw RpcException.badRequest("nothing to write: players, code or data");
            return t;
        }
    }

    private static CompletableFuture<Void> write(GmServer gm, Clients.Who who, String name, Text t) throws RpcException {
        List<Program.Person> players = null;
        if (t.players() != null) {
            players = new ArrayList<>();
            for (String n : t.players()) {
                com.mojang.authlib.GameProfile p = gm.people().person(n);
                if (p == null) throw RpcException.notFound(gm.people().nobody(n));
                if (gm.bots().isBotName(Mc.name(p))) throw RpcException.badRequest(n + " is a bot: it has no client");
                Program.Person one = new Program.Person(Mc.id(p), Mc.name(p));
                if (players.stream().noneMatch(x -> x.id().equals(one.id()))) players.add(one);
            }
        }
        return gm.clients().write(who, name, players, t.all(), t.code(), t.data());
    }

    /** Whether {@code c}'s own call might write the {@code data} of program {@code name} now. Server thread. */
    public static boolean mayWrite(GmServer gm, ua.zentix.almighty.bridge.Caller c, String name) {
        try {
            gm.clients().mayWrite(who(gm, new Args(new JsonObject(), c)), name == null ? "" : name);
            return true;
        } catch (RpcException e) {
            return false;
        }
    }

    private static Clients.Who who(GmServer gm, Args a) throws RpcException {
        Creator me = Api.creator(gm, a);
        return new Clients.Who() {
            @Override
            public Creator me() {
                return me;
            }

            @Override
            public void require(Node node, String why) throws RpcException {
                gm.gate().require(a.caller(), a.raw(), node, why);
            }
        };
    }

    /**
     * A rule's {@code {"file": {"path": "client/<name>", "text": ...}}} as its creator, in the rule's change: how a program's
     * event is answered with no model in between. {@code text}: JSON, already filled in ({@code Declarative.fillJson}).
     */
    public static void write(GmServer gm, Creator c, String name, String text) throws RpcException {
        Clients.Who who = new Clients.Who() {
            @Override
            public Creator me() {
                return c;
            }

            @Override
            public void require(Node node, String why) throws RpcException {
                if (c.agent() == null || gm.gate().holds(c.agent(), c.player(), node, c.mind())) return;
                throw new RpcException(403, "policy", c.describe() + " may not " + node.description() + " (" + why + ")");
            }
        };
        if (text.isBlank()) {
            gm.clients().remove(who, name, false);
            return;
        }
        JsonObject o;
        try {
            o = com.google.gson.JsonParser.parseString(text).getAsJsonObject();
        } catch (RuntimeException e) {
            throw RpcException.badRequest("client/" + name + ": the text is a JSON object {players?, code?, data?}");
        }
        write(gm, who, name, Text.of(o));
    }
}
