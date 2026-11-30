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

    def reached(self):
        if self.per_hour <= 0:
            return False
        spent = self.last_hour()
        over = spent >= self.per_hour
        if over != self.over:   # each crossing once, both ways, in the ledger
            self.over = over
            if over and self.tripped_at is None:
                self.tripped_at = (self.clock(), spent)
            self.add(0.0, event="budget_reached" if over else "budget_free", spent_last_hour=round(spent, 4),
                     per_hour=self.per_hour)
        return over
