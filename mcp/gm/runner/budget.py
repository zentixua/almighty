"""The owner's spend cap: dollars over a sliding hour, from each model call's reported cost. Over it the runner starts
no model turn and tells the server (`requests.limit {reached, reason: budget}`), which answers the players itself.

With `ledger` set (runner.toml), every model call is also one JSON line there: when, lane, player, request, dollars,
tokens and time, so the owner (or tools/loadtest) can see what each kind of request costs."""
import collections
import json
import time


class Budget:
    WINDOW = 3600.0

    def __init__(self, per_hour, clock=time.time, ledger=None):
        self.per_hour, self.clock = per_hour, clock
        self.spent = collections.deque()   # (time, dollars)
        self.total = 0.0
        self.ledger = ledger               # a path, or None
        self.tripped_at = None             # (time, dollars in the last hour) when the cap was first reached
        self.over = False
        # G20: what the agent's other runners spent in the last hour, as the server summed it (their reports), and when.
        self.others, self.others_at = 0.0, None

    def restore(self):
        """Rebuilds the sliding hour from the ledger after a restart (E7.4): a restart never resets the owner's cap."""
        if not self.ledger:
            return 0
        now, n = self.clock(), 0
        try:
            with open(self.ledger) as f:
                for line in f:
                    try:
                        d = json.loads(line)
                    except ValueError:
                        continue   # a line cut by a crash
                    t, cost = d.get("t"), d.get("cost") or 0
                    if isinstance(t, (int, float)) and cost > 0 and now - t <= self.WINDOW:
                        self.spent.append((t, cost))
                        self.total += cost
                        n += 1
        except OSError:
            return 0
        return n

    def add(self, dollars, **info):
        if dollars and dollars > 0:
            self.spent.append((self.clock(), dollars))
            self.total += dollars
        if self.ledger and info:
            line = dict(t=round(self.clock(), 3), cost=round(dollars or 0.0, 6), **info)
            try:
                with open(self.ledger, "a") as f:
                    f.write(json.dumps(line, ensure_ascii=False) + "\n")
            except OSError:
                pass   # the ledger is a record, never a reason to fail a turn

    def last_hour(self):
        now = self.clock()
        while self.spent and now - self.spent[0][0] > self.WINDOW:
            self.spent.popleft()
        return sum(d for _, d in self.spent)

    OTHERS_FOR = 180.0

    def shared(self, agent_last_hour, mine):
        """G20: the server's sum for this agent (every runner's report) less this runner's own: the budget is the
        agent's, so several runners stop together. Forgotten after OTHERS_FOR seconds without a new sum."""
        self.others = max(0.0, (agent_last_hour or 0.0) - (mine or 0.0))
        self.others_at = self.clock()

    def last_hour_all(self):
        others = self.others if self.others_at is not None and self.clock() - self.others_at <= self.OTHERS_FOR else 0.0
        return self.last_hour() + others

    def reached(self):
        if self.per_hour <= 0:
            return False
        spent = self.last_hour_all()
        over = spent >= self.per_hour
        if over != self.over:   # each crossing once, both ways, in the ledger
            self.over = over
            if over and self.tripped_at is None:
                self.tripped_at = (self.clock(), spent)
            self.add(0.0, event="budget_reached" if over else "budget_free", spent_last_hour=round(spent, 4),
                     per_hour=self.per_hour)
        return over
