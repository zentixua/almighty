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
    # Live front processes at once (≈ 250 MB each); past it the least recently used idle one is suspended.
    max_live: int = 24
    # Model turns at once (front and master); past it the runner takes no new request and the server says so.
    max_workers: int = 32
    # Process starts at once (the study's E-50: 50 starts together timed out "initialize" on two cores).
    max_starts: int = 4
    # Consolidations at once, and a lane of their own for ones that may carry an agreement for someone else.
    consolidators: int = 3
    urgent_consolidators: int = 2
    # A second cheap model call (the consolidator's lane) over every agreement for others before it is written: what it
    # keeps stays the player's own (spike Q11). Off by default; the mod itself only keeps a secret request's (rule 0).
    agreement_gate: bool = False
    # The owner's spend cap in US dollars per sliding hour (0: none). Reached: no model turn, the server answers.
    budget_per_hour: float = 0.0
    # Credentials come as Claude Code takes them (model_env): the environment, or one of these files (mode 600):
    # an API key (API credits) or a token from `claude setup-token` (the owner's Claude subscription).
    api_key_file: str = ""
    oauth_token_file: str = ""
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
    # The worker name the runner gives the bridge (X4's per-worker rate limit counts it apart; G20: the server sums the
    # agent's spend per worker, so two runners must not share one). Empty: "runner-" and a short hash of this host and
    # state_dir, the same across restarts and different for each runner.
    worker: str = ""
    # A JSON-lines file of every model call's cost, tokens and time (lane, player, request); empty: none.
    ledger: str = ""
    # How the front lane keeps conversations (E8.2, ADR-10): "stateless", the default since E8.3 (each request on one
    # of `pool` warm processes, cleared between requests, the mod's `context` its only memory: processes = the pool,
    # not the players talking), or "kept" (a session per conversation, suspended when idle). Spike Q4.2: same cost and
    # recall at 10 players with half the memory; E8.1: no recall gap on long conversations, a follow-up, the next day. `pool`: "auto" (from free memory, about 220 MB a process, within max_live
    # less a reserve for masters and consolidations) or a number.
    session_mode: str = "stateless"
    # The front and master system prompt (E7.4): "preset" appends the mod's base to Claude Code's own (the measured
    # setup), "plain" is the base alone as the whole system prompt (spike Q7, tools off: same behaviour, ~10% fewer
    # prefix tokens). The consolidator is always plain.
    system_prompt: str = "preset"
    # E8.7, the workshop (VISION principle 9: any harness with all of its own tools): "none" (only Almighty's tools, the
    # default) or "workshop": each session also gets Claude Code's file and shell tools, inside Claude Code's sandbox in
    # dontAsk mode (never bypassPermissions, which turns the sandbox's network allow list off), working in a folder of
    # its own; run the runner inside the hardened unit too (almighty-gm-workshop.service). What it makes enters the
    # world only through Almighty's levers.
    tools: str = "none"
    # Domains a workshop session's commands may reach (the sandbox's allow list); none by default.
    workshop_domains: tuple = ()
    # More paths a workshop session may neither read nor write (the Minecraft server's directory, other services).
    workshop_deny: tuple = ()
    pool: str | int = "auto"
    # Allow state_dir on a network or FUSE filesystem (refused by default: see network_fs).
    allow_network_state_dir: bool = False

    @property
    def rpc(self):
        return self.url.rstrip("/") + "/rpc"

    @property
    def mcp(self):
        return self.url.rstrip("/") + "/mcp"


LANES = ("front", "master", "consolidator")


def load(path=None, env=None):
    """Settings from a TOML file (missing file: defaults). Unknown keys are refused with their name, so a typo never
    silently runs the default."""
    env = os.environ if env is None else env
    data = {}
    if path and os.path.exists(path):
        with open(path, "rb") as f:
            data = tomllib.load(f)
    fields = {f.name for f in dataclasses.fields(Settings)}
    if "auth" in data:
        raise ValueError("runner.toml: auth is gone (01.12.2026): delete the line; the sessions use Claude Code's own "
                         "credentials (ANTHROPIC_API_KEY, CLAUDE_CODE_OAUTH_TOKEN from `claude setup-token`, or "
                         "api_key_file / oauth_token_file); README, \"Credentials\"")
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
        elif k in ("workshop_domains", "workshop_deny"):
            if not isinstance(v, list) or not all(isinstance(x, str) for x in v):
                raise ValueError(f"runner.toml: {k} is a list of strings")
            kw[k] = tuple(v)
        else:
            kw[k] = v
    s = Settings(**kw)
    # E8.3: the pool is the default, but a config written for kept sessions with max_live = 1 keeps working in kept mode.
    if "session_mode" not in data and s.max_live < 2:
        s = dataclasses.replace(s, session_mode="kept")
    if s.api_key_file and s.oauth_token_file:
        raise ValueError("runner.toml: api_key_file or oauth_token_file, not both")
    for lane in LANES:
        if getattr(s, lane).effort not in ("low", "medium", "high", "xhigh", "max"):
            raise ValueError(f"runner.toml: [{lane}] effort is low, medium, high, xhigh or max")
    if s.tools not in ("none", "workshop"):
        raise ValueError("runner.toml: tools is none or workshop")
    if s.tools == "workshop" and not s.workshop_deny:
        raise ValueError("runner.toml: tools = \"workshop\" needs workshop_deny with at least the Minecraft server's directory")
    if s.system_prompt not in ("preset", "plain"):
        raise ValueError("runner.toml: system_prompt is preset or plain")
    if s.session_mode not in ("kept", "stateless"):
        raise ValueError("runner.toml: session_mode is kept or stateless")
    if s.session_mode == "stateless" and s.max_live < 2:
        raise ValueError("runner.toml: stateless mode needs max_live of at least 2 (the pool and a master or consolidation)")
    if s.pool != "auto" and not (isinstance(s.pool, int) and not isinstance(s.pool, bool) and s.pool >= 1):
        raise ValueError("runner.toml: pool is \"auto\" or a number of processes (at least 1)")
    if not isinstance(s.agreement_gate, bool):
        raise ValueError("runner.toml: agreement_gate is true or false")
    if s.max_live < 1 or s.max_workers < 1 or s.max_starts < 1 or s.consolidators < 1:
        raise ValueError("runner.toml: max_live, max_workers, max_starts and consolidators are at least 1")
    if env.get("ALMIGHTY_URL"):
        s = dataclasses.replace(s, url=env["ALMIGHTY_URL"])
    if not s.state_dir:
        s = dataclasses.replace(s, state_dir=os.path.join(os.path.expanduser("~"), ".local", "state", "almighty-runner"))
    if not s.worker:
        s = dataclasses.replace(s, worker=default_worker(s.state_dir))
    return s


def default_worker(state_dir, host=None):
    """A worker name stable across restarts (the same host and state_dir) and distinct between runners (G20 review)."""
    import hashlib
    import socket
    key = f"{host or socket.gethostname()}|{os.path.abspath(os.path.expanduser(state_dir))}"
    return "runner-" + hashlib.sha1(key.encode()).hexdigest()[:8]


# One warm model process, measured (spike Q4.1: about 200 MB RSS, 125-200 MB PSS; the load tests saw up to 238 MB).
PROCESS_MB = 220


def reserve(s):
    """Slots of max_live kept for masters and urgent consolidations when the pool is sized automatically."""
    return min(s.max_live - 1, 1 + s.urgent_consolidators)


def pool_size(s, mem_available_mb=None):
    """The stateless pool's size: the owner's number, or from free memory (70% of it at PROCESS_MB a process), never
    more than max_live less the reserve (else masters and consolidations would wait forever for a slot), at least 1."""
    if s.pool != "auto":
        return max(1, min(int(s.pool), s.max_live - reserve(s)))
    if mem_available_mb is None:
        mem_available_mb = available_mb()
    by_ram = int(mem_available_mb * 0.7 // PROCESS_MB) if mem_available_mb else s.max_live
    return max(1, min(by_ram, s.max_live - reserve(s)))


def available_mb():
    """MemAvailable from /proc/meminfo in MB, or None where it cannot be read."""
    try:
        with open("/proc/meminfo") as f:
            for line in f:
                if line.startswith("MemAvailable:"):
                    return int(line.split()[1]) // 1024
    except OSError:
        pass
    return None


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


# Claude Code's own credential and provider variables (its authentication docs): every model session authenticates
# exactly as Claude Code would where the runner runs, so the owner chooses there whether API credits or a Claude
# subscription serve the GM (Artem, 01.12.2026). ANTHROPIC_* (API key, gateway token, base URL) pass as they are.
AUTH_VARS = ("CLAUDE_CODE_OAUTH_TOKEN",)
# Provider selection and its auth switches, whatever providers a Claude Code version adds (CLAUDE_CODE_USE_<P>,
# CLAUDE_CODE_SKIP_<P>_AUTH).
AUTH_PREFIXES = ("CLAUDE_CODE_USE_", "CLAUDE_CODE_SKIP_")


def _auth_var(k):
    return k in AUTH_VARS or k.startswith(AUTH_PREFIXES)


def _on(v):
    return bool(v) and v.strip().lower() not in ("0", "false", "no", "off")


def _secret_file(path, what):
    st = os.stat(path)
    if st.st_mode & 0o077:
        raise ValueError(f"runner.toml: {what} {path} is readable by others: chmod 600 it")
    with open(path) as f:
        value = f.read().strip()
    if not value:
        raise ValueError(f"runner.toml: {what} {path} is empty")
    return value


def model_env(s, env=None):
    """The environment for model processes. The runner's own Claude Code variables (a session it runs inside, its
    config directory) never leak into them; Claude Code's credential and provider variables do (AUTH_VARS), and
    api_key_file or oauth_token_file sets ANTHROPIC_API_KEY or CLAUDE_CODE_OAUTH_TOKEN. Each player's session has its
    own config directory (sessions.cfg), so a `claude login` stored in the user's ~/.claude is not seen there: a
    subscription reaches the sessions as a `claude setup-token` token."""
    env = dict(os.environ if env is None else env)
    clean = {k: v for k, v in env.items()
             if _auth_var(k) or (not k.startswith("CLAUDE") and k != "CLAUDECODE")}
    # Every MCP tool upfront, never deferred behind tool search: the GM has 14 tools and uses most of them.
    clean["ENABLE_TOOL_SEARCH"] = "false"
    if s.api_key_file:
        clean["ANTHROPIC_API_KEY"] = _secret_file(s.api_key_file, "api_key_file")
        clean.pop("CLAUDE_CODE_OAUTH_TOKEN", None)
    elif s.oauth_token_file:
        clean["CLAUDE_CODE_OAUTH_TOKEN"] = _secret_file(s.oauth_token_file, "oauth_token_file")
        clean.pop("ANTHROPIC_API_KEY", None)
    return clean


def auth_source(env):
    """Which credential Claude Code will use in the sessions, in its own order of precedence (cloud providers, then
    ANTHROPIC_AUTH_TOKEN, ANTHROPIC_API_KEY, CLAUDE_CODE_OAUTH_TOKEN, a named Anthropic profile); never the secret itself. None: nothing in
    the environment, so the sessions find no login of their own unless the host provides one some other way."""
    for var, name in (("CLAUDE_CODE_USE_BEDROCK", "Amazon Bedrock"), ("CLAUDE_CODE_USE_VERTEX", "Google Vertex AI"),
                      ("CLAUDE_CODE_USE_FOUNDRY", "Microsoft Foundry")):
        if _on(env.get(var)):
            return name
    other = sorted(k for k in env if k.startswith("CLAUDE_CODE_USE_") and _on(env[k]))
    if other:
        return f"cloud provider ({other[0]})"
    if env.get("ANTHROPIC_AUTH_TOKEN"):
        return "gateway token (ANTHROPIC_AUTH_TOKEN)"
    if env.get("ANTHROPIC_API_KEY"):
        return "API credits (ANTHROPIC_API_KEY)"
    if env.get("CLAUDE_CODE_OAUTH_TOKEN"):
        return "Claude subscription (CLAUDE_CODE_OAUTH_TOKEN)"
    if env.get("ANTHROPIC_PROFILE"):
        return "Anthropic profile (ANTHROPIC_PROFILE)"
    return None
