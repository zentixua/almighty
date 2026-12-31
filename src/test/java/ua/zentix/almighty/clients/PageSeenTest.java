package ua.zentix.almighty.clients;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the answer says of a program's pages: each by its number, the first without one. */
final class PageSeenTest {
    private static JsonObject said(String json) {
        return PageSeen.read(JsonParser.parseString(json).getAsJsonObject());
    }

    @Test
    void eachPageIsToldOf() {
        JsonObject all = PageSeen.with(null, said("{'page':2,'state':'hidden','place':'hidden'}"));
        assertTrue(PageSeen.hidden(all));
        all = PageSeen.with(all, said("{'state':'seen','place':'hud'}"));
        assertFalse(PageSeen.hidden(all), "one of them is seen");
        assertNull(PageSeen.wrong(all));
        all = PageSeen.with(all, said("{'page':2,'state':'empty','place':'hud','body':[10,0],'size':[800,600]}"));
        assertEquals("page 2: nothing of its page can be seen (hud): body 10x0 in a page of 800x600", PageSeen.wrong(all));
        all = PageSeen.with(all, said("{'page':2,'state':'seen','place':'hud'}"));
        all = PageSeen.with(all, said("{'page':1,'pictures':[{'picture':'a.png','reason':'none'}]}"));
        assertEquals("page 1: no picture a.png: none", PageSeen.wrong(all));
        assertFalse(said("{'page':99,'state':'seen','place':'hud'}").has("page"), "a client is not believed");
    }
}
