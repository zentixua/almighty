package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Principle 4 (G18): every refusal says who can allow it in one wording, whoever raises it (a call's 403, a bot's
 * refused act, a quota): {@link OwnerAsks#whoCanAllow} and {@link OwnerAsks#plain}.
 */
class WhoCanAllowTest {
    @Test
    void namesOneWay() {
        assertEquals("The server owner", OwnerAsks.whoCanAllow(List.of()));
        assertEquals("The server owner", OwnerAsks.whoCanAllow(Arrays.asList((String) null)), "an owner never seen is not named");
        assertEquals("Ann", OwnerAsks.whoCanAllow(Arrays.asList("Ann", null)));
        assertEquals("Ann, Bob or Cy", OwnerAsks.whoCanAllow(List.of("Ann", "Bob", "Cy")));
    }

    @Test
    void plainLine() {
        assertEquals("Not here. Ann or Bob can allow it.", OwnerAsks.plain("Not here", List.of("Ann", "Bob")));
        assertEquals("Not here. The server owner can allow it.", OwnerAsks.plain(" Not here. ", List.of()));
        assertEquals("Refused. The server owner can allow it.", OwnerAsks.plain(null, List.of()));
    }
}
