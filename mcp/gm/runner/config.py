"""The owner's settings for the runner (`runner.toml`, TOML like the mod's own config; Python's tomllib reads it).

Every setting has a default, so an empty file (or none) runs the measured design: front Sonnet 5.5 low, master Opus 5.5
medium, consolidator Haiku 5.5 low, 24 live conversations, 4 process starts at once (the memory study's E″)."""
import dataclasses
import os
import tomllib


@dataclasses.dataclass(frozen=True)
class Lane:
    model: str
    effort: str


@dataclasses.dataclass(frozen=True)
class Settings:
    # Where the mod's bridge listens and which agent token the runner uses (the mod writes config/almighty/token).
    url: str = "http://127.0.0.1:25650"
    token_file: str = ""
    # Lanes: the front talks with one player per kept session; the master does long work; the consolidator writes
    # each player's observation log and agreements off the reply path.
    front: Lane = Lane("claude-sonnet-5-5", "low")
    master: Lane = Lane("claude-opus-5-5", "medium")
    consolidator: Lane = Lane("claude-haiku-5-5", "low")
    # cli: one Claude Code process per conversation (the Agent SDK); api: the Messages API from this process, a
    # conversation is its message list (api.py). A subscription needs cli.
    backend: str = "cli"
    # Live conversations at once; past it the least recently used idle one is suspended. cli: processes (≈ 200 MB
    # each, X7); api: message lists in memory (kilobytes; `api_bytes` in the state line). Default by backend (API_DEFAULTS).
    max_live: int = 24
    # Model turns at once (front and master); past it the runner takes no new request and the server says so.
    max_workers: int = 32
    # Process starts at once (the study's E-50: 50 starts together timed out "initialize" on two cores).
    max_starts: int = 4
    # Consolidations at once, and a lane of their own for ones that may carry an agreement for someone else.
    consolidators: int = 3
    urgent_consolidators: int = 2
    # The owner's spend cap in US dollars per sliding hour (0: none). Reached: no model turn, the server answers.
    budget_per_hour: float = 0.0
    # api_key (ANTHROPIC_API_KEY or api_key_file) or subscription (the owner's own Claude login: their own server only).
    auth: str = "api_key"
    api_key_file: str = ""
    # Seconds: a live session idle this long is suspended (no process; resumed by id); a gap this long starts anew.
    idle_suspend: int = 90
    new_conversation_after: int = 600
    # Context tokens of a kept session past which the next message starts a new session from the mod's memory.
    context_cap: int = 150_000
    # Turn time limits in seconds.
    front_timeout: int = 240
    master_timeout: int = 600
    # Where sessions keep their files (per-player Claude config directories, the cost ledger).
    state_dir: str = ""
    # GM processes are the kernel's first choice when memory runs out, never the Minecraft server (the study's D-50).
    oom_score_adj: int = 1000
    # The worker name the runner gives the bridge (X4's per-worker rate limit counts it apart).
    worker: str = "runner"
    # A JSON-lines file of every model call's cost, tokens and time (lane, player, request); empty: none.
    ledger: str = ""
    # Allow state_dir on a network or FUSE filesystem (refused by default: see network_fs).
    allow_network_state_dir: bool = False
    # api backend: the SDK's retries of 429, 529, other 5xx, connection errors and timeouts (exponential backoff), and
    # the seconds one API request may take.
    api_retries: int = 4
    api_timeout: int = 120
    # api backend: a policy decline on Sonnet 5.5 or Opus 5.5 is re-run on a fallback model inside the same call.
    fallbacks: bool = True
    # api backend: prices of models not in api.PRICES, {model = [input, output, cache read]} in USD per million tokens.
    prices: dict = dataclasses.field(default_factory=dict)

    @property
    def rpc(self):
        return self.url.rstrip("/") + "/rpc"

    @property
    def mcp(self):
        return self.url.rstrip("/") + "/mcp"


LANES = ("front", "master", "consolidator")
# Defaults that differ by backend (used when runner.toml leaves them out). api: a conversation costs kilobytes, not a
# process, so every player talking at once stays live (M7), and a turn holds no process, so more run at once.
API_DEFAULTS = {"max_live": 400, "max_workers": 64}


def load(path=None, env=None):
    """Settings from a TOML file (missing file: defaults). Unknown keys are refused with their name, so a typo never
    silently runs the default."""
    env = os.environ if env is None else env
    data = {}
    if path and os.path.exists(path):
        with open(path, "rb") as f:
            data = tomllib.load(f)
    fields = {f.name for f in dataclasses.fields(Settings)}
    unknown = sorted(set(data) - fields)
    if unknown:
        raise ValueError(f"runner.toml: unknown setting(s) {', '.join(unknown)}")
    kw = {}
    for k, v in data.items():
        if k in LANES:
            if not isinstance(v, dict) or set(v) - {"model", "effort"}:
                raise ValueError(f"runner.toml: [{k}] takes model and effort")
            base = getattr(Settings, k)
            kw[k] = Lane(v.get("model", base.model), v.get("effort", base.effort))
        elif k == "prices":
            if not isinstance(v, dict) or any(not isinstance(p, list) or len(p) != 3 for p in v.values()):
                raise ValueError("runner.toml: [prices] takes model = [input, output, cache read] (USD per million tokens)")
            kw[k] = {m: tuple(float(x) for x in p) for m, p in v.items()}
        else:
            kw[k] = v
    if kw.get("backend") == "api":
        for k, v in API_DEFAULTS.items():
            kw.setdefault(k, v)
    s = Settings(**kw)
    if s.auth not in ("api_key", "subscription"):
        raise ValueError("runner.toml: auth is api_key or subscription")
    if s.backend not in ("cli", "api"):
        raise ValueError("runner.toml: backend is cli or api")
    if s.backend == "api" and s.auth == "subscription":
        raise ValueError("runner.toml: a Claude subscription needs backend = \"cli\"; the api backend takes an API key")
    for lane in LANES:
        if getattr(s, lane).effort not in ("low", "medium", "high", "xhigh", "max"):
            raise ValueError(f"runner.toml: [{lane}] effort is low, medium, high, xhigh or max")
    if s.max_live < 1 or s.max_workers < 1 or s.max_starts < 1 or s.consolidators < 1:
        raise ValueError("runner.toml: max_live, max_workers, max_starts and consolidators are at least 1")
    if env.get("ALMIGHTY_URL"):
        s = dataclasses.replace(s, url=env["ALMIGHTY_URL"])
    if not s.state_dir:
        s = dataclasses.replace(s, state_dir=os.path.join(os.path.expanduser("~"), ".local", "state", "almighty-runner"))
    return s


NETWORK_FS = ("fuse", "nfs", "cifs", "smb", "9p", "sshfs", "afs", "ceph", "glusterfs")


def network_fs(path, mounts=None):
    """The filesystem type when `path` lies on a network or FUSE mount, else None (from /proc/mounts; the longest
    mount point that holds the path). Every model process keeps its Claude config there: on such a mount a process
    can hang in its exit flush and keep its memory for good (X7: 53 processes, 5.7 GB, config dirs on an rclone
    mount; neither SIGKILL nor reaping frees them)."""
    if mounts is None:
        try:
            with open("/proc/mounts") as f:
                mounts = f.read()
        except OSError:
            return None
    path = os.path.realpath(path)
    best, kind = "", None
    for line in mounts.splitlines():
        parts = line.split()
        if len(parts) < 3:
            continue
        point = parts[1].replace("\\040", " ")
        if (path == point or path.startswith(point.rstrip("/") + "/")) and len(point) > len(best):
            best, kind = point, parts[2]
    return kind if kind and any(kind == t or kind.startswith(t + ".") or kind.startswith(t) for t in NETWORK_FS) else None


def check_state_dir(s, mounts=None):
    """Refuse a state_dir on a network or FUSE filesystem unless the owner allows it."""
    kind = network_fs(s.state_dir, mounts)
    if kind and not s.allow_network_state_dir:
        raise ValueError(f"runner.toml: state_dir {s.state_dir} is on a {kind} filesystem; model processes keep their "
                         "config there and can hang on exit holding their memory. Use a local disk "
                         "(or allow_network_state_dir = true)")
    return kind


def token(s, env=None):
    """The agent's bearer token: ALMIGHTY_TOKEN, else the file in ALMIGHTY_TOKEN_FILE or token_file (never logged)."""
    env = os.environ if env is None else env
    if env.get("ALMIGHTY_TOKEN"):
        return env["ALMIGHTY_TOKEN"].strip()
    path = env.get("ALMIGHTY_TOKEN_FILE") or s.token_file
    if not path:
        raise ValueError("no token: set ALMIGHTY_TOKEN, ALMIGHTY_TOKEN_FILE or token_file (the server's config/almighty/token)")
    with open(path) as f:
        return f.read().strip()


def api_key(s, env=None):
    """The api backend's key: ANTHROPIC_API_KEY, else api_key_file, which must be the owner's alone (mode 600 or
    stricter). Never logged."""
    env = os.environ if env is None else env
    if env.get("ANTHROPIC_API_KEY"):
        return env["ANTHROPIC_API_KEY"].strip()
    if not s.api_key_file:
        raise ValueError("backend = api: set ANTHROPIC_API_KEY or api_key_file")
    try:
        mode = os.stat(s.api_key_file).st_mode & 0o777
    except OSError as e:
        raise ValueError(f"runner.toml: api_key_file {s.api_key_file}: {e.strerror}")
    if mode & 0o077:
        raise ValueError(f"runner.toml: api_key_file is readable by others (mode {mode:o}); chmod 600 it")
    with open(s.api_key_file) as f:
        key = f.read().strip()
    if not key:
        raise ValueError("runner.toml: api_key_file is empty")
    return key


def model_env(s, env=None):
    """The environment for model processes: the runner's own Claude Code variables never leak into them; with
    api_key the key comes from the environment or api_key_file; with subscription no key is passed, so the CLI uses
    the owner's own login (Anthropic's terms: a Max subscription only for the owner's own server)."""
    env = dict(os.environ if env is None else env)
    clean = {k: v for k, v in env.items() if not k.startswith("CLAUDE") and k != "CLAUDECODE"}
    # Every MCP tool upfront, never deferred behind tool search: the GM has 14 tools and uses most of them.
    clean["ENABLE_TOOL_SEARCH"] = "false"
    if s.auth == "subscription":
        clean.pop("ANTHROPIC_API_KEY", None)
    elif not clean.get("ANTHROPIC_API_KEY"):
        if not s.api_key_file:
            raise ValueError("auth = api_key: set ANTHROPIC_API_KEY or api_key_file")
        with open(s.api_key_file) as f:
            clean["ANTHROPIC_API_KEY"] = f.read().strip()
    return clean
