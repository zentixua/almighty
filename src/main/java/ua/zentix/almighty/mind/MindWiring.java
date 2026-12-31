package ua.zentix.almighty.mind;

import com.google.gson.JsonObject;
import ua.zentix.almighty.Api;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.feed.GmMessages;
import ua.zentix.almighty.knowledge.GmRoles;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.policy.Summary;
import ua.zentix.almighty.stream.Streams;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Joins the minds to the server's other parts. */
public final class MindWiring {
    private MindWiring() {}

    /**
     * The minds' hooks: a mind's rights (its opener's minus its drops), {@code for} as a person's name
     * resolved to a line delivered to the mind, the delivery a call serves (audit and journal), the calls made for
     * a delivery ({@link #began}: its redelivery shows them), and what the registry tells the status line and the away timer.
     */
    public static void wire(GmServer gm) {
        gm.gate().minds(name -> {
            var c = gm.minds().caps(name);
            return c == null ? null : new Gate.MindCap(c.capAgent(), c.owner(), c.drop(), name);
        });
        gm.gate().work(gm.minds()::work);
        // #618: the powers the host enforces (box, web, unboxed engine), computed by the gate like every right of the mind.
        gm.minds().powers(new Minds.Powers() {
            @Override
            public List<String> of(Gate.MindCap cap) {
                return gm.gate().powers(gm.minds().hostAgent(), cap);
            }

            @Override
            public boolean personHolds(UUID person, String power) {
                return gm.gate().personHolds(gm.minds().hostAgent(), person, power);
            }

            @Override
            public String canAllow(Gate.MindCap cap, String power) {
                return gm.gate().canAllow(gm.minds().hostAgent(), cap, power);
            }

            @Override
            public String canAllowPerson(UUID person, String power) {
                return gm.gate().canAllowPerson(gm.minds().hostAgent(), person, power);
            }
        });
        gm.dispatch().binder((caller, method, params) -> {
            // An explicit "for": null is no narrowing: dropped before the gate (an agent then acts unasked; a mind's turn
            // acts as whom it carries).
            if (params.has("for") && params.get("for").isJsonNull()) {
                JsonObject own = params.deepCopy();
                own.remove("for");
                params = own;
            }
            // A mind that names its own person on its own business says no more than whose mind it is.
            if (gm.gate().ownFor(caller, method, params)) {
                params = params.deepCopy();
                params.remove("for");
            }
            return Api.SCRIPTS.contains(method) && params.has("path") ? Api.scriptFile(gm, caller, method, params) : params;
        });
        gm.dispatch().as((caller, params) -> gm.gate().as(caller, params));
        // A call's own scope (a mind's subagent): resolved in the caller's tree, before anything reads where it acts.
        // A stopped one refuses what the fence refuses (cleanup, undo and the scope methods still pass).
        gm.dispatch().scoper((caller, method, params, given) -> gm.scopes().callScope(caller, given,
                !ua.zentix.almighty.policy.Methods.readOnly(method, params) && !ua.zentix.almighty.policy.Methods.passesFence(method)));
        gm.dispatch().delivery((caller, params) -> caller.mind() == null ? null : gm.minds().deliveryOf(caller.mind(), caller.requester()));
        gm.dispatch().listen((caller, method, params, text, result, error, nanos, change) -> {
            if (error != null && change > 0 && caller.mind() != null) gm.minds().failed(caller.mind(), change, method);
        });
        gm.status().waiting(p -> gm.minds().host().waiting(p));
        gm.minds().told(new Minds.Told() {
            @Override
            public void taken(UUID person) {
                gm.server().execute(() -> gm.inbox().taken(gm.minds().hostAgent(), person));
            }

            @Override
            public void acked(UUID person) {
                gm.server().execute(() -> gm.status().end(person, false));
            }

            @Override
            public void unanswered(UUID person) {
                gm.server().execute(() -> {
                    var p = Logins.player(gm.server(), person);
                    gm.status().end(person, true);
                    if (p != null) GmMessages.tell(p, "almighty.gm.unanswered");
                });
            }

            @Override
            public void unheard(UUID person) {
                gm.server().execute(() -> {
                    var p = Logins.player(gm.server(), person);
                    gm.status().end(person, true);
                    if (p != null) GmMessages.tell(p, "almighty.gm.unheard");
                });
            }
        });
        // Every stop is an event (the stream's stop event, from which the host interrupts the minds):
        // type stop on system, one per stopped scope, whoever stopped it (a person's /gm stop is also their gm_stop line
        // on player/<p>; a mind's or the owner's scope.stop only this).
        gm.scopes().onStopped((path, person, by, removed) -> {
            JsonObject d = new JsonObject();
            d.addProperty("scope", path);
            if (person != null) d.addProperty("person", person.toString());
            if (by != null) d.addProperty("by", by);
            d.add("removed", removed);
            gm.streams().append("system", Streams.Source.SERVER, GmServer.typed("stop", d));
            // Each mind whose tree it was in reads a stop item, and its fence holds until the host confirms.
            gm.minds().stopped(path, person, by, stopText(path, by, removed));
        });
        // The owner's role for the game master (roles/<host agent>.md, else the Companion) reaches each companion's brief.
        gm.minds().role(() -> GmRoles.text(gm.files().dir(), gm.minds().hostAgent()));
    }

    /** A mind's call with effects begins for the delivery it serves, in {@code change} ({@code audit/CallChanges}). */
    public static void began(GmServer gm, Caller caller, String method, JsonObject params, String delivery, Journal.Change change) {
        if (delivery == null || caller.mind() == null || caller.standing()) return;
        // Lines passed over are no work for the person, whose newest line this would count as served.
        if (method.equals("say") && !params.has("deliveries")) return;
        String summary = JsonFields.string(params, Summary.PARAM);
        gm.minds().began(caller.mind(), delivery, change.id, method, method + (summary != null ? ": " + summary : "") + " (change " + change.id + ")",
                new Mind.Run() {
                    @Override
                    public boolean over() {
                        return change.over();
                    }

                    @Override
                    public java.util.Collection<Long> jobs() {
                        return change.jobs;
                    }
                });
    }

    /** What a stop turned off, in words (the stop line a mind reads): the scope and each kind's removed ids. */
    static String stopText(String path, String by, JsonObject removed) {
        StringBuilder out = new StringBuilder("Scope ").append(path).append(" was stopped");
        if (by != null) out.append(" by ").append(by);
        out.append(": nothing more happens in it (new calls with effects there are refused until this stop is read; a short"
                + " reply to whoever stopped it still goes).");
        if (removed.isEmpty()) return out.append(" Nothing was running in it.").toString();
        out.append(" Turned off:");
        for (var e : removed.entrySet()) {
            List<String> ids = new ArrayList<>();
            e.getValue().getAsJsonArray().forEach(x -> ids.add(x.getAsString()));
            out.append(' ').append(e.getKey()).append(' ').append(String.join(", ", ids)).append(';');
        }
        out.setLength(out.length() - 1);
        return out.append(". What it changed stays until scope undo.").toString();
    }
}
