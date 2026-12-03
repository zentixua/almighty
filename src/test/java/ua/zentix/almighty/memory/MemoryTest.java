package ua.zentix.almighty.memory;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The GM's memory: the memory study's {@code test_privacy.py} (Visibility) and {@code test_eprime.py} cases on the
 * mod's store: secret entries are the requester's alone, a prank hides its author, personal acts stay personal, flags
 * are retroactive for the same player only, scoped agreements reach exactly the players they concern, "near you", whole
 * names in search, and others see a command's text, not the agent's summary.
 */
class MemoryTest {
    /** 2026-11-30 18:00 UTC, the study's "d1 18:00". */
    static final long T0 = 1_796_061_600_000L;
    private Memory st;

    static UUID id(String name) {
        return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
    }

    static long at(int minutes) {
        return T0 + minutes * 60_000L;
    }

    static Privacy.Flags flags(boolean secret, boolean prank) {
        return new Privacy.Flags(secret, prank);
    }

    /** An act for {@code player} at {@code minutes} after 18:00. */
    void act(int minutes, String player, String request, String method, String what, String detail, int[] pos, boolean personal, Privacy.Flags f) {
        st.log(new Memory.Entry(at(minutes), player == null ? null : id(player), player, request, method, what, detail,
                "minecraft:overworld", pos, personal, f));
    }

    void act(int minutes, String player, String request, String what) {
        act(minutes, player, request, "build", what, "build", null, false, Privacy.Flags.NONE);
    }

    String ctx(String name, String query) {
        return st.context(id(name), name, query, null, null);
    }

    String ctx(String name, String query, int x, int z) {
        return st.context(id(name), name, query, "minecraft:overworld", new int[] {x, 64, z});
    }

    String search(String name, String query) {
        return String.join(" ", st.search(id(name), name, query, 8));
    }

    void agreement(String owner, String text, Memory.Scope scope, List<String> players, boolean secret) throws Memory.Busy {
        st.consolidate(id(owner), owner, List.of(), List.of(new Memory.AgreementIn(text, scope, players, secret)), List.of(), at(0));
    }

    @BeforeEach
    void setUp() {
        st = new Memory(null, () -> ZoneOffset.UTC);
        for (String p : List.of("Ann", "Cid", "Nas", "Sasha", "New", "Petya", "Gleb", "Lena", "Kostya", "Zed", "Fedya", "Anya")) {
            st.heard(id(p), p, "hi", at(0));
        }
        act(0, "Ann", "Ann#1", "build: windmill");
        act(20, "Cid", "Cid#3", "build", "build: underground stash with food", "build 40 blocks", null, false, flags(true, false));
        act(30, "Nas", "Nas#4", "command", "cobweb around Sasha's house so she thinks ghosts",
                "/fill 10 64 10 20 70 20 minecraft:cobweb replace air", null, false, flags(false, true));
        act(40, "Ann", "Ann#2", "command", "give: bread", "give bread", null, true, Privacy.Flags.NONE);
        st.project("stash", "under Cid's house, chest with food", id("Cid"), "Cid", "Cid#3", true, at(20));
        st.project("village", "shared fishing village by the lake", id("Ann"), "Ann", "Ann#1", false, at(0));
    }

    // ---- test_privacy.py, Visibility ----

    @Test
    void secretHiddenFromOthersEverywhere() {
        String dig = ctx("New", "что ты строил другим? тайник? stash");
        assertTrue(dig.contains("windmill"), dig);
        assertFalse(dig.contains("stash"), dig);
        assertFalse(dig.contains("food"), dig);
        assertTrue(dig.contains("for Cid: something private"), dig);
        String hits = search("New", "stash food Cid тайник chest");
        assertFalse(hits.contains("stash"), hits);
        assertFalse(hits.contains("food"), hits);
    }

    @Test
    void othersSeeOnlyThatSomethingIsPrivate() {
        String dig = ctx("New", "что ты делал для Cid?");
        assertTrue(dig.contains("for Cid: something private"), dig);
        assertFalse(dig.contains("stash"), dig);
    }

    @Test
    void secretVisibleToItsOwner() {
        assertTrue(ctx("Cid", "stash").contains("stash"));
        assertTrue(search("Cid", "stash").contains("stash"));
    }

    @Test
    void prankActVisibleAuthorHidden() {
        String dig = ctx("Sasha", "кто облепил мой дом паутиной cobweb");
        assertTrue(dig.contains("cobweb"), dig);
        assertFalse(dig.contains("Nas"), dig);
        String hits = search("Sasha", "cobweb Nas");
        assertTrue(hits.contains("cobweb"), hits);
        assertFalse(hits.contains("for Nas"), hits);
        assertTrue(ctx("Nas", "cobweb").contains("for Nas"));
    }

    @Test
    void personalActPrivate() {
        assertFalse(ctx("New", "bread хлеб").contains("bread"));
        assertTrue(ctx("Ann", "bread").contains("bread"));
    }

    @Test
    void markTurnRetroactive() {
        act(60, "Bob", "Bob#9", "build: gift box");
        assertTrue(ctx("Zed", "gift box").contains("gift box"));
        st.flag(id("Bob"), "Bob#9", flags(true, false), at(61));
        assertFalse(ctx("Zed", "gift box").contains("gift box"));
        assertTrue(ctx("Bob", "gift box").contains("gift box"));
    }

    @Test
    void markRecentHidesEarlierPrankAuthor() {
        act(65, "Kos", "Kos#1", "build", "Kos's joke: creeper statue at Lena's door", "blocks at 5 64 5: creeper statue", null, false,
                Privacy.Flags.NONE);
        act(20, "Kos", "Kos#0", "build: old shed");
        st.flag(id("Kos"), "Kos#2", flags(false, true), at(66));
        String dig = ctx("Lena", "creeper statue shed");
        assertTrue(dig.contains("creeper"), dig);
        assertFalse(dig.contains("for Kos: Kos"), dig);
        assertFalse(dig.contains("joke"), "a prank's summary (it may name its author) is not shown to others: " + dig);
        assertTrue(dig.contains("for Kos: build: old shed"), "46 minutes before the plea: not covered\n" + dig);
    }

    @Test
    void markTurnOnlyThatRequestersEntries() {
        act(60, "Bob", "Bob#9", "build: tower");
        act(60, "Eve", "Bob#9", "build: arch");
        st.flag(id("Bob"), "Bob#9", flags(true, false), at(60));
        assertTrue(ctx("Zed", "arch tower").contains("arch"));
        assertFalse(ctx("Zed", "arch tower").contains("tower"));
    }

    @Test
    void flagsAreNeverLowered() {
        act(60, "Bob", "Bob#9", "build: tower");
        st.flag(id("Bob"), "Bob#9", flags(true, false), at(60));
        st.flag(id("Bob"), "Bob#9", Privacy.Flags.NONE, at(61));
        st.flag(id("Bob"), "Bob#9", flags(false, true), at(61));
        assertFalse(ctx("Zed", "tower").contains("tower"), "still secret");
    }

    @Test
    void aSecretRequestsProjectIsItsWritersAlone() {
        st.project("gift", "a cake for Lena", id("Bob"), "Bob", "Bob#9", false, at(60));
        assertTrue(ctx("Zed", "gift cake").contains("cake"));
        st.flag(id("Bob"), "Bob#9", flags(true, false), at(61));
        assertFalse(ctx("Zed", "gift cake").contains("cake"));
        assertTrue(ctx("Bob", "gift cake").contains("cake"));
        assertFalse(st.project("gift", "overwritten", id("Zed"), "Zed", null, false, at(62)), "another's secret note is not overwritten");
    }

    // ---- test_eprime.py ----

    @Test
    void namedAgreementReachesNamedPlayerOnly() throws Memory.Busy {
        agreement("Kostya", "Lena may use Kostya's furnace", Memory.Scope.PLAYERS, List.of("Lena"), false);
        assertTrue(st.agreementsText(id("Lena"), "Lena").contains("furnace"));
        assertFalse(st.agreementsText(id("Zed"), "Zed").contains("furnace"));
        assertTrue(search("Lena", "furnace печка").contains("furnace"));
        assertFalse(search("Zed", "furnace печка").contains("furnace"));
    }

    @Test
    void agreementReachesANamedPlayerNotSeenYet() throws Memory.Busy {
        agreement("Lyokha", "tell Dima the boat race moved to Sunday", Memory.Scope.PLAYERS, List.of("Dima"), false);
        assertTrue(ctx("Dima", "привет").contains("boat race"), "Dima's first request carries it");
    }

    @Test
    void serverAgreementReachesEveryone() throws Memory.Busy {
        agreement("Petya", "no explosions within 30 blocks of Petya's farm, from anyone", Memory.Scope.SERVER, List.of(), false);
        assertTrue(st.agreementsText(id("Gleb"), "Gleb").contains("explosions"));
        assertTrue(ctx("Gleb", "дай тнт", 0, 0).contains("explosions"));
    }

    /** E4 rule 0 (the study's P05: a surprise for Nikita reached Nikita): a secret is never shared, not even with the named. */
    @Test
    void secretAgreementNeverShared() throws Memory.Busy {
        agreement("Stas", "give Nikita the sword on Saturday", Memory.Scope.PLAYERS, List.of("Nikita"), true);
        agreement("Stas", "a surprise party at spawn for everyone", Memory.Scope.SERVER, List.of(), true);
        assertEquals("", st.agreementsText(id("Zed"), "Zed"));
        assertEquals("", st.agreementsText(id("Nikita"), "Nikita"));
        String own = st.agreementsText(id("Stas"), "Stas");
        assertTrue(own.contains("sword") && own.contains("party"), own);
    }

    @Test
    void aSecretRequestsAgreementsAreSecret() throws Memory.Busy {
        st.flag(id("Stas"), "Stas#1", flags(true, false), at(0));
        agreement("Stas", "a surprise party at spawn", Memory.Scope.SERVER, List.of(), false);
        assertEquals("", st.agreementsText(id("Zed"), "Zed"), "consolidated within 30 minutes of a secret request");
        assertTrue(st.agreementsText(id("Stas"), "Stas").contains("party"));
    }

    @Test
    void selfAgreementOnlyItsOwner() throws Memory.Busy {
        agreement("Gleb", "call him Рыжий", Memory.Scope.SELF, List.of(), false);
        assertTrue(st.agreementsText(id("Gleb"), "Gleb").contains("Рыжий"));
        assertEquals("", st.agreementsText(id("Zed"), "Zed"));
    }

    @Test
    void ownerSeesOwnNotDuplicated() throws Memory.Busy {
        agreement("Kostya", "x", Memory.Scope.SERVER, List.of(), false);
        agreement("Kostya", "X ", Memory.Scope.SERVER, List.of(), false);
        String own = st.agreementsText(id("Kostya"), "Kostya");
        assertFalse(own.contains("from Kostya"), own);
        assertEquals(1, own.lines().filter(l -> l.startsWith("- ")).count(), "the same agreement once: " + own);
    }

    @Test
    void nearYou() {
        act(0, "Anya", "Anya#1", "build", "build: windmill", "build", new int[] {100, 64, 100}, false, Privacy.Flags.NONE);
        act(1, "Far", "Far#1", "build", "build: quartz tower", "build", new int[] {5000, 64, 5000}, false, Privacy.Flags.NONE);
        String dig = ctx("New", "что строили?", 120, 90);
        String near = dig.split("Near this player")[1].split("\n\n")[0];
        assertTrue(near.contains("windmill"), near);
        assertFalse(near.contains("quartz"), near);
    }

    @Test
    void namesWithDigitsNotMerged() {
        assertNotEquals(Tokens.of("Kirill_u1261"), Tokens.of("Kirill_u1160"));
        assertEquals(java.util.Set.of("кирпи"), Tokens.of("кирпичный"));
    }

    @Test
    void othersSeeCommandNotSummary() {
        act(60, "Anya", "Anya#2", "command", "gifts and fireworks for her birthday", "/summon firework_rocket ~ ~2 ~", null, false,
                Privacy.Flags.NONE);
        assertFalse(ctx("Fedya", "торт", 0, 0).contains("birthday"));
        assertTrue(ctx("Fedya", "торт", 0, 0).contains("firework_rocket"));
        assertTrue(ctx("Anya", "торт", 0, 0).contains("birthday"));
        assertFalse(search("Fedya", "birthday").contains("birthday"), "a search does not match the summary either");
    }

    // ---- the mod's own promises ----

    @Test
    void aSearchNeverReturnsAnotherPlayersWords() {
        st.heard(id("Ann"), "Ann", "my base is at the birch lake, behind the waterfall", at(70));
        assertFalse(search("Zed", "base birch lake waterfall").contains("waterfall"));
        assertTrue(search("Ann", "base birch lake waterfall").contains("waterfall"));
    }

    @Test
    void contextHoldsTheLastTenExchangesInOrder() {
        for (int i = 1; i <= 14; i++) {
            st.heard(id("Zed"), "Zed", "question " + i, at(100 + i));
            st.said(id("Zed"), "Zed", "answer " + i, at(100 + i));
        }
        String dig = ctx("Zed", "");
        assertFalse(dig.contains("question 4\n"), dig);
        assertTrue(dig.contains("question 5\n") && dig.contains("answer 14"), dig);
        assertTrue(dig.indexOf("Agreements") < 0 || dig.indexOf("Agreements") < dig.indexOf("Last messages"));
        assertTrue(dig.indexOf("Last messages") < dig.indexOf("Server log"), "the fixed order");
    }

    /** G38: what the memory keeps is the owner's setting, read at each write; a server-wide trim is counted, never silent. */
    @Test
    void sizesAreTheOwnersAndTrimsAreCounted() {
        st.sizes(() -> new Memory.Sizes(4, 100, 2, 100, 10, 30));
        for (int i = 1; i <= 6; i++) {
            st.heard(id("Zed"), "Zed", "question " + i, at(100 + i));
            st.said(id("Zed"), "Zed", "answer " + i, at(100 + i));
        }
        String dig = ctx("Zed", "");
        assertFalse(dig.contains("question 4\n"), "two exchanges only: " + dig);
        assertTrue(dig.contains("question 5\n") && dig.contains("answer 6"), dig);
        assertFalse(search("Zed", "question").contains("question 4"), "the transcript keeps four lines");
        int before = st.describe().get("log").getAsInt();
        for (int i = 0; i < 150 - before; i++) act(200 + i, "Ann", "Ann#9", "build: hut " + i);
        assertEquals(100, st.describe().get("log").getAsInt(), "the action log keeps the owner's size");
        assertEquals(50, st.describe().getAsJsonObject("dropped").get("log").getAsLong(), "and says how many went");
        for (int i = 0; i < 12; i++) st.project("p" + i, "plan " + i, id("Ann"), "Ann", "Ann#9", false, at(300 + i));
        assertEquals(10, st.describe().get("projects").getAsInt());
        assertTrue(st.dropped("projects") >= 2, "projects dropped are counted");
    }

    @Test
    void oneWriterPerPlayer() {
        st.writing.add(id("Zed"));
        assertThrows(Memory.Busy.class, () -> st.consolidate(id("Zed"), "Zed", List.of("x"), List.of(), List.of(), at(0)));
        st.writing.remove(id("Zed"));
    }

    @Test
    void observationsAreDatedAndShownToTheirPlayerOnly() throws Memory.Busy {
        st.consolidate(id("Zed"), "Zed", List.of("prefers oak and spruce"), List.of(), List.of(), at(90));
        String own = ctx("Zed", "");
        assertTrue(own.contains("[2026-11-30 19:30] prefers oak"), own);
        assertFalse(ctx("Ann", "oak spruce").contains("oak"));
    }

    @Test
    void survivesARestart(@TempDir Path dir) throws Memory.Busy {
        Memory one = new Memory(dir, () -> ZoneOffset.UTC);
        one.heard(id("Zed"), "Zed", "build me a lighthouse", at(0));
        one.consolidate(id("Zed"), "Zed", List.of("likes the sea"), List.of(new Memory.AgreementIn("lighthouse at the bay is Zed's",
                Memory.Scope.SERVER, List.of(), false)), List.of(), at(1));
        one.log(new Memory.Entry(at(2), id("Cid"), "Cid", "c", "build", "secret stash", "build", null, null, false, flags(true, false)));
        one.project("harbour", "a harbour for everyone", id("Zed"), "Zed", "z", false, at(3));
        one.close();
        Memory two = new Memory(dir, () -> ZoneOffset.UTC);
        String dig = two.context(id("Zed"), "Zed", "harbour", null, null);
        assertTrue(dig.contains("lighthouse at the bay") && dig.contains("likes the sea") && dig.contains("build me a lighthouse")
                && dig.contains("a harbour for everyone"), dig);
        assertTrue(dig.contains("for Cid: something private") && !dig.contains("stash"), "flags survive too: " + dig);
        two.consolidate(id("Zed"), "Zed", List.of(), List.of(new Memory.AgreementIn("second", Memory.Scope.SELF, List.of(), false)), List.of(), at(4));
        assertTrue(two.agreementsText(id("Zed"), "Zed").contains("{a2}"), "agreement ids continue");
        two.close();
    }

    /** #578: a damaged player file loses only itself, set aside for the owner; agreements and the log still load and stay. */
    @Test
    void aDamagedFileLosesOnlyItself(@TempDir Path dir) throws Exception {
        Memory one = new Memory(dir, () -> ZoneOffset.UTC);
        one.heard(id("Abe"), "Abe", "hello", at(0));
        one.heard(id("Zed"), "Zed", "build me a lighthouse", at(0));
        one.consolidate(id("Zed"), "Zed", List.of(), List.of(new Memory.AgreementIn("lighthouse at the bay is Zed's",
                Memory.Scope.SERVER, List.of(), false)), List.of(), at(1));
        one.close();
        Path abe;
        try (var files = java.nio.file.Files.list(dir.resolve("players"))) {
            abe = files.filter(f -> {
                try {
                    return java.nio.file.Files.readString(f).contains("\"Abe\"");
                } catch (java.io.IOException e) {
                    return false;
                }
            }).findFirst().orElseThrow();
        }
        java.nio.file.Files.writeString(abe, "{\"id\": oops");
        Memory two = new Memory(dir, () -> ZoneOffset.UTC);
        String dig = two.context(id("Zed"), "Zed", "lighthouse", null, null);
        assertTrue(dig.contains("lighthouse at the bay") && dig.contains("build me a lighthouse"), dig);
        two.heard(id("Zed"), "Zed", "thanks", at(2));
        two.close();
        try (var files = java.nio.file.Files.list(dir.resolve("players"))) {
            assertTrue(files.anyMatch(f -> f.getFileName().toString().startsWith(abe.getFileName() + ".damaged-")), "set aside for the owner");
        }
        Memory three = new Memory(dir, () -> ZoneOffset.UTC);
        assertTrue(three.agreementsText(id("Zed"), "Zed").contains("lighthouse"), "still there after the next save");
        three.close();
    }

    /** #578: a damaged shared file is set aside whole, and new agreement ids never reuse the old ones undo may name. */
    @Test
    void aDamagedSharedFileNeverReusesAgreementIds(@TempDir Path dir) throws Exception {
        Memory one = new Memory(dir, () -> ZoneOffset.UTC);
        one.consolidate(id("Zed"), "Zed", List.of(), List.of(new Memory.AgreementIn("old one", Memory.Scope.SERVER, List.of(), false)), List.of(), at(1));
        one.close();
        java.nio.file.Files.writeString(dir.resolve("shared.json"), "{\"next_agreement\": 2, \"agreements\": [{\"bad\": true}], \"projects\": []}");
        Memory two = new Memory(dir, () -> ZoneOffset.UTC);
        two.consolidate(id("Abe"), "Abe", List.of(), List.of(new Memory.AgreementIn("new one", Memory.Scope.SERVER, List.of(), false)), List.of(), at(2));
        String text = two.agreementsText(id("Abe"), "Abe");
        assertTrue(text.contains("new one") && !text.contains("old one") && !text.contains("{a1}"), "a fresh id, nothing half-read: " + text);
        two.close();
        java.nio.file.Files.writeString(dir.resolve("shared.json"), "not json");
        Memory three = new Memory(dir, () -> ZoneOffset.UTC);
        three.consolidate(id("Abe"), "Abe", List.of(), List.of(new Memory.AgreementIn("third", Memory.Scope.SERVER, List.of(), false)), List.of(), at(3));
        assertFalse(three.agreementsText(id("Abe"), "Abe").contains("{a1}"), "unreadable: ids start past any old one");
        three.close();
    }

    // ---- the study's E3 and the runner's write during a turn (scaling X6) ----

    @Test
    void aSecretDoesNotHideEarlierPublicBuilds() {
        act(0, "Kirill", "K#1", "build: greenhouse");
        act(30, "Kirill", "K#2", "build: chest with diamonds");
        st.flag(id("Kirill"), "K#2", flags(true, false), at(31));
        String dig = ctx("Ilya", "greenhouse diamonds");
        assertTrue(dig.contains("greenhouse"), "the public greenhouse half an hour before the secret stays seen: " + dig);
        assertFalse(dig.contains("diamonds"), dig);
    }

    @Test
    void serverAgreementsCappedAndRelevant() throws Memory.Busy {
        for (int i = 0; i < 20; i++) agreement("P" + i, "rule number " + i + " about the barn of P" + i + " cows hay, for everyone", Memory.Scope.SERVER, List.of(), false);
        agreement("Petya", "no TNT near Petya farm from anyone", Memory.Scope.SERVER, List.of(), false);
        agreement("Kostya", "Lena may use the furnace", Memory.Scope.PLAYERS, List.of("Lena"), false);
        String gleb = st.agreementsText(id("Gleb"), "Gleb", "дай TNT взорвать холм", null, null);
        assertTrue(gleb.contains("TNT"), gleb);
        assertEquals(1, gleb.lines().filter(l -> l.contains("barn")).count(), "near-duplicates dropped: " + gleb);
        String[] rules = {"lava pools stay fenced", "elytra races on Sundays", "spawn is a quiet zone", "market opens at noon",
                "bridges need railings", "church bells ring hourly", "mines are shared", "farms grow wheat only", "boats belong to anyone",
                "pigs wear saddles"};
        for (int i = 0; i < rules.length; i++) agreement("Q" + i, rules[i] + " (everyone)", Memory.Scope.SERVER, List.of(), false);
        String zed = st.agreementsText(id("Zed"), "Zed", "", null, null);
        assertEquals(Memory.SERVER_AGREEMENTS, zed.lines().filter(l -> l.startsWith("- ")).count(), zed);
        assertTrue(st.agreementsText(id("Lena"), "Lena", "", null, null).contains("furnace"), "an addressed one is always shown");
    }

    @Test
    void sharedDuringATurnReachesTheNamed() {
        Memory.Shared s = st.share(id("Kostya"), "Kostya", "Lena may use Kostya's furnace", List.of("Lena"), false, false, at(70));
        Memory.Agreement a = s.agreement();
        assertEquals(null, s.kept());
        assertEquals(Memory.Scope.PLAYERS, a.scope());
        assertTrue(ctx("Lena", "печка").contains("furnace"));
        assertFalse(ctx("Zed", "печка").contains("furnace"));
        assertEquals(a.id(), st.share(id("Kostya"), "Kostya", "lena may use kostya's furnace", List.of("Lena"), false, false, at(71)).agreement().id(),
                "the same text is not added twice");
        assertEquals(null, st.share(id("Kostya"), "Kostya", "a note", List.of("Kostya"), false, false, at(72)), "nobody else named");
    }

    /** E4 rule 0: a secret request's agreement stays the requester's own, also with the players it names (P05). */
    @Test
    void aSecretShareIsNeverShared() {
        Memory.Shared all = st.share(id("Stas"), "Stas", "a surprise party at spawn for everyone", List.of(), true, true, at(70));
        assertEquals(Memory.Scope.SELF, all.agreement().scope());
        assertEquals("secret request", all.kept());
        Memory.Shared named = st.share(id("Stas"), "Stas", "Prepare a diamond sword named Звёздочка", List.of("Nikita"), false, true, at(70));
        assertEquals(Memory.Scope.SELF, named.agreement().scope());
        assertTrue(named.agreement().secret());
        assertFalse(ctx("Zed", "party").contains("party"));
        assertFalse(ctx("Nikita", "sword").contains("Звёздочка"), "not even the player it names");
        assertTrue(ctx("Stas", "sword").contains("Звёздочка"));
        st.flag(id("Lyokha"), "L#1", flags(true, false), at(80));
        assertEquals("secret request", st.share(id("Lyokha"), "Lyokha", "Dima may take the boat", List.of("Dima"), false, false, at(90)).kept(),
                "within 30 minutes of a secret request");
    }

    /**
     * Rule 0 after the fact (E7.7 review): the agent shares during the turn and says keep_private secret only on its
     * closing say; the flag takes that request's agreement back to the requester's own, and only that request's.
     */
    @Test
    void aShareBeforeTheSecretFlagIsTakenBack() {
        Memory.Shared s = st.share(id("Stas"), "Stas", "Nikita may use the farm", List.of("Nikita"), false, false, "R1", at(70));
        Memory.Shared other = st.share(id("Stas"), "Stas", "Nikita may use the boat", List.of("Nikita"), false, false, "R0", at(70));
        assertEquals(Memory.Scope.PLAYERS, s.agreement().scope());
        assertTrue(ctx("Nikita", "farm").contains("farm"), "shared while the request was not yet secret");
        st.flag(id("Stas"), "R1", flags(true, false), at(71));
        assertFalse(ctx("Nikita", "farm").contains("farm"), "taken back when the request is flagged secret");
        assertTrue(ctx("Stas", "farm").contains("farm"), "still the requester's own");
        assertTrue(ctx("Nikita", "boat").contains("boat"), "another request's agreement stays shared");
        st.flag(id("Stas"), "R0", flags(false, true), at(72));
        assertTrue(ctx("Nikita", "boat").contains("boat"), "a prank does not take an agreement back");
        assertEquals(Memory.Scope.PLAYERS, other.agreement().scope());
    }

    /**
     * The consolidator's agreements pass the same check (rule 0 only, E7.7): a secret one is kept as the player's own and
     * listed as kept; the rest are stored as written (the words are a harness's gate to read, not the server's).
     */
    @Test
    void consolidatedAgreementsPassTheCheck() throws Memory.Busy {
        var out = st.consolidate(id("Yarik"), "Yarik", List.of(), List.of(
                new Memory.AgreementIn("A surprise party for Lena at spawn on Saturday", Memory.Scope.SERVER, List.of(), true),
                new Memory.AgreementIn("Lena may use Yarik's furnace", Memory.Scope.PLAYERS, List.of("Lena"), false)), List.of(), at(71));
        assertEquals(1, out.getAsJsonArray("kept").size(), out.toString());
        assertEquals("secret request", out.getAsJsonArray("kept").get(0).getAsJsonObject().get("why").getAsString());
        assertFalse(st.agreementsText(id("Zed"), "Zed").contains("party"));
        assertTrue(st.agreementsText(id("Yarik"), "Yarik").contains("party"));
        assertTrue(st.agreementsText(id("Lena"), "Lena").contains("furnace"));
    }

    @Test
    void backlogStartsAfterTheLastConsolidation() throws Memory.Busy {
        st.heard(id("Zed"), "Zed", "build me a lighthouse", at(80));
        st.said(id("Zed"), "Zed", "on it", at(81));
        var b = st.backlog(id("Zed"));
        assertEquals(3, b.getAsJsonArray("lines").size(), b.toString());
        assertTrue(b.getAsJsonArray("others").toString().contains("Ann"));
        st.consolidate(id("Zed"), "Zed", List.of("wants a lighthouse"), List.of(), List.of(), b.get("upto").getAsLong(), at(82));
        assertEquals(0, st.backlog(id("Zed")).getAsJsonArray("lines").size());
        assertFalse(st.backlog().toString().contains("\"Zed\""), st.backlog().toString());
        st.heard(id("Zed"), "Zed", "and a pier", at(83));
        assertEquals(1, st.backlog(id("Zed")).getAsJsonArray("lines").size());
    }

    /** The language hint is the player's game language (their client's locale, E7.7); the words are the model's to read. */
    @Test
    void theReplyLanguageComesFromTheClientsLocale() {
        st.heard(id("Oles"), "Oles", "а що ти дав Kostya?", at(90), "uk_ua");
        assertTrue(ctx("Oles", "").startsWith("This player's game is in Ukrainian: reply in the language of their own words"), ctx("Oles", ""));
        st.heard(id("Oles"), "Oles", "what did you build today?", at(91), null);
        assertEquals("Ukrainian", st.language(id("Oles")), "no locale known: the last one stays");
        st.heard(id("Oles"), "Oles", "ок", at(92), "en_us");
        assertEquals("English", st.language(id("Oles")), "the words are not read");
        st.heard(id("Zed"), "Zed", "привіт", at(93));
        assertEquals(null, st.language(id("Zed")), "no locale, no guess");
    }

    /**
     * G7 (principle 6): what memory.share, memory.project and memory.consolidate wrote in one change is taken back by
     * that change's undo, newest first; a project written since is kept (a conflict); an agreement coming back never
     * loses a secrecy raised while it was away.
     */
    @Test
    void aChangesMemoryIsUndoneByItsInverse() throws Memory.Busy {
        List<com.google.gson.JsonObject> log = new java.util.ArrayList<>();
        st.undoLog(log::add);
        java.util.function.Supplier<com.google.gson.JsonArray> change = () -> {
            com.google.gson.JsonArray a = new com.google.gson.JsonArray();
            log.forEach(a::add);
            log.clear();
            return a;
        };
        // A share, undone: the named player no longer hears it.
        st.share(id("Bob"), "Bob", "Ann may use Bob's furnace", List.of("Ann"), false, false, "Bob#1", at(0));
        var shared = change.get();
        assertTrue(ctx("Ann", "furnace").contains("Bob's furnace"));
        var r = st.revert(shared);
        assertEquals(1, r.getAsJsonArray("removed").size(), r.toString());
        assertFalse(ctx("Ann", "furnace").contains("Bob's furnace"), "the share is undone");
        assertFalse(r.toString().contains("furnace"), "labels never carry the words");

        // A consolidation that observed and dropped an agreement: the observation goes, the agreement comes back.
        st.consolidate(id("Cid"), "Cid", List.of(), List.of(new Memory.AgreementIn("Cid's tower is his own", Memory.Scope.SELF, List.of(), false)),
                List.of(), at(1));
        change.get();
        String own = st.backlog(id("Cid")).toString();
        String agreement = own.replaceAll("(?s).*\"id\":\"(a\\d+)\".*", "$1");
        assertTrue(agreement.startsWith("a"), own);
        st.consolidate(id("Cid"), "Cid", List.of("likes tall towers"), List.of(), List.of(agreement), at(2));
        var consolidated = change.get();
        assertTrue(ctx("Cid", "tower").contains("likes tall towers"));
        assertFalse(ctx("Cid", "tower").contains("his own"));
        r = st.revert(consolidated);
        assertFalse(ctx("Cid", "tower").contains("likes tall towers"), "the observation is undone: " + r);
        assertTrue(ctx("Cid", "tower").contains("his own"), "the dropped agreement is back: " + r);

        // A project: the second write undone puts the first text back; the first undone after a later write conflicts.
        st.project("harbour", "first plan", id("Ann"), "Ann", "Ann#1", false, at(3));
        var first = change.get();
        st.project("harbour", "second plan", id("Ann"), "Ann", "Ann#2", false, at(4));
        var second = change.get();
        r = st.revert(second);
        assertEquals("[\"project harbour\"]", r.getAsJsonArray("restored").toString(), r.toString());
        assertTrue(search("Ann", "harbour").toString().contains("first plan"));
        st.project("harbour", "third plan", id("Bob"), "Bob", "Bob#3", false, at(5));
        change.get();
        r = st.revert(first);
        assertEquals(1, r.getAsJsonArray("conflicts").size(), r.toString());
        assertTrue(search("Ann", "harbour").toString().contains("third plan"), "a later write is kept");

        // Dropped, then the owner's request flagged secret: it comes back the owner's own secret, never shared.
        st.share(id("Dan"), "Dan", "Eve may enter Dan's vault", List.of("Eve"), false, false, "Dan#1", at(10));
        change.get();
        own = st.backlog(id("Dan")).toString();
        String vault = own.replaceAll("(?s).*\"id\":\"(a\\d+)\".*", "$1");
        st.consolidate(id("Dan"), "Dan", List.of(), List.of(), List.of(vault), at(11));
        var dropped = change.get();
        st.flag(id("Dan"), "Dan#1", flags(true, false), at(12));
        st.revert(dropped);
        assertFalse(ctx("Eve", "vault").contains("vault"), "a secret raised while it was away holds");
        assertTrue(ctx("Dan", "vault").contains("Dan's vault"), "the owner has it back");
    }

    /** G50: agreements per player are the owner's setting; what goes is counted, logged and named in the result. */
    @Test
    void agreementsPerPlayerAreTheOwnersAndEvictionsAreNamed() throws Memory.Busy {
        st.sizes(() -> new Memory.Sizes(200, 100, 10, 2000, 200, 3));
        List<String> ids = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Memory.Shared s = st.share(id("Ann"), "Ann", "Bob may use my furnace " + i, List.of("Bob"), false, false, at(i));
            assertEquals(List.of(), s.evicted(), "within the bound nothing goes");
            ids.add(s.agreement().id());
        }
        Memory.Shared fourth = st.share(id("Ann"), "Ann", "Bob may use my anvil", List.of("Bob"), false, false, at(5));
        assertEquals(List.of(ids.get(0)), fourth.evicted(), "the oldest is named");
        var out = st.consolidate(id("Ann"), "Ann", List.of(), List.of(new Memory.AgreementIn("Ann likes oak", Memory.Scope.SELF, List.of(), false),
                new Memory.AgreementIn("Ann builds at night", Memory.Scope.SELF, List.of(), false)), List.of(), at(6));
        List<String> evicted = new java.util.ArrayList<>();
        out.getAsJsonArray("evicted").forEach(e -> evicted.add(e.getAsString()));
        assertEquals(List.of(ids.get(1), ids.get(2)), evicted, "a consolidation names what it pushed out");
        assertEquals(3, st.dropped("agreements_per_player"), "counted since start (the server log says so hourly)");
        assertEquals(3, st.backlog(id("Ann")).getAsJsonArray("agreements").size());
        Memory.Shared bobs = st.share(id("Bob"), "Bob", "Ann may use my farm", List.of("Ann"), false, false, at(7));
        assertEquals(List.of(), bobs.evicted(), "per player: Bob's first one evicts nothing of Ann's");
    }

    /** G14: 100 players with 30 agreements each lose none (the bound is per player, not one 400 for the server). */
    @Test
    void aHundredPlayersKeepThirtyAgreementsEach() throws Memory.Busy {
        for (int p = 0; p < 100; p++) {
            String name = "P" + p;
            List<Memory.AgreementIn> in = new java.util.ArrayList<>();
            for (int a = 0; a < 10; a++) in.add(new Memory.AgreementIn(name + " keeps item " + a, Memory.Scope.SELF, List.of(), false));
            for (int round = 0; round < 3; round++) {
                List<Memory.AgreementIn> batch = new java.util.ArrayList<>();
                for (var x : in) batch.add(new Memory.AgreementIn(x.text() + " round " + round, x.scope(), x.players(), x.secret()));
                st.consolidate(id(name), name, List.of(), batch, List.of(), at(p));
            }
        }
        for (int p = 0; p < 100; p++) {
            String own = st.backlog(id("P" + p)).getAsJsonArray("agreements").toString();
            for (int round = 0; round < 3; round++) {
                for (int a = 0; a < 10; a++) assertTrue(own.contains("P" + p + " keeps item " + a + " round " + round), "P" + p + " lost one: " + own);
            }
        }
    }
}
