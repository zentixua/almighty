package ua.zentix.almighty.documents;

import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.Confirmations;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.rules.Declarative;

import java.util.UUID;

/** Whom a call or a rule reads and writes the game masters' files for. */
public final class Asker {
    private final GmServer gm;

    public Asker(GmServer gm) {
        this.gm = gm;
    }

    /**
     * Who a {@code file} call is for its files' readers and writers: the mind or agent that made it (from the
     * request, never from parameters), the person its ticket names and whether that person is an owner. The console
     * and in-process calls are the server.
     */
    public FileAccess.Who of(Args a) throws RpcException {
        Caller c = a.caller();
        // An admin's or the console's yes lends the call their rights; the words stay whoever's who asked.
        String asker = null;
        var approved = Confirmations.running();
        if (approved != null && approved.kind == Confirmations.Kind.ADMIN) {
            asker = approved.requester == null ? "nobody (agent " + approved.caller.name() + ", unasked)"
                    : approved.requesterName + " (" + Nodes.role(approved.requester).id() + ")";
        }
        // A bot's press on the server's own button is made in-process for the bot: not the server's word, nor anybody's (ChatActions).
        boolean pressed = c.agent() == null && c.acts() != null && !c.acts().isEmpty();
        if (c.agent() == null && c.mind() == null && !pressed) {
            return asker == null ? FileAccess.Who.SERVER
                    : new FileAccess.Who(true, null, null, null, true, null, false, null, asker);
        }
        String person = null;
        UUID personId = null;
        boolean owner = false, own = false;
        if (c.requester() != null) {
            Gate.Rights r = gm.gate().rights(c, a.raw());
            if (r.ticket() != null) {
                person = r.ticket().name();
                personId = r.ticket().player();
                owner = r.owner();
                // The person's own click (its ticket the server minted for it), not a line a mind serves.
                own = gm.tickets().isOwn(r.ticket().id(), a.raw());
            }
        }
        return new FileAccess.Who(false, c.mind(), c.agent() == null ? null : c.agent().name(), person, owner,
                personId, own, gm.minds().identity(c.mind()), asker != null ? asker : gm.gate().as(c, a.raw()));
    }

    /** The same for a rule's creator: its mind or agent, and the person it was made for. */
    public FileAccess.Who of(Declarative.Creator c, boolean owner) {
        if (c.agent() == null) return FileAccess.Who.SERVER;
        return new FileAccess.Who(false, c.mind(), c.agent(), c.name(), owner, c.player(), false,
                gm.minds().identity(c.mind()), c.describe() + " (" + gm.gate().role(c.agent(), c.player(), c.mind()).id() + ")");
    }
}
