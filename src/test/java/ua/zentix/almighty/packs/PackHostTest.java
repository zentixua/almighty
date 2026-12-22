package ua.zentix.almighty.packs;

import com.google.gson.JsonObject;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.RpcException;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** E6.6: the game port tells HTTP from Minecraft by its first bytes; only pack paths are ours; the document round-trips. */
class PackHostTest {
    private static ByteBuf bytes(int... b) {
        ByteBuf buf = Unpooled.buffer();
        for (int x : b) buf.writeByte(x);
        return buf;
    }

    private static ByteBuf text(String s) {
        return Unpooled.copiedBuffer(s, StandardCharsets.US_ASCII);
    }

    @Test
    void httpIsToldFromMinecraft() {
        assertEquals(PackHost.Kind.HTTP, PackHost.decide(text("GET /pack/x HTTP/1.1")));
        assertEquals(PackHost.Kind.HTTP, PackHost.decide(text("HEAD /pack/x HTTP/1.1")));
        assertEquals(PackHost.Kind.MORE, PackHost.decide(text("GE")), "too short to tell");
        assertEquals(PackHost.Kind.MORE, PackHost.decide(text("HEA")), "too short to tell");
        assertEquals(PackHost.Kind.MINECRAFT, PackHost.decide(bytes(0xFE, 0x01)), "the legacy ping");
        // A handshake of 71 bytes starts 'G' then packet id 0: never GET, handed on at its second byte, never held back.
        assertEquals(PackHost.Kind.MORE, PackHost.decide(bytes(71)));
        assertEquals(PackHost.Kind.MINECRAFT, PackHost.decide(bytes(71, 0)));
        assertEquals(PackHost.Kind.MINECRAFT, PackHost.decide(bytes(72, 0)), "'H' then id 0 is not HEAD");
        assertEquals(PackHost.Kind.MINECRAFT, PackHost.decide(text("PROXY TCP4 ")), "a proxy header goes on at once");
        // The tap's frame reader: whole once the length's bytes are there.
        ByteBuf hello = bytes(3, 0, 1);
        assertEquals(Boolean.FALSE, PackHost.whole(hello));
        hello.writeByte(2);
        assertEquals(Boolean.TRUE, PackHost.whole(hello));
        assertNull(PackHost.whole(bytes(0xFE)));
    }

    @Test
    void aProxysBackendAddressIsNoPlayersURL() {
        var player = new java.net.InetSocketAddress("203.0.113.5", 50000);
        var lan = new java.net.InetSocketAddress("192.168.1.20", 50000);
        assertEquals(false, PackHost.reachable("127.0.0.1", player), "Velocity's backend on loopback");
        assertEquals(false, PackHost.reachable("10.0.0.3", player));
        assertEquals(true, PackHost.reachable("10.0.0.3", lan), "a LAN player reaches a LAN address");
        assertEquals(true, PackHost.reachable("mc.example.org", player), "a name is taken as typed");
        assertEquals(true, PackHost.reachable("198.51.100.7", player));
    }

    @Test
    void onlyPackPathsAreOurs() {
        String sha = "0123456789abcdef0123456789abcdef01234567";
        assertEquals(sha, PackHost.packOf("/pack/" + sha + ".zip"));
        assertNull(PackHost.packOf("/pack/" + sha.toUpperCase() + ".zip"));
        assertNull(PackHost.packOf("/pack/../config/almighty/token"));
        assertNull(PackHost.packOf("/eu.pb4.polymer.autohost/main.zip"), "another mod's path is handed on");
        assertNull(PackHost.packOf("/pack/" + sha + ".zipx"));
    }

    @Test
    void theDocumentRoundTrips() {
        UUID ann = UUID.randomUUID();
        var packs = List.of(new Packs.Pack("quest", "0123456789abcdef0123456789abcdef01234567", Set.of(ann), true, "A sound"),
                new Packs.Pack("all", "fedcba9876543210fedcba9876543210fedcba98", Set.of(), false, null));
        assertEquals(packs, Packs.parse(Packs.text(packs)));
        assertNull(Packs.validate(""));
        assertEquals("name: Bad Name", Packs.validate("{\"packs\":[{\"name\":\"Bad Name\",\"sha1\":\"" + "0".repeat(40) + "\"}]}"));
    }

    @Test
    void filesMakeTheSamePackEveryTime() throws Exception {
        JsonObject files = new JsonObject();
        files.addProperty("pack.mcmeta", "{\"pack\":{\"pack_format\":34,\"description\":\"x\"}}");
        files.addProperty("assets/minecraft/lang/en_us.json", "{}");
        byte[] a = Packs.zip(files), b = Packs.zip(files);
        assertArrayEquals(a, b, "no timestamps, entries in name order");
        Packs.checkZip(a);
        JsonObject bad = new JsonObject();
        bad.addProperty("../x", "y");
        assertThrows(RpcException.class, () -> Packs.zip(bad));
        // A zip made elsewhere needs its own pack.mcmeta (files get the running version's: GmPacksGameTests).
        var out = new java.io.ByteArrayOutputStream();
        try (var z = new java.util.zip.ZipOutputStream(out)) {
            z.putNextEntry(new java.util.zip.ZipEntry("a.txt"));
            z.closeEntry();
        }
        assertThrows(RpcException.class, () -> Packs.checkZip(out.toByteArray()));
    }

    /** #745, seen on a 26.4.1 client: the whole handshake host went into the pack's address, and no download found it. */
    @Test
    void theHostIsTheOneConnectedTo() {
        assertEquals("play.example.org", host("play.example.org."));
        assertEquals("play.example.org", host("play.example.org\0FML3\0"));
        //? if >=26.4 {
        /*assertEquals("localhost", host("localhost?_o=127.0.0.1%3A25764"));
        assertEquals("node7.example.org", host("node7.example.org.?_o=play.example.org%3A25565"));
        *///?}
    }

    private static String host(String sent) {
        return PackHost.host(new net.minecraft.network.protocol.handshake.ClientIntentionPacket(1, sent, 25565,
                net.minecraft.network.protocol.handshake.ClientIntent.LOGIN));
    }
}
