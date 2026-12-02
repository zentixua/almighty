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
        // A handshake of 71 bytes starts 'G' then packet id 0: never GET; held until its frame is whole.
        ByteBuf hello = bytes(71, 0);
        assertEquals(PackHost.Kind.MORE, PackHost.decide(hello));
        hello.writeZero(71);
        assertEquals(PackHost.Kind.MINECRAFT, PackHost.decide(hello));
        assertEquals(PackHost.Kind.MORE, PackHost.decide(bytes(72, 0, 1, 2)), "'H' then id 0 is not HEAD: a frame, held until whole");
        assertEquals(PackHost.Kind.MINECRAFT, PackHost.decide(bytes(0x10, 0x00, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15)));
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
        JsonObject noMeta = new JsonObject();
        noMeta.addProperty("a.txt", "x");
        assertThrows(RpcException.class, () -> Packs.checkZip(Packs.zip(noMeta)));
    }
}
