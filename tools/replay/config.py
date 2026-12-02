"""Where the replay finds its trial server, bridge, simulated players and output. Every value has an environment
override, so two replays can run side by side on one machine (different ports and directories)."""
import os

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
# The trial server's directory (NeoForge dedicated server with the Almighty jar in mods/).
SRV = os.path.expanduser(os.environ.get("REPLAY_SRV", "~/srv"))
# The tmux session the server console runs in (the replay types console commands there).
TMUX = os.environ.get("REPLAY_TMUX", "mc")
MC_PORT = int(os.environ.get("REPLAY_MC_PORT", "25565"))
BRIDGE = os.environ.get("REPLAY_BRIDGE", "http://127.0.0.1:25650")
BOTS = os.environ.get("REPLAY_BOTS", "http://127.0.0.1:25700")
# Raw runs, grades and tables.
OUT = os.path.expanduser(os.environ.get("REPLAY_OUT", os.path.join(os.environ.get("TMPDIR", "/tmp"), "replay")))
# What the mod ships as the runner's byte-stable prefix: the base, then the default role (ADR-9, knowledge/Base;
# the almighty:game_master note). REPLAY_CHARACTER replaces both with one file (an arm under test).
GM_DIR = os.path.join(REPO, "src/main/resources/data/almighty/almighty/gm")
CHARACTER = os.environ.get("REPLAY_CHARACTER")
# The GM's role template (the role axis, G21): companion, chaos, helper, story or host (roles/<role>.md).
ROLE = os.environ.get("REPLAY_ROLE", "companion")
if not os.path.isfile(os.path.join(REPO, "src/main/resources/data/almighty/almighty/roles", ROLE + ".md")):
    raise SystemExit(f"REPLAY_ROLE={ROLE}: no roles/{ROLE}.md (companion, chaos, helper, story, host)")


def character_text():
    if CHARACTER:
        return open(CHARACTER, encoding="utf-8").read()
    base = open(os.path.join(GM_DIR, "base.md"), encoding="utf-8").read().strip()
    role = open(os.path.join(GM_DIR, "..", "roles", ROLE + ".md"), encoding="utf-8").read().strip()
    return base + "\n\n" + role + "\n"
