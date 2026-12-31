package ua.zentix.almighty.act;

import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.RpcException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Macro parameters: integers remain integers, otherwise {@code $(n)} substitutes "5.0".
 * Cyrillic string data checks that macro conversion preserves Unicode.
 */
class CommandRunnerTest {
    @Test
    void jsonArgsKeepIntegers() throws Exception {
        CompoundTag tag = CommandRunner.macroArgs(JsonParser.parseString("{\"n\":5,\"big\":10000000000,\"d\":1.5,\"s\":\"камень\",\"b\":true,\"l\":[1,2]}"));
        assertEquals(Tag.TAG_INT, tag.get("n").getId());
        //? if >=26.1 {
        /*assertEquals("5", tag.get("n").toString());
        *///?} else {
        assertEquals("5", tag.get("n").getAsString());
        //?}
        assertEquals(Tag.TAG_LONG, tag.get("big").getId());
        assertEquals(Tag.TAG_DOUBLE, tag.get("d").getId());
        assertEquals("камень", ua.zentix.almighty.platform.Mc.string(tag, "s"));
        assertEquals(Tag.TAG_BYTE, tag.get("b").getId());
        assertEquals(Tag.TAG_LIST, tag.get("l").getId());
    }

    /** What a check reads of a macro line is what vanilla would run: no "5.0", "true" or "1.0E-7" in it. */
    @Test
    void valuesReadAsVanillaWritesThem() {
        var args = JsonParser.parseString("{\"n\":5.0,\"b\":true,\"small\":0.0000001,\"d\":1.5,\"big\":1e18,\"s\":\"a $b\",\"o\":{\"x\":1}}").getAsJsonObject();
        assertEquals("give @s stone 5 1b .0000001 1.5 1000000000000000000 a $b {x:1} $(none)",
                ua.zentix.almighty.policy.DenyList.expand("give @s stone $(n) $(b)b $(small) $(d) $(big) $(s) $(o) $(none)", args));
    }

    @Test
    void errors() {
        assertThrows(RpcException.class, () -> CommandRunner.macroArgs(new JsonPrimitive("{x: 3}")));
        assertThrows(RpcException.class, () -> CommandRunner.macroArgs(JsonParser.parseString("[1]")));
        assertThrows(RpcException.class, () -> CommandRunner.macroArgs(JsonParser.parseString("{\"l\":[1,\"a\"]}")));
    }
}
