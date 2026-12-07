package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import com.sun.net.httpserver.HttpServer;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.platform.Platform;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.ui.UiChannel;
import ua.zentix.almighty.ui.UiPayload;
import ua.zentix.almighty.ui.UiProtocol;
import ua.zentix.almighty.voice.ElevenLabs;
import ua.zentix.almighty.voice.Voice;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * The optional client part's channel (ui/UiProtocol) on a server: a player whose client lacks the channel is never
 * sent anything and nothing breaks; a spoken {@code ask} is the same {@code gm} feed event as {@code /gm} (ticket,
 * routing, untrusted text) marked {@code input: "voice"}; voice tokens are refused without a key or the right, and
 * minted off the server thread against the provider (here a local stand-in) within the speech quota. Mock
 * connections cannot carry a client's channel registration on every loader, so the replies are seen through a
 * recording transport around the loader's own.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmVoiceGameTests {
    private GmVoiceGameTests() {}

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    /** Records what the server would send to the listed players (the others: the loader's own answer). */
    private static final class Recording implements UiChannel.Transport {
        final UiChannel.Transport real;
        final List<UUID> clients;
        final List<String> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
        final List<UUID> to = new java.util.concurrent.CopyOnWriteArrayList<>();

        Recording(UiChannel.Transport real, List<UUID> clients) {
            this.real = real;
            this.clients = clients;
        }

        @Override
        public boolean has(ServerPlayer player) {
            return clients.contains(player.getUUID()) || real.has(player);
        }

        @Override
        public void send(ServerPlayer player, UiPayload payload) {
            to.add(player.getUUID());
            sent.add(payload.json());
        }

        JsonObject last(String type) {
            for (int i = sent.size() - 1; i >= 0; i--) {
                JsonObject o = com.google.gson.JsonParser.parseString(sent.get(i)).getAsJsonObject();
                if (o.get("type").getAsString().equals(type)) return o;
            }
            return null;
        }
    }

    /**
     * A player whose client has every other mod's channels but not Almighty's (a client without the client part).
     * NeoForge: the mock setup of every registered channel, ours removed (a bare connection cannot join: Immersive
     * Aircraft sends its own packets on login, which NeoForge refuses without their channels); Fabric: mock
     * connections register no channels at all.
     */
    private static ServerPlayer withoutChannel(GameTestHelper h, String name) {
        GameProfile profile = new GameProfile(UUID.randomUUID(), name);
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
        ServerPlayer player = new ServerPlayer(h.getLevel().getServer(), h.getLevel(), profile, cookie.clientInformation());
        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        new EmbeddedChannel(connection);
        Platform.get().configureMockConnection(connection);
        //? if neoforge {
        var setup = net.neoforged.neoforge.network.registration.ChannelAttributes.getPayloadSetup(connection);
        java.util.Map<net.minecraft.network.ConnectionProtocol, java.util.Map<net.minecraft.resources.ResourceLocation, net.neoforged.neoforge.network.registration.NetworkChannel>> without = new java.util.HashMap<>();
        setup.channels().forEach((protocol, channels) -> {
            var kept = new java.util.HashMap<>(channels);
            kept.remove(UiPayload.TYPE.id());
            without.put(protocol, kept);
        });
        net.neoforged.neoforge.network.registration.ChannelAttributes.setPayloadSetup(connection,
                new net.neoforged.neoforge.network.registration.NetworkPayloadSetup(without));
        //?}
        h.getLevel().getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
        //? if >=26.1
        /*player.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());*/
        return player;
    }

    /**
     * A mock player that stays online across ticks: a subclass, as GameTest's own mock players are (NeoForge 26.x
     * syncs configs each tick to every plain {@code ServerPlayer} and fails for one that skipped the configuration
     * phase).
     */
    private static ServerPlayer lasting(GameTestHelper h, String name, UUID id) {
        GameProfile profile = new GameProfile(id, name);
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
        ServerPlayer player = new ServerPlayer(h.getLevel().getServer(), h.getLevel(), profile, cookie.clientInformation()) {};
        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        new EmbeddedChannel(connection);
        Platform.get().configureMockConnection(connection);
        h.getLevel().getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
        //? if >=26.1
        /*player.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());*/
        return player;
    }

    /** A vanilla client (no channel) is never sent a byte, whatever it sends; the real transport says it lacks the channel. */
    @GameTest(template = "floor", batch = "gm_voice_vanilla")
    public static void aClientWithoutTheChannelGetsNothing(GameTestHelper h) {
        UiChannel.Transport real = UiChannel.transport();
        ServerPlayer p = withoutChannel(h, "voice_vanilla");
        Recording rec = new Recording(real, List.of());
        try {
            check(real != null, "the loader set a transport");
            check(!real.has(p), "a connection without the channel");
            ServerPlayer modded = player(h, "voice_modded", UUID.randomUUID());
            //? if neoforge
            check(real.has(modded), "the same mock setup with the channel has it (the check is real)");
            h.getLevel().getServer().getPlayerList().remove(modded);
            check(!UiChannel.reaches(p), "not reached");
            UiChannel.transport(rec);
            check(!UiChannel.send(p, UiProtocol.welcome(null)), "nothing sent");
            // A forged or confused client sending anyway: handled, never answered, never a crash.
            UiChannel.receive(p, UiProtocol.hello(List.of("voice")));
            UiChannel.receive(p, UiProtocol.voiceToken(1));
            UiChannel.receive(p, "{not json");
            UiChannel.receive(p, "{\"type\":\"unknown.thing\"}");
            check(rec.sent.isEmpty(), "sent: " + rec.sent);
        } finally {
            UiChannel.transport(real);
            h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }

    /** A spoken message is a /gm message: the same gm event (ticket, routing, untrusted text), input voice, and the client hears it went. */
    @GameTest(template = "floor", batch = "gm_voice_ask")
    public static void askIsTheSameGmEventMarkedVoice(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        UiChannel.Transport real = UiChannel.transport();
        Policy before = gm.policies().current();
        ServerPlayer p = player(h, "voice_ask", UUID.randomUUID());
        Recording rec = new Recording(real, List.of(p.getUUID()));
        try {
            gm.policies().set(Policy.parse("preset = \"public\""));
            UiChannel.transport(rec);
            long after = gm.streams().last();
            h.getLevel().getServer().getCommands().performPrefixedCommand(p.createCommandSourceStack(), "gm build a bridge");
            UiChannel.receive(p, UiProtocol.ask("  build a tower\n", "voice"));
            // A minute of speech arrives whole (B14: the chat box's 256 cut it).
            String minute = "word ".repeat(300).strip();
            UiChannel.receive(p, UiProtocol.ask(minute, "voice"));
            UiChannel.receive(p, UiProtocol.ask("x".repeat(UiProtocol.MAX_ASK + 1), "voice"));
            List<JsonObject> events = new ArrayList<>();
            for (JsonElement e : gm.streams().read(after, 4096, 0).getAsJsonArray("events")) {
                JsonObject o = e.getAsJsonObject();
                if (o.get("type").getAsString().equals("gm") && "voice_ask".equals(o.has("player") ? o.get("player").getAsString() : null)) events.add(o);
            }
            check(events.size() == 3, "three gm events (the too long one never reaches the feed): " + events);
            check(events.get(2).get("text").getAsString().equals(minute), "the long ask whole: " + events.get(2).get("text").getAsString().length());
            JsonObject typed = events.get(0), spoken = events.get(1);
            check(typed.get("via").getAsString().equals("gm") && !typed.has("input"), "typed: " + typed);
            check(spoken.get("via").getAsString().equals("gm") && spoken.get("input").getAsString().equals("voice"), "spoken: " + spoken);
            check(spoken.get("text").getAsString().equals("build a tower"), "text: " + spoken);
            check(spoken.has("ticket") && spoken.get("addressed").getAsBoolean() && spoken.get("untrusted").toString().contains("text"), "as /gm: " + spoken);
            java.util.Set<String> a = new java.util.TreeSet<>(typed.keySet()), b = new java.util.TreeSet<>(spoken.keySet());
            a.add("input");
            check(a.equals(b), "the same fields, and input: " + a + " vs " + b);
            check(gm.tickets().check(spoken.get("ticket").getAsString(), spoken.get("agent").getAsString()).player().equals(p.getUUID()),
                    "the ticket is the speaker's");
            JsonObject result = rec.last(UiProtocol.ASK_RESULT);
            check(result != null && !result.get("ok").getAsBoolean() && result.get("refusal").getAsString().equals("too_long"), "last result: " + result);
            check(rec.sent.stream().filter(s -> s.contains("\"ok\":true")).count() == 2, "the short and the long ask were delivered: " + rec.sent);
        } finally {
            UiChannel.transport(real);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }

    /**
     * 06.12 P3: a message written in the long-text box is the player's own /gm message, whole up to 2000 characters,
     * line breaks kept, marked input box: the 26.x dialog's submit (its custom click action, handled with the player)
     * and the 1.21.1 client's ask {via: box}. /gm alone opens the client's box only for a client that offers it, and
     * never on 26.x (the vanilla dialog is the box there). Not covered: the dialog and the client screen themselves
     * (no client in GameTest); the custom click's arrival with its player is the loader's event (NeoForge) or
     * CustomClickMixin (Fabric), exercised by players, not here.
     */
    @GameTest(template = "floor", batch = "gm_voice_box")
    public static void theLongTextBoxIsTheSameGmEventMarkedBox(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        UiChannel.Transport real = UiChannel.transport();
        Policy before = gm.policies().current();
        ServerPlayer p = player(h, "voice_box", UUID.randomUUID());
        Recording rec = new Recording(real, List.of(p.getUUID()));
        try {
            gm.policies().set(Policy.parse("preset = \"public\""));
            UiChannel.transport(rec);
            UiChannel.receive(p, UiProtocol.hello(List.of("voice")));
            h.getLevel().getServer().getCommands().performPrefixedCommand(p.createCommandSourceStack(), "gm");
            check(rec.last(UiProtocol.COMPOSE) == null, "a client without the box is not told to open one");
            UiChannel.receive(p, UiProtocol.hello(List.of("voice", UiProtocol.FEATURE_COMPOSE)));
            h.getLevel().getServer().getCommands().performPrefixedCommand(p.createCommandSourceStack(), "gm");
            JsonObject compose = rec.last(UiProtocol.COMPOSE);
            if (ua.zentix.almighty.platform.Mc.hasDialogs()) check(compose == null, "26.x: the vanilla dialog, not the client's box");
            else check(compose != null && compose.get("max").getAsInt() == UiProtocol.MAX_ASK, "1.21.1: the client's box opens: " + compose);

            long after = gm.streams().last();
            String letter = "Dear Almighty,\n" + "please build a harbour. ".repeat(60).strip() + "\nThanks";
            String full = "x".repeat(1000) + "\n" + "y".repeat(UiProtocol.MAX_ASK - 1001);
            net.minecraft.nbt.CompoundTag payload = new net.minecraft.nbt.CompoundTag();
            payload.putString(ua.zentix.almighty.feed.LongText.KEY, letter);
            check(ua.zentix.almighty.feed.LongText.click(p, ua.zentix.almighty.feed.LongText.action(), payload), "the dialog's submit is ours");
            check(!ua.zentix.almighty.feed.LongText.click(p, net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("other", "thing"), payload),
                    "another action is left to vanilla and its mod");
            UiChannel.receive(p, UiProtocol.ask(full, UiProtocol.VIA_BOX));
            UiChannel.receive(p, UiProtocol.ask(full + "z", UiProtocol.VIA_BOX));
            payload.putString(ua.zentix.almighty.feed.LongText.KEY, full + "z");
            ua.zentix.almighty.feed.LongText.click(p, ua.zentix.almighty.feed.LongText.action(), payload);
            List<JsonObject> events = new ArrayList<>();
            for (JsonElement e : gm.streams().read(after, 4096, 0).getAsJsonArray("events")) {
                JsonObject o = e.getAsJsonObject();
                if (o.get("type").getAsString().equals("gm") && "voice_box".equals(o.has("player") ? o.get("player").getAsString() : null)) events.add(o);
            }
            check(events.size() == 2, "the dialog's and the client's message; the two past the cap never reach the feed: " + events.size());
            check(events.get(0).get("text").getAsString().equals(letter), "the dialog's text whole, line breaks kept");
            check(events.get(1).get("text").getAsString().equals(full), "the client's 2000 characters whole");
            for (JsonObject e : events) {
                check(e.get("via").getAsString().equals("gm") && e.get("input").getAsString().equals("box"), "a /gm message marked box: " + e.keySet());
                check(e.has("ticket") && e.get("untrusted").toString().contains("text"), "the player's own, untrusted");
            }
            JsonObject result = rec.last(UiProtocol.ASK_RESULT);
            check(result != null && result.get("refusal").getAsString().equals("too_long") && result.get("via").getAsString().equals("box"), "refused whole: " + result);
        } finally {
            UiChannel.transport(real);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }

    /** Live: the owner sets the key after the player joined; the player's client is told at once, and told why when off. */
    @GameTest(template = "floor", batch = "gm_voice_live")
    public static void aKeySetAfterJoinReachesTheClient(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        UiChannel.Transport real = UiChannel.transport();
        Policy before = gm.policies().current();
        Path dir = Files.createTempDirectory("almighty-voice-live");
        Voice voice = Voice.start(server, dir, new ElevenLabs(URI.create("http://127.0.0.1:9")));
        ServerPlayer p = lasting(h, "voice_live", UUID.randomUUID());
        ServerPlayer quiet = lasting(h, "voice_quiet", UUID.randomUUID());
        Recording rec = new Recording(real, List.of(p.getUUID(), quiet.getUUID()));
        try {
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\""));
            Nodes.refresh(server);
            UiChannel.transport(rec);
            UiChannel.receive(p, UiProtocol.hello(List.of("voice")));
            JsonObject first = rec.last(UiProtocol.WELCOME);
            check(first.getAsJsonObject("features").get("voice").isJsonNull()
                    && first.getAsJsonObject("features").get("voice_off").getAsString().equals("no_key"), "off, and why: " + first);
            int sent = rec.sent.size();
            voice.key(ElevenLabs.ID, ua.zentix.almighty.voice.Secret.of("sk_" + "b".repeat(40)));
            check(rec.sent.size() == sent + 1, "one fresh welcome, only to the client that said hello: " + rec.sent);
            JsonObject again = rec.last(UiProtocol.WELCOME);
            check(again.getAsJsonObject("features").get("voice").isJsonObject() && !again.getAsJsonObject("features").has("voice_off"), "now on: " + again);
            check(rec.to.stream().noneMatch(id -> id.equals(quiet.getUUID())), "a client that never said hello hears nothing");
            voice.tick();
            check(rec.sent.size() == sent + 1, "no change, no message");
            voice.clearKey();
            check("no_key".equals(rec.last(UiProtocol.WELCOME).getAsJsonObject("features").get("voice_off").getAsString()), "off again: " + rec.sent);
        } finally {
            UiChannel.transport(real);
            gm.policies().set(before);
            Nodes.refresh(server);
            Voice.start(server, Platform.get().configDir().resolve(Almighty.ID));
            server.getPlayerList().remove(p);
            server.getPlayerList().remove(quiet);
        }
        h.succeed();
    }

    /**
     * Tokens: refused without a key and without the right (almighty.voice, member); with a key, minted against the
     * provider off the server thread and answered on it, the speech minutes reserved; the welcome names the feature
     * only where it is usable.
     */
    @GameTest(template = "floor", batch = "gm_voice_token", timeoutTicks = 4000)
    public static void tokensNeedKeyRightAndQuota(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        UiChannel.Transport real = UiChannel.transport();
        Policy before = gm.policies().current();
        HttpServer provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/v1/single-use-token/realtime_scribe", ex -> {
            byte[] b = ("{\"token\":\"sutkn_test_" + ex.getRequestHeaders().getFirst("xi-api-key").length() + "\"}").getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        provider.start();
        Path dir = Files.createTempDirectory("almighty-voice");
        Voice voice = Voice.start(server, dir, new ElevenLabs(URI.create("http://127.0.0.1:" + provider.getAddress().getPort())));
        ServerPlayer member = lasting(h, "voice_member", UUID.randomUUID());
        ServerPlayer guest = lasting(h, "voice_guest", UUID.nameUUIDFromBytes("OfflinePlayer:voice_guest".getBytes(StandardCharsets.UTF_8)));
        Recording rec = new Recording(real, List.of(member.getUUID(), guest.getUUID()));
        Runnable restore = () -> {
            UiChannel.transport(real);
            gm.policies().set(before);
            Nodes.refresh(server);
            provider.stop(0);
            Voice.start(server, Platform.get().configDir().resolve(Almighty.ID));
            server.getPlayerList().remove(member);
            server.getPlayerList().remove(guest);
        };
        try {
            // Friends with proxy identity: a random UUID is a verified member, the name-derived one an unverified guest.
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\""));
            Nodes.refresh(server);
            UiChannel.transport(rec);
            UiChannel.receive(member, UiProtocol.voiceToken(1));
            check("no_key".equals(rec.last(UiProtocol.VOICE_TOKEN_RESULT).get("refusal").getAsString()), "no key: " + rec.sent);
            UiChannel.receive(member, UiProtocol.hello(List.of("voice")));
            check(rec.last(UiProtocol.WELCOME).getAsJsonObject("features").get("voice").isJsonNull(), "no key, no voice feature");
            voice.key(ElevenLabs.ID, ua.zentix.almighty.voice.Secret.of("sk_" + "a".repeat(40)));
            check(!voice.status().toString().contains("aaaa"), "status shows no key material: " + voice.status());
            UiChannel.receive(guest, UiProtocol.voiceToken(1));
            check("rights".equals(rec.last(UiProtocol.VOICE_TOKEN_RESULT).get("refusal").getAsString()), "a guest: " + rec.sent);
            UiChannel.receive(guest, UiProtocol.hello(List.of("voice")));
            check(rec.last(UiProtocol.WELCOME).getAsJsonObject("features").get("voice").isJsonNull(), "a guest is offered no voice");
            UiChannel.receive(member, UiProtocol.hello(List.of("voice")));
            JsonObject feature = rec.last(UiProtocol.WELCOME).getAsJsonObject("features").getAsJsonObject("voice");
            check(feature != null && feature.get("provider").getAsString().equals("elevenlabs") && feature.get("seconds_left").getAsInt() == 3600, "member: " + feature);
            UiChannel.receive(member, UiProtocol.voiceToken(2));
        } catch (Exception | Error e) {
            restore.run();
            throw e;
        }
        // Checked once the provider answered (by the wall clock: GameTest ticks may run far faster than real time);
        // the shared state (policy, transport, voice) is restored exactly once, pass, fail or time-out.
        String[] failure = new String[1];
        boolean[] done = new boolean[1];
        long deadline = System.currentTimeMillis() + 10_000;
        h.succeedWhen(() -> {
            if (!done[0]) {
                JsonObject r = rec.last(UiProtocol.VOICE_TOKEN_RESULT);
                if (r == null || !r.has("token")) {
                    if (System.currentTimeMillis() < deadline) {
                        try {
                            Thread.sleep(5);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        throw new GameTestAssertException("waiting for the token: " + rec.sent);
                    }
                    done[0] = true;
                    failure[0] = "no token within 10 s: " + rec.sent;
                    restore.run();
                    throw new GameTestAssertException(failure[0]);
                }
                done[0] = true;
                try {
                    check(r.get("token").getAsString().equals("sutkn_test_43"), "the provider got the key in its header: " + r);
                    check(r.get("n").getAsInt() == 2, "the result names its utterance: " + r);
                    check(r.get("max_seconds").getAsInt() == 60 && r.get("model").getAsString().equals(voice.model()), "result: " + r);
                    check(voice.feature(member).get("seconds_left").getAsInt() == 3540, "60 s reserved until the client reports");
                    UiChannel.receive(member, UiProtocol.voiceUsed(1, 30));
                    check(voice.feature(member).get("seconds_left").getAsInt() == 3540, "another utterance's report counts for nothing");
                    UiChannel.receive(member, UiProtocol.voiceUsed(2, 20.5, 380, "sent", 42));
                    check(voice.feature(member).get("seconds_left").getAsInt() == 3579, "settled to 21 s: " + voice.feature(member));
                    UiChannel.receive(member, "{\"type\":\"voice.used\",\"n\":2,\"seconds\":1,\"outcome\":{},\"text_length\":\"x\"}");
                    check(voice.feature(member).get("seconds_left").getAsInt() == 3579, "a repeat or malformed report changes nothing");
                    check(rec.to.stream().allMatch(id -> id.equals(member.getUUID()) || id.equals(guest.getUUID())), "only the asking players");
                    // Item 6 of 07.12b: the cap is the owner's [voice] utterance_seconds, offered to the client as max_seconds.
                    ua.zentix.almighty.voice.VoiceConfig.UTTERANCE_SECONDS.set(90);
                    try {
                        check(voice.feature(member).get("max_seconds").getAsInt() == 90, "the owner's cap: " + voice.feature(member));
                    } finally {
                        ua.zentix.almighty.voice.VoiceConfig.UTTERANCE_SECONDS.set(60);
                    }
                } catch (RuntimeException e) {
                    failure[0] = e.getMessage();
                } finally {
                    restore.run();
                }
            }
            if (failure[0] != null) throw new GameTestAssertException(failure[0]);
        });
    }
}
