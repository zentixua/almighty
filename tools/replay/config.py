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
# The character the mod ships (the runner's byte-stable prefix).
CHARACTER = os.environ.get("REPLAY_CHARACTER", os.path.join(REPO, "src/main/resources/data/almighty/almighty/gm/character.md"))
