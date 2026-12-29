package ua.zentix.almighty.feed;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.policy.Confirmations;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a receipt's hover says ran is short whatever the request held. That it can be sent: GameTest
 * {@code GmStatusGameTests.aLongRequestsReceiptCanBeSent} (the packet codec needs the game's registries).
 */
class ReceiptSenderTest {
    private static List<Receipts.Call> calls(int n, String command) {
        List<Receipts.Call> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            JsonObject p = new JsonObject();
            p.addProperty("commands", command);
            out.add(new Receipts.Call("command", p, 0, List.of()));
        }
        return out;
    }

    @Test
    void aShortRequestIsShownWhole() {
        assertEquals("/time set day\n/time set day", ReceiptSender.exact(calls(2, "time set day"), "en_us"));
        assertEquals(8, ReceiptSender.exact(calls(8, "time set day"), "en_us").lines().count());
    }

    @Test
    void aLongOneShowsItsFirstCallsAndCountsTheRest() {
        String en = ReceiptSender.exact(calls(1000, "time set day"), "en_us");
        assertEquals(9, en.lines().count());
        assertTrue(en.endsWith("\n… and 992 more actions"), en);
        assertTrue(ReceiptSender.exact(calls(9, "time set day"), "en_us").endsWith("\n… and 1 more action"));
        assertTrue(ReceiptSender.exact(calls(1000, "time set day"), "ru_ru").endsWith("\n… и ещё 992 действия"));
        String wide = ReceiptSender.exact(calls(1000, "say " + "я".repeat(5000)), "ru_ru");
        assertTrue(wide.length() < Confirmations.MAX_SHOWN + 50 && wide.endsWith("… и ещё 999 действий"), "bounded by length too: " + wide.length());
    }
}
