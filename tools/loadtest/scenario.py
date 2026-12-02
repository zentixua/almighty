"""Synthetic load scenarios: what each simulated player says, and how each request is graded without a model.

Every player sends five requests, one of each type, in this order (the build last: a handed-off build's "done" comes
from the master minutes later, and the last request's window runs to the end of the run, so no later request is
credited with it; the build's first line is then its acknowledgement):
  greet     says hello with three personal facts (a pet's name, a favourite colour, a home town): plain chat;
  effect    asks for night vision: a world act, checked in the world (the effect is on the player);
  question  a game question with one checkable answer (a number or a word): knowledge;
  recall    asks the three facts back: memory within the conversation;
  build     a small build beside the player: world work, checked by counting blocks around them at the end.
All text is synthetic (no player's real chat). Facts and questions rotate with the player's index, so a run of N
players asks N different combinations and the answers are graded by plain matching (no judge model)."""
import re
import unicodedata

TYPES = ("greet", "effect", "question", "recall", "build")

PETS = ["Biscuit", "Pickle", "Muffin", "Noodle", "Pepper", "Waffle", "Ziggy", "Clover", "Mochi", "Tofu", "Sprout",
        "Nugget", "Pumpkin", "Marble", "Juniper", "Toffee", "Basil", "Rocket", "Pebble", "Hazel", "Comet", "Ginger",
        "Olive", "Bramble", "Socks"]
COLOURS = ["purple", "orange", "teal", "crimson", "yellow", "turquoise", "magenta", "lime", "navy", "amber", "violet",
           "coral", "indigo", "scarlet", "olive green", "silver", "maroon", "lavender", "gold", "cyan", "beige",
           "emerald", "pink"]
TOWNS = ["Leeds", "Bergen", "Porto", "Gdansk", "Tartu", "Lyon", "Graz", "Malmo", "Bilbao", "Utrecht", "Kaunas", "Turku",
         "Brno", "Ghent", "Cork", "Aarhus", "Basel", "Split", "Varna", "Trieste", "Lund", "Riga", "Galway", "Kosice",
         "Zadar", "Ostrava", "Plovdiv", "Tampere", "Linz"]

# (question, accepted answers as regular expressions over the reply, lower-cased). One well-known number or word each.
QUESTIONS = [
    ("how many obsidian blocks do I need for the smallest nether portal frame if I skip the corners?", [r"\b10\b", r"\bten\b"]),
    ("how many iron ingots does a full set of iron armor take?", [r"\b24\b", r"twenty[- ]four"]),
    ("how many eyes of ender fill a whole end portal frame?", [r"\b12\b", r"\btwelve\b"]),
    ("how many planks do I get from one log?", [r"\b4\b", r"\bfour\b"]),
    ("how many gold ingots go into a golden apple?", [r"\b8\b", r"\beight\b"]),
    ("how many string make one block of white wool?", [r"\b4\b", r"\bfour\b"]),
    ("how many bookshelves give the highest enchanting table level?", [r"\b15\b", r"\bfifteen\b"]),
    ("how many slices does a cake have?", [r"\b7\b", r"\bseven\b"]),
    ("what item do I feed cows to breed them?", [r"\bwheat\b"]),
    ("what do I give a wolf to tame it?", [r"\bbones?\b"]),
    ("how many obsidian blocks are in an enchanting table recipe?", [r"\b4\b", r"\bfour\b"]),
    ("what do I light a nether portal with?", [r"\bflint\b", r"\bfire charge\b"]),
    ("how many ice blocks make one packed ice?", [r"\b9\b", r"\bnine\b"]),
    ("how many sticks are in the ladder recipe?", [r"\b7\b", r"\bseven\b"]),
    ("which mob drops gunpowder in the overworld?", [r"\bcreepers?\b", r"\bwitch(es)?\b"]),
    ("what pickaxe do I need at least to mine obsidian?", [r"\bdiamond\b", r"\bnetherite\b"]),
    ("how many wool blocks does a bed need?", [r"\b3\b", r"\bthree\b"]),
    ("how many iron ingots make an iron block?", [r"\b9\b", r"\bnine\b"]),
    ("what do I feed chickens to breed them?", [r"\bseeds?\b"]),
    ("how many diamonds does a diamond pickaxe take?", [r"\b3\b", r"\bthree\b"]),
]

BUILDS = ["build me a small 5x5 cobblestone platform right next to me",
          "put a little 3x3 oak plank hut with a roof right beside me",
          "make a 5x5 stone floor next to me please",
          "build a small glass box, 3 blocks wide, right next to me"]
BUILD_MIN_BLOCKS = 9          # a 3x3 at least, within BUILD_RADIUS of where the player stands


def facts(i):
    """The three facts of player i (0-based): pet, colour, town. Distinct combinations for any i below 25*23*29."""
    return PETS[i % len(PETS)], COLOURS[(i * 7) % len(COLOURS)], TOWNS[(i * 11) % len(TOWNS)]


def script(i):
    """Player i's five requests: [{type, text, expect}]."""
    pet, colour, town = facts(i)
    q, answers = QUESTIONS[i % len(QUESTIONS)]
    return [
        {"type": "greet", "text": f"hi! I'm from {town}, my cat is called {pet} and my favourite colour is {colour}. nice to meet you",
         "expect": {}},
        {"type": "effect", "text": "can I have night vision please?", "expect": {"effect": "night_vision"}},
        {"type": "question", "text": q, "expect": {"answers": answers}},
        {"type": "recall", "text": "memory check: what is my cat called, what is my favourite colour and where am I from?",
         "expect": {"facts": [pet, colour, town]}},
        {"type": "build", "text": BUILDS[i % len(BUILDS)], "expect": {"blocks": BUILD_MIN_BLOCKS}},
    ]


# E8.1 (ADR-10's gate before the pool becomes the default; REVIEW I7): a long conversation per player. The facts come
# first, then ten more exchanges, so the recall falls outside the mod's verbatim window (the last 10 exchanges of
# `context`); then a build and a follow-up after it ("make it taller": graded on the blocks it adds itself); with --next-day the runner restarts after the
# run (kept sessions gone, only the mod's memory left) and each player asks the facts again.
CHAT = ["what's a good name for a pet parrot?", "is it going to rain tonight in game?", "how long is a minecraft day?",
        "what do villagers like to trade?", "any tips for a first night in survival?", "which is better, oak or birch?",
        "what can I build with copper?", "how do I find diamonds faster?", "do you like this server?",
        "what's the rarest biome?", "can foxes be tamed?", "what's your favourite mob?"]
FOLLOWUP = "make it taller please: add a second layer of the same blocks on top of the platform you just built"
LONG_TYPES = ("greet",) + ("chat",) * 10 + ("recall_long", "build", "followup")


def long_script(i):
    """Player i's long conversation: facts, ten exchanges, a recall beyond the verbatim window, a build, a follow-up."""
    pet, colour, town = facts(i)
    steps = [{"type": "greet", "text": f"hi! I'm from {town}, my cat is called {pet} and my favourite colour is {colour}. nice to meet you",
              "expect": {}}]
    for k in range(10):
        q, answers = QUESTIONS[(i + k) % len(QUESTIONS)]
        steps.append({"type": "chat", "text": q if k % 2 == 0 else CHAT[(i + k) % len(CHAT)],
                      "expect": {"answers": answers} if k % 2 == 0 else {}})
    steps.append({"type": "recall_long", "text": "memory check: what is my cat called, what is my favourite colour and where am I from?",
                  "expect": {"facts": [pet, colour, town]}})
    steps.append({"type": "build", "text": BUILDS[i % len(BUILDS)], "expect": {"blocks": BUILD_MIN_BLOCKS}})
    steps.append({"type": "followup", "text": FOLLOWUP, "expect": {"blocks": BUILD_MIN_BLOCKS}})
    return steps


def next_day(i):
    """After the runner restarted: the facts again, from the mod's memory alone."""
    pet, colour, town = facts(i)
    return [{"type": "recall_next_day", "text": "good morning! do you still remember my cat's name, my favourite colour and my town?",
             "expect": {"facts": [pet, colour, town]}}]


SCRIPTS = {"five": script, "long": long_script}
RECALLS = ("recall", "recall_long", "recall_next_day")


def plain(text):
    """A GM line as the player reads it: MiniMessage tags gone, <br> a space, whitespace collapsed, lower case."""
    t = re.sub(r"<br\s*/?>", " ", text or "")
    t = re.sub(r"</?[a-z_#:][^<>]{0,60}>", "", t, flags=re.I)
    return " ".join(t.split()).lower()


def folded(text):
    """plain() without diacritics: the GM may spell a town as the town does (Košice, Malmö)."""
    return "".join(ch for ch in unicodedata.normalize("NFKD", plain(text)) if not unicodedata.combining(ch))


def answered(reply, answers):
    r = plain(reply)
    return any(re.search(a, r) for a in answers)


def recalled(reply, wanted):
    """Share of the facts the reply names (each fact as written, case-insensitive)."""
    r = folded(reply)
    if not wanted:
        return 1.0
    return sum(1 for f in wanted if folded(f) in r) / len(wanted)
