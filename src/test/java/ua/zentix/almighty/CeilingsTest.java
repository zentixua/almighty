package ua.zentix.almighty;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.platform.Setting;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * VISION S5 ("No ceiling … any number … is either an owner's default or protection"): every cap the mod's code names
 * (a {@code static final} number whose name has the word MAX, CAP, CAPACITY, LIMIT or PER) is listed here, either
 * as an owner's default (the settings key that overrides it, its default equal to the constant) or as a named
 * protection with its reason. A new hard-coded cap fails until it is one or the other; a cap removed fails until its
 * line goes. That a reached limit is told, never silent, is pinned per limit elsewhere ({@code StatusTest},
 * {@code MindsTest}).
 */
class CeilingsTest {
    /** Caps the owner sets: constant → {@code section.key} in the settings file. */
    static final Map<String, String> OWNERS = Map.of(
            "stream/Streams.MAX_EVENTS", "streams.max_events",
            "work/Jobs.MAX_PER_SCOPE", "work.jobs_per_scope",
            "work/Jobs.MAX_PER_AGENT", "work.jobs_per_agent");

    private static final String INPUT = "input bound: the size of what one caller sends is checked before it is read";
    private static final String HEAP = "heap bound: an internal table that players or callers could grow without end";
    private static final String TICK = "tick bound: work one call or tick may do, so the server never stalls";
    private static final String OUTPUT = "output bound: what one answer or chat line shows";
    private static final String BOX = "client bound: what a server's program may take on a player's machine";
    private static final String GAME = "the game's or the protocol's own limit";

    /** Protections: not the owner's to raise, each with why. */
    static final Map<String, String> PROTECTION = Map.ofEntries(
            Map.entry("act/Absent.MAX", HEAP + " (players who left, whose place is kept)"),
            Map.entry("act/ChatActions.MAX", HEAP + " (chat buttons waiting for a click)"),
            Map.entry("act/Deliveries.MAX_BUTTONS", INPUT + " (buttons on one line)"),
            Map.entry("act/Deliveries.MAX_DELIVERIES", INPUT + " (deliveries in one say)"),
            Map.entry("act/Deliveries.MAX_LABEL", INPUT + " (a button's label, a character's name)"),
            Map.entry("act/CommandRunner.MAX_COMMANDS", INPUT + " (commands in one call)"),
            Map.entry("act/CommandRunner.MAX_LINES", TICK + " (function lines one call expands to)"),
            Map.entry("act/CommandVolume.MAX_PER_CALL", TICK + " (blocks one call's commands change)"),
            Map.entry("act/CommandVolume.VANILLA_MAX", GAME + " (vanilla's fill limit)"),
            Map.entry("act/Markup.MAX_ACTIONS", INPUT + " (buttons in one line)"),
            Map.entry("act/Markup.MAX_OPEN", INPUT + " (nested tags)"),
            Map.entry("act/Markup.MAX_TAG", INPUT + " (one tag)"),
            Map.entry("act/Markup.MAX_TAGS", INPUT + " (tags in one line)"),
            Map.entry("act/Markup.MAX_TEXT", INPUT + " (one line)"),
            Map.entry("Api.MAX_SYNC_MS", TICK + " (one gm.sync block on the server thread)"),
            Map.entry("Api.MAX_WAIT", TICK + " (seconds a call may wait for its job)"),
            Map.entry("ApiHistory.MAX_CHANGES", OUTPUT + " (the game master's changes named beside a page of history)"),
            Map.entry("ApiHistory.MAX_ENTRIES", OUTPUT + " (entries one page of history holds, next reads on)"),
            Map.entry("ApiHistory.MAX_ROWS", "a guard: rows one call reads from the logging mod, next reads on"),
            Map.entry("audit/Affected.MAX", OUTPUT + " (changes a player's listing shows)"),
            Map.entry("audit/Affected.MAX_CHECKS", TICK + " (positions checked for one listing)"),
            Map.entry("audit/CommandRecord.MAX_POSITIONS", HEAP + " (positions one command's record copies)"),
            Map.entry("audit/HistoryUndo.LIMIT_MS", "a guard: how long a rollback waits for the logging mod to mark its rows"),
            Map.entry("audit/HistoryUndo.KEPT_MAX", "a guard: places an undone rollback remembers as left; past it all its rows stay marked"),
            Map.entry("audit/Journal.EDITED_MAX", HEAP + " (block entities one change saves; beyond, its undo says partial)"),
            Map.entry("audit/Journal.MAX_CHANGES", HEAP + " (the journal's index; the owner's days and MB bound it first)"),
            Map.entry("audit/Journal.MAX_POSITIONS", HEAP + " (positions one change records)"),
            Map.entry("audit/Journal.SETTINGS_MAX", TICK + " (settings and scores one change records: its undo sets them back in one tick; beyond, it says partial)"),
            Map.entry("bot/Aim.MAX_TRIES", TICK + " (points one click looks at)"),
            Map.entry("bot/MenuView.MAX_LORE", OUTPUT + " (lore lines of one item in a menu a bot has open)"),
            Map.entry("bot/BotSink.MAX_QUEUED", HEAP + " (packets queued for one bot)"),
            Map.entry("bot/Eye.MAX_ENTITIES", OUTPUT + " (entities a bot's look lists)"),
            Map.entry("bot/Eye.MAX_SIGHT", TICK + " (creatures one search casts rays for)"),
            Map.entry("bot/Program.MAX_LOOKED", TICK + " (creatures looked at in one tick; the next step waits)"),
            Map.entry("bot/Program.MAX_INSTANT", TICK + " (instant bot steps in one tick)"),
            Map.entry("bot/Program.MAX_STEPS", INPUT + " (steps in one bot program)"),
            Map.entry("bot/Steps.MAX_BYTES", GAME + " (a packet string)"),
            Map.entry("bot/Steps.MAX_WAIT", INPUT + " (ticks one wait step lasts)"),
            Map.entry("bridge/AuthGuard.MAX_ADDRESSES", HEAP + " (addresses tracked for wrong tokens)"),
            Map.entry("bridge/AuthGuard.MAX_LOCK_MS", "a guard: the longest lockout after wrong tokens"),
            Map.entry("bridge/Bridge.MAX_BODY", INPUT + " (an HTTP body)"),
            Map.entry("bridge/Dispatch.MAX_PARAMS_TEXT", INPUT + " (parameters before the parse)"),
            Map.entry("building/BuildPlan.MAX_LAYERS", GAME + " (the height a world can have)"),
            Map.entry("building/BuildPlan.MAX_SIDE", INPUT + " (blocks along a template's side: what a position in it can hold)"),
            Map.entry("clients/Clients.MAX_PROGRAMS", HEAP + " (programs on clients kept in memory, each sent again at a join)"),
            Map.entry("clients/Clients.MAX_PER_CLIENT", GAME + " (the client part runs 16: a player's own, everybody's and those run once each have their share)"),
            Map.entry("clients/Clients.MAX_PER_TICK", TICK + " (programs sent to clients; the rest follow in the next ticks)"),
            Map.entry("clients/Clients.MAX_EVENT", INPUT + " (one event or value from a client)"),
            Map.entry("clients/Clients.MAX_REASON", OUTPUT + " (why a program ended, as its client says it)"),
            Map.entry("clients/Clients.MAX_RUNS", HEAP + " (programs run once that one client owes an answer to)"),
            Map.entry("clients/Clients.EVENTS_PER_SECOND", TICK + " (events one client's programs report; the next one says how many were dropped)"),
            Map.entry("clients/MediaParts.MAX_PER_TICK", TICK + " (parts of files under media/ sent to clients)"),
            Map.entry("clients/MediaParts.MAX_ANSWERS", TICK + " (questions for such files answered)"),
            Map.entry("clients/MediaParts.MAX_ASKS", HEAP + " (one client's questions for them that wait)"),
            Map.entry("clients/MediaParts.PER_SECOND", "a guard: bytes of them one client may take of the server's line"),
            Map.entry("clients/MediaPuts.MAX_OPEN", HEAP + " (files on their way up at once, each up to 8 MB), and what one tick reads of them"),
            Map.entry("clients/MediaPuts.MAX_OFFERS", HEAP + " (one client's files that wait for their turn)"),
            Map.entry("clients/MediaPuts.MAX_READERS", INPUT + " (names a client's file is for)"),
            Map.entry("clients/MediaPuts.PER_SECOND", "a guard: files of one client, each a change with a history"),
            Map.entry("ui/UiProtocol.MAX_PART_MESSAGE", INPUT + " (the message with a part the server asked for)"),
            Map.entry("documents/Media.MAX_PLAYER", "a guard: what one player's client may take of the disk the game master's files have"),
            Map.entry("documents/Media.MAX_PLAYERS", "a guard: what all players' clients may take of it"),
            Map.entry("documents/Media.MAX_NAMES", HEAP + " (files of one player's client, of those max_files counts)"),
            Map.entry("documents/Media.MAX_KEPT", HEAP + " (contents kept of one player's client, each some small files)"),
            Map.entry("documents/Media.MAX_KEPT_ALL", HEAP + " (the same of all players' clients)"),
            Map.entry("documents/Media.MAX_SHOWN", OUTPUT + " (the longer side of a picture a read shows)"),
            Map.entry("documents/Media.MAX_PNG", OUTPUT + " (its bytes: the models' interfaces take 5 MB as base64)"),
            Map.entry("client/program/MediaPart.MAX_WAITS", BOX + " (files it waits for)"),
            Map.entry("packs/Packs.MAX_GIVEN", HEAP + " (what one call gives a pack, together)"),
            Map.entry("clients/MediaParts.MAX_PATH", INPUT + " (a file's name from a client)"),
            Map.entry("documents/Media.MAX_BYTES", INPUT + " (one file under media/: what a page reads of one address, and base64 in one call)"),
            Map.entry("documents/Media.MAX_ALL", "a guard: the world's disk (all of them with their kept versions; what no version names goes first)"),
            Map.entry("Api.MAX_URLS", INPUT + " (web addresses one pack is read from, each a wait)"),
            Map.entry("client/program/MediaFiles.MAX_HELD", BOX + " (the server's files kept in memory)"),
            Map.entry("client/program/MediaFiles.MAX_BYTES", BOX + " (one of them)"),
            Map.entry("client/program/MediaPart.MAX_READ", BOX + " (one a program reads)"),
            Map.entry("clients/PageSeen.MAX_PICTURES", HEAP + " (pictures a player's page lacks, as its client says)"),
            Map.entry("clients/PageSeen.MAX_ADDRESS", OUTPUT + " (the address of one of them)"),
            Map.entry("clients/PageSeen.MAX_REASON", OUTPUT + " (why it is not shown)"),
            Map.entry("clients/Program.MAX_CODE", INPUT + " (one program's code)"),
            Map.entry("clients/Program.MAX_DATA", INPUT + " (one program's data)"),
            Map.entry("clients/Program.MAX_DEPTH", "a guard: writing or copying deeper JSON overflows the server thread's stack"),
            Map.entry("client/voice/VoiceSession.MAX_TEXT", INPUT + " (one spoken line)"),
            Map.entry("compat/sable/SableShips.MAX_CHUNKS", TICK + " (chunks one ship lookup visits)"),
            Map.entry("feed/GmCommand.MAX_DOING", OUTPUT + " (background tasks /gm who lists; past it their number)"),
            Map.entry("feed/Receipts.MAX_MS", HEAP + " (a request that never settles is forgotten)"),
            Map.entry("mind/Host.LIMIT_MS", "a guard: how long a host's limit holds a mind's lines without an ack or report"),
            Map.entry("mind/Host.LIMIT_UNTIL_MAX_MS", "a guard: a host's limit with an end holds a mind's lines at most this far ahead (a weekly provider limit fits)"),
            Map.entry("mind/Host.QUIET_MAX", "a guard: a steady stream of lines is gathered at most this many quiet windows (quiet_s is the owner's)"),
            Map.entry("mind/MindMethods.MAX_ALSO", INPUT + " (lines one host.ack ends with its delivery)"),
            Map.entry("mind/MindMethods.MAX_EGRESS", INPUT + " (destinations one host.report audits)"),
            Map.entry("mind/MindMethods.MAX_REPLY", OUTPUT + " (a turn's text host.ack says to a person it left unanswered; cut, never refused)"),
            Map.entry("mind/MindMethods.MAX_WAIT_S","a guard: one host.poll waits at most this long (the poll lane's timeout)"),
            Map.entry("mind/Minds.MAX_LIVE", HEAP + " (live minds; the owner's minds.open rows bound each person first)"),
            Map.entry("mind/Minds.MAX_CLOSED", HEAP + " (closed minds kept for list)"),
            Map.entry("mind/Minds.MAX_INBOX", HEAP + " (unacked deliveries one mind keeps; past it the person is told)"),
            Map.entry("mind/Mind.MAX_EFFECTS", HEAP + " (calls one delivery carries for a redelivery)"),
            Map.entry("mind/Minds.MAX_BRIEF", INPUT + " (a mind's brief)"),
            Map.entry("mind/Minds.MAX_DROP", INPUT + " (rights one mind drops)"),
            Map.entry("audit/Undo.BUILT_READ_MAX", TICK + " (positions read for one victim's restore)"),
            Map.entry("audit/Undo.UNDO_SINCE_MAX", HEAP + " (the journal's index, as MAX_CHANGES)"),
            Map.entry("knowledge/Catalog.MAX_TEXT", OUTPUT + " (one catalog entry)"),
            Map.entry("diagnose/Profile.MAX_SECONDS", HEAP + " (what one recording keeps until it ends)"),
            Map.entry("documents/FileAccess.MAX_NAMES", INPUT + " (names in one file's readers or writers)"),
            Map.entry("documents/FileTree.MAX_BYTES", TICK + " (one file's text: a rule's added line reads, hashes and writes it)"),
            Map.entry("documents/FileTree.MAX_CONFLICT_TEXT", OUTPUT + " (the current text a write conflict carries; a longer one is read again)"),
            Map.entry("documents/FileTree.MAX_FOUND", OUTPUT + " (files one search answers with)"),
            Map.entry("documents/FileTree.MAX_LISTED", OUTPUT + " (files one list answers with)"),
            Map.entry("mcp/Answers.MAX_ALL", HEAP + " (whole answers kept after a cut; the oldest go)"),
            Map.entry("mcp/Answers.MAX_OWN", HEAP + " (the same, of one agent or mind)"),
            Map.entry("mcp/McpEndpoint.MAX_INSTRUCTIONS", OUTPUT + " (the MCP instructions)"),
            Map.entry("mcp/ResultBudget.MAX", OUTPUT + " (the largest budget any tool result may have; Claude Code's own 25,000-token cut holds only for tools that declare no size)"),
            Map.entry("mcp/McpEndpoint.MAX", OUTPUT + " (this server's facts in the MCP instructions: profile, replies, norms clipped)"),
            Map.entry("mcp/ResultBudget.MAX_CUTS", "a guard: how many parts of one result are cut before its text is"),
            Map.entry("mcp/signin/ClientMetadata.MAX_BYTES", INPUT + " (a client's metadata document)"),
            Map.entry("mcp/signin/SignInEndpoints.MAX_BODY", INPUT + " (a sign-in body)"),
            Map.entry("mcp/signin/SignIn.MAX_CLIENTS", HEAP + " (registered sign-in clients)"),
            Map.entry("mcp/signin/SignIn.MAX_METADATA_CLIENTS", HEAP + " (clients known by metadata URL)"),
            Map.entry("mcp/signin/SignIn.MAX_PENDING", HEAP + " (sign-ins waiting for a player)"),
            Map.entry("mcp/signin/SignIn.MAX_PENDING_PER_ADDRESS", "a guard: sign-ins waiting per address"),
            Map.entry("mcp/signin/SignIn.MAX_PENDING_PER_CLIENT", "a guard: sign-ins waiting per client"),
            Map.entry("packs/DataPacks.MAX_BYTES", INPUT + " (one GM datapack)"),
            Map.entry("packs/DataPacks.MAX_FILES", INPUT + " (files in one GM datapack)"),
            Map.entry("packs/PackCheck.MAX_FILE", HEAP + " (one file of a resource pack read whole)"),
            Map.entry("packs/PackCheck.MAX_PROBLEMS", OUTPUT + " (problems one pack write names)"),
            Map.entry("packs/PackCheck.MAX_READ", HEAP + " (what a resource pack is unpacked to when checked)"),
            Map.entry("packs/PackHost.MAX_HANDSHAKE", "a guard: milliseconds a pack download may idle before its request"),
            Map.entry("packs/PackHost.MAX_HEAD", INPUT + " (a pack download's request head)"),
            Map.entry("packs/PackKinds.MAX_LINES", TICK + " (a pack's lines decided at once)"),
            Map.entry("packs/Packs.MAX_BYTES", GAME + " (a resource pack clients accept)"),
            Map.entry("packs/Packs.MAX_LANG", INPUT + " (one pack's lang text)"),
            Map.entry("packs/Packs.MAX_PACKS", HEAP + " (resource packs kept)"),
            Map.entry("packs/Packs.MAX_PROMPT", GAME + " (a pack prompt's length)"),
            Map.entry("packs/Packs.MAX_READ_BACK", OUTPUT + " (the text of a pack read back)"),
            Map.entry("policy/CommandContent.MAX_ROLLS", TICK + " (random rolls one command makes below the owner; a row for content.unchecked lifts it)"),
            Map.entry("policy/CommandWalk.MAX_FORKS", TICK + " (execute forks one command is read across)"),
            Map.entry("policy/ComponentCheck.MAX_DEPTH", INPUT + " (a text component's nesting)"),
            Map.entry("policy/Grants.MAX_MS", "consent bound: a person's grant ends within 30 days, so one old click never stands unrenewed"),
            Map.entry("policy/Confirmations.MAX", HEAP + " (questions waiting server-wide; refused 429, said, beyond it)"),
            Map.entry("policy/Confirmations.MAX_HELD", HEAP + " (characters of the calls that wait for a person; refused 429, said, beyond it)"),
            Map.entry("policy/effect/EffectDecisions.MAX_READ", TICK + " (lines of a function read for one question; the question says the rest was not)"),
            Map.entry("policy/Facts.MAX_GROUP_NAMES", OUTPUT + " (names a group of folded commands tells; the question says to read all)"),
            Map.entry("policy/Confirmations.MAX_SHOWN", OUTPUT + " (characters of one call in a question or a receipt)"),
            Map.entry("platform/PlainText.MAX_UTF", GAME + " (bytes of one string in a packet's text: past it the packet cannot be encoded)"),
            Map.entry("platform/PlainText.MAX_NAME", GAME + " (characters of a name or id in a packet: past it the packet cannot be encoded)"),
            Map.entry("policy/effect/EffectReader.MAX_TARGET_PLACES", TICK + " (entity places one effect records)"),
            Map.entry("policy/effect/DecidedCalls.MAX", HEAP + " (recent calls whose decided facts and privacy label are kept)"),
            Map.entry("policy/effect/EffectTable.MAX_REACH", INPUT + " (a table's reach in blocks)"),
            Map.entry("policy/Facts.MAX_COMMANDS", OUTPUT + " (commands one question describes)"),
            Map.entry("policy/Facts.MAX_WORD", OUTPUT + " (one word in a question)"),
            Map.entry("policy/Facts.MAX_RISKY", OUTPUT + " (risky commands one call's facts name)"),
            Map.entry("policy/Facts.MAX_NAMES", OUTPUT + " (players one target names in a question)"),
            Map.entry("policy/OfflineAnswers.MAX", HEAP + " (permission answers cached)"),
            Map.entry("policy/Summary.MAX", OUTPUT + " (a GM's summary in a question)"),
            Map.entry("policy/Tickets.MAX", HEAP + " (tickets kept; held tickets are dropped last)"),
            Map.entry("flow/Flow.MAX_STEPS", INPUT + " (steps in one program; a tick runs each at most once)"),
            Map.entry("flow/Flow.MAX_DEPTH", INPUT + " (if and repeat within one another: read and walked by recursion)"),
            Map.entry("flow/Flow.MAX_WAIT", "a guard: one wait, an hour of ticks; longer is a time (clock:), which a restart does not lose"),
            Map.entry("flow/Flow.MAX_TIMES", INPUT + " (rounds of one loop, at most one a tick; its host ends it long before)"),
            Map.entry("rules/Rule.MAX_LIFE", "a guard: a rule's program nobody watches ends after an hour of ticks; longer is a rule on clock:every"),
            Map.entry("rules/Asks.MAX_SAMPLED", INPUT + " (fields of a question tried with samples as a rule is made, on the server thread; the rest is read at the fire)"),
            Map.entry("rules/Asks.MAX_CHUNKS", "the game's own: chunks loaded around a player at view distance 32; a box beyond them is never loaded whole"),
            Map.entry("rules/Rule.MAX_RUNS", HEAP + " (programs one rule has under way, each with the answers it keeps and a thread for its call)"),
            Map.entry("rules/RuleCalls.MAX_ANSWER", HEAP + " (an answer a program keeps, walked by its conditions on the server thread)"),
            Map.entry("rules/Declarative.MAX_ALTERED", INPUT + " (properties of an event one step changes)"),
            Map.entry("rules/Declarative.MAX_ARGS", INPUT + " (a rule's call, as text)"),
            Map.entry("query/Condition.MAX_TERMS", INPUT + " (comparisons in one condition, asked on the server thread for every event; more go into a second rule)"),
            Map.entry("query/Condition.MAX_DEPTH", INPUT + " (all, any and not within one another: read and asked by recursion)"),
            Map.entry("rules/Declarative.MAX_FILES", INPUT + " (files one rule reads at a fire, on the server thread: its time counts toward the rule's budget_ms)"),
            Map.entry("rules/Declarative.MAX_DEPTH", "a guard: copying or writing deeper JSON overflows the server thread's stack (8,000 levels do; a file can hold far more)"),
            Map.entry("rules/Declarative.MAX_TEXT", INPUT + " (a rule's text)"),
            Map.entry("script/Scripts.MAX_SCRIPT", INPUT + " (a rule's script)"),
            Map.entry("mind/Touching.MAX", OUTPUT + " (what touches a person, on each of their lines; the rest counted)"),
            Map.entry("mind/Touching.MAX_CHARS", OUTPUT + " (a scope or rule name in a line's touching)"),
            Map.entry("rules/Declarative.MAX_NOTE", INPUT + " (a rule's note to a mind)"),
            Map.entry("rules/RuleSpec.MAX_PRIORITY", INPUT + " (a rule's priority, either way)"),
            Map.entry("rules/Rules.MAX_PENDING", HEAP + " (stream events kept for rules within one tick; logged beyond it)"),
            Map.entry("rules/RuleActions.MAX_EVENT_CHARS", OUTPUT + " (an event's fields on a rule's note; a brief past it)"),
            Map.entry("rules/Rule.TOLD_WAIT_MAX", OUTPUT + " (how rarely a rule that keeps failing wakes its mind: once a day)"),
            Map.entry("rules/Schedule.MAX_CATCH_UP", TICK + " (missed clock times one fire catches up with missed: all)"),
            Map.entry("rules/Schedule.MAX_WALK", TICK + " (due clock times walked one by one before the rest are counted)"),
            Map.entry("scope/ScopeMethods.MAX_CHOSEN", OUTPUT + " (changes one list names; its count is of all)"),
            Map.entry("scope/ScopePaths.MAX_DEPTH", INPUT + " (levels of one scope path)"),
            Map.entry("scope/Scopes.MAX", HEAP + " (scopes the tree keeps; the oldest stopped leaf goes first)"),
            Map.entry("script/Json.MAX_DEPTH", OUTPUT + " (nesting a script's result shows)"),
            Map.entry("script/Json.MAX_ITEMS", OUTPUT + " (items a script's result shows)"),
            Map.entry("script/Json.MAX_TEXT", OUTPUT + " (text a script's result shows)"),
            Map.entry("script/Scripts.MAX_OUTPUT", OUTPUT + " (a script's printed output)"),
            Map.entry("ui/UiProtocol.MAX_ASK", INPUT + " (a voice question from the client)"),
            Map.entry("ui/Incoming.PER_SECOND", TICK + " (characters one client may have read)"),
            Map.entry("ui/UiProtocol.MAX_CHARS", INPUT + " (one client packet's text)"),
            Map.entry("view/BlockCompare.MAX_PAIRS", OUTPUT + " (kinds of difference named in one answer)"),
            Map.entry("view/BlockCompare.MAX_PLACES", OUTPUT + " (places listed of one difference)"),
            Map.entry("view/BlockCompare.MAX_PLACES_IN_ALL", OUTPUT + " (places listed in one answer)"),
            Map.entry("view/BlockContents.MAX_EACH", OUTPUT + " (characters of one block's data)"),
            Map.entry("view/BlockContents.MAX_LISTED", TICK + " (blocks whose data one text view reads)"),
            Map.entry("view/BlockCount.MAX_EDGE", TICK + " (a count's box in blocks, as wide as a map)"),
            Map.entry("view/BlockCount.MAX_PLACES", OUTPUT + " (places listed of one block)"),
            Map.entry("view/BlockCount.MAX_PLACES_IN_ALL", OUTPUT + " (places listed in one answer)"),
            Map.entry("view/BlockText.MAX_BLOCKS", TICK + " (blocks one text view reads)"),
            Map.entry("view/BlockText.MAX_EDGE", TICK + " (a text view's edge)"),
            Map.entry("view/EyeView.MAX_WIDTH", TICK + " (an eye view's pixels)"),
            Map.entry("view/EyeView.MAX_HEIGHT", TICK + " (an eye view's pixels)"),
            Map.entry("view/EyeView.MAX_DISTANCE", TICK + " (an eye view's reach)"),
            Map.entry("view/EyeView.MAX_BOXES", OUTPUT + " (entities an eye view marks)"),
            Map.entry("view/EyeView.MAX_PICTURES", OUTPUT + " (maps on frames an eye view draws as pictures)"),
            Map.entry("view/LookView.MAX_DEPTH", TICK + " (a side view's depth)"),
            Map.entry("view/LookView.MAX_FACE", TICK + " (a side view's face)"),
            Map.entry("view/LookView.MAX_VOLUME", TICK + " (blocks one side view reads)"),
            Map.entry("view/MapPicture.MAX_MAPS", TICK + " (one command call's lines, each a map the world keeps)"),
            Map.entry("view/MapPicture.MAX_PIXELS", HEAP + " (a picture unpacked, a small file may hold gigabytes)"),
            Map.entry("view/MapView.MAX_NUMBERS", OUTPUT + " (cells a side of a map in numbers)"),
            Map.entry("view/MapView.MAX_PIXELS", TICK + " (a map's pixels)"),
            Map.entry("view/MapView.MAX_SIDE", TICK + " (a map's side in blocks)"),
            Map.entry("world/SharedSettings.MAX_HELD", HEAP + " (who uses a thing a change added, kept beside it)"),
            Map.entry("world/SharedSettings.MAX_SCORES", TICK + " (scores set anew by one undo)"),
            Map.entry("world/SharedSettings.MAX_BYTES", HEAP + " (one storage value in the journal)"),
            Map.entry("world/Claims.MAX_CHUNKS", TICK + " (chunks one claims check visits)"),
            Map.entry("world/Holds.MAX_BOXES_PER_CHANGE", HEAP + " (boxes one change holds)"),
            Map.entry("world/Holds.MAX_UNDECLARED_SIDE", TICK + " (an undeclared hold's side)"),
            Map.entry("world/EntityList.MAX_BOX", TICK + " (an observed box's side)"),
            Map.entry("world/EntityList.MAX_ENTITIES", TICK + " (entities one look lists, all counted; those further by where on distance)"),
            Map.entry("client/page/Seen.MAX_NAMED", OUTPUT + " (pictures a page lacks that its client names)"),
            Map.entry("client/page/Seen.MAX_ADDRESS", OUTPUT + " (the address of one of them)"),
            Map.entry("client/door/Door.MAX_LIST", BOX + " (elements of the game's lists in one answer)"),
            Map.entry("client/door/Values.MAX_TEXT", BOX + " (one text of the game's)"),
            Map.entry("client/door/Values.MAX_LATER", BOX + " (calls of its functions from other threads that wait for the client's; as Box.MAX_EVENTS)"),
            Map.entry("client/door/Words.MAX_WORDS", "a guard: words of programs remembered; past it every new host is refused"),
            Map.entry("client/door/Words.MAX_KNOWN", "a guard: hosts remembered from before the first program"),
            Map.entry("client/program/Box.MAX_HANDLES", BOX + " (the game's objects it holds)"),
            Map.entry("client/program/Box.MAX_ASK", BOX + " (one question)"),
            Map.entry("client/program/Box.MAX_EMIT", BOX + " (one emitted value)"),
            Map.entry("client/program/Box.MAX_EVENTS", BOX + " (events waiting for it)"),
            Map.entry("client/program/Box.MAX_CALLS_DEEP", BOX + " (its functions nested through the game)"),
            Map.entry("client/program/Box.MAX_HEARD", BOX + " (events it listens to)"),
            Map.entry("client/program/Box.MAX_PATCHES", BOX + " (changes of its data waiting for it)"),
            Map.entry("client/program/Box.MAX_DIGITS", INPUT + " (a BigInt, read in the square of its length)"),
            Map.entry("client/program/Programs.MAX_ID", INPUT + " (names and ids of the server's messages)"),
            Map.entry("client/page/PageTree.MAX_NODES", BOX + " (elements of one page)"),
            Map.entry("client/page/PageTree.MAX_DEEP", BOX + " (elements of a page one inside another, which the engine walks by recursion)"),
            Map.entry("client/page/PageTree.MAX_PATH", BOX + " (lines of one path of a canvas)"),
            Map.entry("client/page/PageTree.MAX_FILTERED", BOX + " (pixels a filter of a canvas goes over at once)"),
            Map.entry("client/page/PageTree.MAX_READ", BOX + " (pixels of a canvas read at once)"),
            Map.entry("client/page/PageTree.MAX_PATTERNS", BOX + " (pixels of a page's patterns)"),
            Map.entry("client/page/Page.MAX_LENT", BOX + " (pictures asked for and not taken)"),
            Map.entry("client/page/Sounds.MAX_PLAYING", BOX + " (sounds of one program at once)"),
            Map.entry("client/page/Sounds.MAX_AHEAD", BOX + " (sounds wanted at once or ahead of their time)"),
            Map.entry("client/page/Sounds.MAX_SAMPLES", BOX + " (bytes of the sounds a program holds)"),
            Map.entry("client/page/Sounds.MAX_LOADING", BOX + " (sounds that wait to be loaded)"),
            Map.entry("client/page/Sounds.MAX_NAMED", BOX + " (sounds named in one question)"),
            Map.entry("client/page/Sounds.MAX_WHOLE", BOX + " (bytes of programs' sounds on the sound card)"),
            Map.entry("client/page/Sounds.MAX_FILES", BOX + " (bytes of the sound files kept for one program)"),
            Map.entry("client/page/Page.MAX_SHEETS", BOX + " (pages of one program)"),
            Map.entry("clients/PageSeen.MAX_PAGES", BOX + " (pages of one program, as its client tells of them)"),
            Map.entry("client/page/Page.MAX_GIVEN", BOX + " (bytes a page keeps for its program)"),
            Map.entry("client/page/Page.MAX_FILING", BOX + " (pictures of a canvas made into files at once)"),
            Map.entry("client/page/PageTree.MAX_CLIP", BOX + " (lines of a path a canvas is clipped by)"),
            Map.entry("client/page/PageTree.MAX_STROKE", BOX + " (lines of a path times the canvas's height)"),
            Map.entry("client/page/PageTree.MAX_PROPERTY", BOX + " (letters of a canvas's font or colour)"),
            Map.entry("client/page/PageTree.MAX_WRITTEN", BOX + " (letters a canvas writes at once)"),
            Map.entry("client/page/PageTree.MAX_CHARS", BOX + " (letters of a page's attributes and texts)"),
            Map.entry("client/program/Programs.MAX", BOX + " (programs at once, 32 MiB each)"),
            Map.entry("client/program/Programs.MAX_NS", BOX + " (their time in one frame)"),
            Map.entry("client/program/Programs.MAX_LOG", OUTPUT + " (lines a one-time run's answer carries)"),
            Map.entry("ui/UiProtocol.MAX_TO_CLIENT", INPUT + " (a message in pieces to a client)"),
            Map.entry("ui/UiProtocol.MAX_TO_SERVER", INPUT + " (a message in pieces from a client)"),
            Map.entry("ui/UiProtocol.MAX_DEPTH", INPUT + " (a message's nesting, which Gson walks by recursion)"),
            Map.entry("client/voice/VoiceSession.DEFAULT_CAP_SECONDS", "the client's fallback when the server names no utterance length"),
            Map.entry("packs/PackHost.PER_ADDRESS", "a guard: pack downloads at once per address (503, logged for the owner)"),
            Map.entry("policy/Confirmations.PER_REQUESTER", "a guard: questions one player waits on at once (refused 429, said, beyond it)"),
            Map.entry("rules/Rules.EMITS_PER_SECOND", TICK + " (events rules emit per second)"),
            Map.entry("voice/Voice.MINTING_PER_PLAYER", "a guard: voice tokens one player is minted at once"),
            Map.entry("engine/behavior/PathingBehavior.SEARCH_LIMIT_MS", "the worker all bots share: one bot's search without a way ends, so the others get theirs"),
            Map.entry("engine/pathing/calc/openset/BinaryHeapOpenSet.INITIAL_CAPACITY", "not a cap: the open set's first size (vendored)"),
            Map.entry("world/Areas.RELEASE_PER_TICK", TICK + " (chunk tickets released per tick)"),
            Map.entry("world/ForcedChunks.MAX_PER_COMMAND", GAME + " (vanilla's forceload add limit per command)"));

    private static final Pattern DECLARATION = Pattern.compile("static\\s+final\\s+(?:int|long)\\s+([^;]+);");
    private static final Pattern NAME = Pattern.compile("(?:^|,)\\s*([A-Z][A-Z0-9_]*)\\s*=");
    /** A name with a word of a cap: MAX, CAP, CAPACITY, LIMIT or PER (a rate). */
    private static final Pattern CAP = Pattern.compile("(?:[A-Z0-9_]*_)?(?:MAX|CAP|CAPACITY|LIMIT|PER)(?:_[A-Z0-9_]*)?");

    @Test
    void everyCeilingIsAnOwnersDefaultOrANamedProtection() throws IOException {
        Path root = root();
        Set<String> found = new TreeSet<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                String file = root.relativize(p).toString().replace('\\', '/');
                String cls = file.substring(0, file.length() - ".java".length());
                Matcher d = DECLARATION.matcher(Files.readString(p));
                while (d.find()) {
                    Matcher n = NAME.matcher(d.group(1));
                    while (n.find()) if (CAP.matcher(n.group(1)).matches()) found.add(cls + "." + n.group(1));
                }
            }
        }
        assertTrue(found.size() > 50, "the scan finds the caps: " + found.size());
        Set<String> unlisted = new TreeSet<>(found);
        unlisted.removeAll(OWNERS.keySet());
        unlisted.removeAll(PROTECTION.keySet());
        assertEquals(Set.of(), unlisted, "caps that are neither an owner's default nor a named protection: make each an owner's"
                + " setting (GmConfig) or add it to PROTECTION with its reason");
        Set<String> stale = new TreeSet<>(OWNERS.keySet());
        stale.addAll(PROTECTION.keySet());
        stale.removeAll(found);
        assertEquals(Set.of(), stale, "listed caps the code no longer has");
        for (String both : OWNERS.keySet()) assertTrue(!PROTECTION.containsKey(both), both + " is listed twice");
    }

    /** Each owner's default is a declared setting whose default is the constant (the setting replaces it at start). */
    @Test
    void theOwnersDefaultsAreSettings() throws Exception {
        Map<String, Setting<?>> settings = new TreeMap<>();
        for (Setting<?> s : GmConfig.ALL) settings.put(s.section() + "." + s.key(), s);
        for (var e : OWNERS.entrySet()) {
            Setting<?> s = settings.get(e.getValue());
            assertNotNull(s, e.getKey() + ": no setting " + e.getValue());
            String name = e.getKey();
            Class<?> c = Class.forName("ua.zentix.almighty." + name.substring(0, name.lastIndexOf('.')).replace('/', '.'));
            var field = c.getDeclaredField(name.substring(name.lastIndexOf('.') + 1));
            field.setAccessible(true);
            assertEquals(((Number) field.get(null)).longValue(), ((Number) s.fallback()).longValue(), name + " is " + e.getValue() + "'s default");
        }
    }

    private static Path root() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path src = dir.resolve("src/main/java/ua/zentix/almighty");
            if (Files.isDirectory(src)) return src;
        }
        return Path.of("src/main/java/ua/zentix/almighty");
    }
}
