"""The owner's spend cap: dollars over a sliding hour, from each model call's reported cost. Over it the runner starts
no model turn and tells the server (`requests.limit {reached, reason: budget}`), which answers the players itself."""
import collections
import time


class Budget:
    WINDOW = 3600.0

    def __init__(self, per_hour, clock=time.time):
        self.per_hour, self.clock = per_hour, clock
        self.spent = collections.deque()   # (time, dollars)
        self.total = 0.0

    def add(self, dollars):
        if dollars and dollars > 0:
            self.spent.append((self.clock(), dollars))
            self.total += dollars

    def last_hour(self):
        now = self.clock()
        while self.spent and now - self.spent[0][0] > self.WINDOW:
            self.spent.popleft()
        return sum(d for _, d in self.spent)

    def reached(self):
        return self.per_hour > 0 and self.last_hour() >= self.per_hour
