package ua.zentix.almighty.world;

import com.google.gson.JsonObject;
import ua.zentix.almighty.work.Budget;
import ua.zentix.almighty.work.Job;

/** Wait for a prepared area ({@code area.prepare}) to become ready; the area has its own lifetime and is not retained by the job. */
public final class PrepareJob extends Job {
    private final Areas.Lease lease;

    public PrepareJob(Areas.Lease lease) {
        super("prepare");
        this.lease = lease;
    }

    /** It loads nothing itself. */
    @Override
    protected boolean working() {
        return false;
    }

    @Override
    protected void step(Budget budget) {
        if (lease.released()) fail("Area #" + lease.id() + " was released before it loaded");
        else if (lease.isReady()) finish();
        else if (lease.refusal() != null) fail(lease.refusal());
    }

    @Override
    protected void release() {}

    @Override
    protected void details(JsonObject out) {
        out.add("area", lease.describe());
    }
}
