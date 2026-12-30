package ua.zentix.almighty.feed;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.platform.PlainText;
import ua.zentix.almighty.policy.Confirmations;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Each request's one receipt ("Done for you: … [Undo]", or the agent's closing reply in its place), sent on the server
 * thread once {@link Receipts} says its work is done, and the request's undoable changes kept together so one [Undo]
 * (and {@code /gm undo}) reverts them all. {@link Receipts} is the bookkeeping alone (no server, unit-tested); this
 * class is what the live server does with it. Server thread.
 */
public final class ReceiptSender {
    private final GmServer gm;

    public ReceiptSender(GmServer gm) {
        this.gm = gm;
    }

    /** Tick end: requests whose work is all done hear their one receipt. */
    public void tick() {
        MinecraftServer server = gm.server();
        if (server.getTickCount() % 10 != 0) return;
        Receipts receipts = gm.receipts();
        Journal journal = gm.journal();
        Inbox inbox = gm.inbox();
        for (var done : receipts.due(this::jobState, id -> journal.describe(id) instanceof JsonObject m && m.has("open"), this::acted)) {
            if (done.calls().isEmpty()) {
                if (ua.zentix.almighty.policy.Logins.player(gm.server(), done.player()) instanceof net.minecraft.server.level.ServerPlayer p) {
                    p.sendSystemMessage(GmMessages.get("almighty.markup.failed", GmMessages.language(p)).copy().withStyle(net.minecraft.ChatFormatting.RED));
                }
                continue;
            }
            inbox.friction().done(done.ticket());
            receipt(done);
        }
    }

    /** Whether change {@code id} holds anything to undo, or a call under it did what the journal does not record. */
    private boolean acted(long id) {
        return gm.journal().describe(id) != null || gm.effectDecisions().decided().acted(id);
    }

    private Receipts.JobState jobState(long id) {
        ua.zentix.almighty.work.Job j = gm.jobs().get(id);
        if (j == null) return Receipts.JobState.GONE;
        if (!j.state().finished()) return Receipts.JobState.GOING;
        return j.state() == ua.zentix.almighty.work.Job.State.DONE ? Receipts.JobState.DONE
                : Receipts.JobState.ENDED;
    }

    /**
     * A finished request's undoable changes made for its player (a click on a button of the server's own is not: its undo
     * is the owner's), newest first, registered so one [Undo] (and /gm undo) reverts them all;
     * returns the newest (the button's), or null.
     */
    private Long group(Receipts.Done done) {
        Journal journal = gm.journal();
        Long undoable = null;
        List<Long> changes = new ArrayList<>();
        for (var c : done.calls()) {
            JsonObject meta = c.change() > 0 ? journal.describe(c.change()) : null;
            // G85: an undo call of the request is no member: its target already is not (undone), and reverting it would
            // redo the target (a redo is the owner's).
            if (meta != null && !meta.has("open") && !meta.has("undone_by") && !ua.zentix.almighty.audit.Journal.isUndo(meta)
                    && done.player().toString().equals(ua.zentix.almighty.platform.JsonFields.string(meta, "requester"))) {
                undoable = c.change();
                changes.addFirst(c.change());
            }
        }
        // [Undo] (and /gm undo) reverts the whole request, newest change first, not just the last call's change.
        List<Long> group = List.copyOf(changes);
        for (long id : group) requestChanges.put(id, group);
        // Kept in the journal's index too: [Undo] after a restart still reverts the whole request (E3.11).
        journal.group(group);
        for (var it = requestChanges.keySet().iterator(); requestChanges.size() > 4000 && it.hasNext(); ) {
            it.next();
            it.remove();
        }
        return undoable;
    }

    /** Calls a receipt's hover writes out, at most; the rest are counted (the journal and the audit log have them all). */
    static final int SHOWN_CALLS = 8;

    /**
     * What a receipt's hover says ran: the request's first calls, a line each, while they are at most {@link #SHOWN_CALLS}
     * and {@link Confirmations#MAX_SHOWN} characters together, then how many more there were. A request may hold any
     * number of calls, and a call any number of lines.
     */
    static String exact(List<Receipts.Call> calls, String lang) {
        StringBuilder out = new StringBuilder();
        int n = 0;
        for (; n < Math.min(SHOWN_CALLS, calls.size()); n++) {
            String call = shown(calls.get(n));
            if (n > 0 && out.length() + call.length() > Confirmations.MAX_SHOWN) break;
            if (n > 0) out.append('\n');
            out.append(call);
        }
        int more = calls.size() - n;
        if (more > 0) out.append('\n').append(GmMessages.raw(GmMessages.plural("almighty.receipt.more", lang, more), lang).replace("%s", String.valueOf(more)));
        return out.toString();
    }

    /** One call as a receipt shows it: exact, clipped to what a question may show. */
    private static String shown(Receipts.Call c) {
        return PlainText.clip(Confirmations.render(c.method(), c.params(), Confirmations.MAX_SHOWN), Confirmations.MAX_SHOWN);
    }

    /** "Done for you: … [Undo]" for a finished request: its last call that wrote blocks leads, with its undo. */
    private void receipt(Receipts.Done done) {
        Journal journal = gm.journal();
        net.minecraft.server.level.ServerPlayer p = ua.zentix.almighty.policy.Logins.player(gm.server(), done.player());
        if (p == null) {
            // G87: the player left: the request's [Undo] group is recorded all the same (so /gm undo reverts all of it),
            // and the receipt waits for their next join.
            group(done);
            String summary = null;
            for (var c : done.calls()) if (summary == null) summary = ua.zentix.almighty.policy.Summary.of(c.params());
            if (summary == null) summary = shown(done.calls().getLast());
            JsonObject o = new JsonObject();
            o.addProperty("key", "almighty.receipt.done");
            JsonArray args = new JsonArray();
            args.add(summary);
            o.add("args", args);
            gm.kept().keep(done.player(), o);
            return;
        }
        Receipts.Call lead = null;
        for (var c : done.calls()) {
            JsonObject meta = c.change() > 0 ? journal.describe(c.change()) : null;
            if (meta != null && !meta.has("open") && !meta.has("undone_by")) lead = c;
        }
        Long undoable = group(done);
        if (lead == null) lead = done.calls().getLast();
        String summary = ua.zentix.almighty.policy.Summary.of(lead.params());
        for (var c : done.calls()) if (summary == null) summary = ua.zentix.almighty.policy.Summary.of(c.params());
        // A command call's facts were described from the effects it was decided on (read with the requester's own source).
        var facts = ua.zentix.almighty.policy.Facts.of(lead.method(), lead.params(), gm.effectDecisions().decided().facts(lead.change()));
        // A change of it that is not fully undoable (truncated, failed: E0.11) is said beside [Undo].
        boolean partial = false;
        for (var c : done.calls()) {
            JsonObject meta = c.change() > 0 ? journal.describe(c.change()) : null;
            if (meta != null && meta.has("undo")) partial = true;
        }
        String lang = GmMessages.language(p);
        p.sendSystemMessage(ua.zentix.almighty.policy.Prompts.receipt(summary, facts, exact(done.calls(), lang), undoable, partial, lang));
        ua.zentix.almighty.feed.Status.chime(p, false);
        // The receipt is a real answer: a line still showing ends with it. A click's answers the click alone: the line
        // may be for something they said meanwhile.
        if (!done.click()) gm.status().end(p.getUUID(), true);
        receiptsSent++;
        // A global setting another request changed after this one: the player hears what holds now, beside the receipt.
        gm.consistency().answered(done.ticket());
    }

    /** Each change of a receipt's request → all of that request's undoable changes, newest first (bounded). */
    private final Map<Long, List<Long>> requestChanges = new LinkedHashMap<>();

    /** Tests: forget the request groups held in memory, as a restart does (the journal's index keeps them). */
    public void forgetRequestGroups() {
        requestChanges.clear();
    }

    /**
     * The changes one undo of change {@code id} reverts, newest first: every undoable change of the request whose
     * receipt it was on, or the change alone. Server thread.
     */
    public List<Long> requestChanges(long id) {
        List<Long> group = requestChanges.get(id);
        if (group == null) group = gm.journal().groupOf(id);
        return group == null || group.isEmpty() ? List.of(id) : group;
    }

    /** Receipts sent this run (tests). */
    private int receiptsSent;

    public int receiptsSent() {
        return receiptsSent;
    }
}
