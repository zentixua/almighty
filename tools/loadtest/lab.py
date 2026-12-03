"""The load test against a server whose process someone else owns (scaling X8: a lab server under Crafty).

`loadtest.py prepare --external`, `loadtest.py check` and `loadtest.py run --external` use this module. Nothing here
starts, stops or edits the server: it reads the server directory (server.properties, config/almighty-common.toml,
config/almighty/policy.toml), writes only the load test's own agent tokens when they are missing, and finds the
server's process to charge it in host.jsonl. The pure parts (parsing, the live-port guard, the policy lines, the PID
lookup, the preflight verdicts) are unit-tested in tests/test_lab.py."""
import os
import secrets
import tomllib

LIVE_PORT = 25565            # the game's default port: on the lab host, the live server's
BRIDGE_PORT = 25650          # GmConfig's default bridge port
AGENTS = {"driver": ("owner", "owner"), "observer": ("guest", "guest")}   # name -> (ceiling, floor)
PROFILE = "survival-friends"  # what X7 measured: a new lab world is compared on the same profile
ROLES = ("guest", "member", "builder", "admin", "owner")


# ---- the server directory ----------------------------------------------------------------------------------------

def read_properties(text):
    """server.properties as a dict (Java properties: key=value or key:value, # and ! comments, backslash escapes)."""
    out = {}
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line[0] in "#!":
            continue
        k, v, i = [], None, 0
        while i < len(line):
            ch = line[i]
            if ch == "\\" and i + 1 < len(line):
                (v if v is not None else k).append(line[i + 1])
                i += 2
                continue
            if v is None and ch in "=:":
                v = []
            elif v is None:
                k.append(ch)
            else:
                v.append(ch)
            i += 1
        out["".join(k).strip()] = "".join(v or []).strip()
    return out


def connect_host(host):
    """Where to connect for a listening address: any-address and unset mean this host's loopback."""
    return "127.0.0.1" if host in ("", "0.0.0.0", "::", "[::]") else host


def endpoints(server_dir):
    """The game and bridge addresses of a server directory, as its own files set them (the mod's defaults otherwise)."""
    props = {}
    p = os.path.join(server_dir, "server.properties")
    if os.path.exists(p):
        with open(p, encoding="utf-8", errors="replace") as f:
            props = read_properties(f.read())
    bridge = {}
    c = os.path.join(server_dir, "config", "almighty-common.toml")
    if os.path.exists(c):
        with open(c, "rb") as f:
            bridge = tomllib.load(f).get("bridge") or {}
    tls = bool(bridge.get("tls_cert")) and bool(bridge.get("tls_key"))
    bhost = connect_host(str(bridge.get("host", "127.0.0.1")))
    bport = int(bridge.get("port", BRIDGE_PORT))
    return {"mc_host": connect_host(props.get("server-ip", "")), "mc_port": int(props.get("server-port") or LIVE_PORT),
            "online_mode": props.get("online-mode", "true").lower() != "false", "properties": bool(props),
            "bridge_port": bport, "bridge_url": f"{'https' if tls else 'http'}://{bhost}:{bport}", "tls": tls}


def port_guard(mc_port, i_know=False):
    """Refusal text when the game port is the live server's (25565), unless the owner said they know."""
    if mc_port == LIVE_PORT and not i_know:
        return (f"the game port is {LIVE_PORT}, the live server's: a load test logs in bots, clears plots and changes "
                "game rules there. Use the lab server's directory, or pass --i-know if this really is a test server.")
    return None


FAR = 50000   # --external plots nearer the origin than this need --force-near: the owner's builds may be there
MARKER = "loadtest.json"


def not_ours(d):
    """Why the non-external prepare and the fresh world may not write in d (None when they may): it must be new, empty,
    or carry the marker an earlier prepare wrote. A server someone else runs is never overwritten or reset."""
    if not os.path.exists(d) or not os.listdir(d) or os.path.exists(os.path.join(d, MARKER)):
        return None
    return (f"{d} is not a load-test server directory (no {MARKER} from an earlier prepare): prepare would overwrite "
            "its server.properties, policy and mods, and a run would delete its world. For a server someone else "
            "runs, use --external.")


def pid_mismatch(pid, server_dir, ps):
    """A warning when a given --server-pid does not run in the server directory (None when it does, or is unknown)."""
    if pid not in ps:
        return f"--server-pid {pid} is not a process this user can see"
    cwd = ps[pid][1]
    if cwd and os.path.realpath(cwd) != os.path.realpath(server_dir):
        return (f"--server-pid {pid} runs in {cwd}, not in {os.path.realpath(server_dir)} "
                "(fine in a container; otherwise the host monitor charges the wrong process)")
    return None


def token_path(server_dir, agent):
    return os.path.join(server_dir, "config", "almighty", "agents", f"{agent}.token")


def write_tokens(server_dir):
    """The driver's and observer's tokens (32 bytes in hex, mode 600), each only if missing: [(agent, path, created)].
    A kept token is made 600 too, and the agents directory 700 when this makes it (an existing one is the mod's and the
    owner's: the rig may run as another user than the server, and the server must still read it)."""
    agents = os.path.dirname(token_path(server_dir, "driver"))
    if not os.path.isdir(agents):
        os.makedirs(agents, mode=0o700)
        os.chmod(agents, 0o700)   # makedirs' mode is masked by the umask
    out = []
    for agent in AGENTS:
        tok = token_path(server_dir, agent)
        created = False
        try:
            fd = os.open(tok, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            os.write(fd, secrets.token_hex(32).encode())
            os.close(fd)
            created = True
        except FileExistsError:
            try:
                os.chmod(tok, 0o600)
            except PermissionError:
                pass   # not this user's file: the owner keeps it as it is
        out.append((agent, tok, created))
    return out


def read_policy(server_dir):
    p = os.path.join(server_dir, "config", "almighty", "policy.toml")
    if not os.path.exists(p):
        return None
    with open(p, "rb") as f:
        return tomllib.load(f)


def policy_needs(policy):
    """What policy.toml lacks for a load run: (top-level lines, agent tables), each a list of TOML lines.

    The bots are offline-mode players: with identity offline and preset friends they are verified members, whom the
    runner's gm (floor member on friends) hears, as in X7. driver: owner floor (setup commands, snapshots); observer:
    guest floor (hears everyone's messages for events.jsonl)."""
    policy = policy or {}
    top = []
    if policy.get("identity") != "offline":
        top.append('identity = "offline"')
    if policy.get("preset", "friends") != "friends":
        top.append('preset = "friends"')
    agents = policy.get("agents") or {}
    tables = []
    for name, (ceiling, floor) in AGENTS.items():
        t = agents.get(name) or {}
        if t.get("ceiling") != ceiling or t.get("floor") != floor:
            tables += ([""] if tables else []) + [f"[agents.{name}]", f'ceiling = "{ceiling}"', f'floor = "{floor}"']
    return top, tables


def instructions(server_dir, policy, ends):
    """The owner's part, in plain words: what to add to policy.toml and server.properties, then how to reload."""
    top, tables = policy_needs(policy)
    pol = os.path.join(server_dir, "config", "almighty", "policy.toml")
    lines = []
    if top or tables:
        lines.append(f"Add to {pol} (the load test never edits it):")
        if top:
            lines.append("  at the top, before the first [table] (replace the key if it is there):")
            lines += ["    " + x for x in top]
        if tables:
            lines.append("  at the end:")
            lines += ["    " + x if x else "" for x in tables]
    else:
        lines.append(f"{pol}: already has what the load test needs.")
    if ends.get("online_mode"):
        lines.append("In server.properties set online-mode=false (the bots are offline-mode players), then restart the server.")
    lines.append("For numbers comparable with X7 the world's <world>/almighty/world.toml should read:")
    lines += ['    profile = "survival-friends"', '    setup = "done"']
    lines.append("Then type at the server console (Crafty's terminal): /almighty reload"
                 "   (reloads policy.toml and the agent tokens)")
    return "\n".join(lines)


# ---- the server's process ----------------------------------------------------------------------------------------

def proc_table():
    """{pid: (ppid, cwd or None, cmdline)} of the host's processes this user may read."""
    out = {}
    for d in os.listdir("/proc"):
        if not d.isdigit():
            continue
        pid = int(d)
        try:
            with open(f"/proc/{pid}/stat") as f:
                st = f.read()
            ppid = int(st[st.rfind(")") + 2:].split()[1])
            with open(f"/proc/{pid}/cmdline", "rb") as f:
                cmd = f.read().replace(b"\0", b" ").decode(errors="replace").strip()
        except (OSError, IndexError, ValueError):
            continue
        try:
            cwd = os.readlink(f"/proc/{pid}/cwd")
        except OSError:
            cwd = None
        out[pid] = (ppid, cwd, cmd)
    return out


def find_server_pid(server_dir, ps):
    """The server's JVM: a java process whose working directory is the server directory; the topmost one when a java
    starts another. Returns (pid, None) or (None, why)."""
    want = os.path.realpath(server_dir)
    java = {pid for pid, (_, cwd, cmd) in ps.items()
            if cwd and os.path.realpath(cwd) == want and "java" in os.path.basename(cmd.split(" ", 1)[0])}
    tops = sorted(pid for pid in java if ps[pid][0] not in java)
    if len(tops) == 1:
        return tops[0], None
    if not tops:
        return None, (f"no java process runs in {want} (in a container its directory has another name): "
                      "pass --server-pid <the server JVM's pid>")
    return None, f"several java processes run in {want} ({', '.join(map(str, tops))}): pass --server-pid"


# ---- preflight -------------------------------------------------------------------------------------------------

def bot_role(preset, identity):
    """What an offline-mode bot is on the ladder: verified (identity offline) members on friends, else guests."""
    return "member" if identity == "offline" and preset == "friends" else "guest"


def need_mem_mb(players):
    """RAM the GM needs beside the server: about 250 MB per live session (runner README) and 1 GB for the rest."""
    return 1024 + 250 * players


def judge(f):
    """The preflight's verdicts from gathered facts: [(PASS|FAIL|WARN, what, detail)]. A missing fact fails."""
    out = []

    def say(ok, what, detail, warn=False):
        out.append(("PASS" if ok else "WARN" if warn else "FAIL", what, detail))

    g = port_guard(f.get("mc_port"), f.get("i_know"))
    say(g is None, "game port", f"{f.get('mc_port')}" + (f": {g}" if g else (" (--i-know)" if f.get("mc_port") == LIVE_PORT else "")))
    say(f.get("online_mode") is False, "online-mode=false", "server.properties" if f.get("online_mode") is False
        else "set online-mode=false in server.properties and restart: the bots are offline-mode players")
    st = f.get("driver_status")
    if f.get("tls"):
        say(False, "bridge over TLS", "the runner verifies the bridge's certificate: its name must match the bridge "
            "address the runner uses (runner.toml url), or the runner's calls fail", warn=True)
    if "audit_dir" in f:
        say(f["audit_dir"], "audit files", "logs/almighty/" if f["audit_dir"] else
            "no logs/almighty yet (the mod makes it at the first call with effects; the run warns if setup does not "
            "make it): the run reads first replies from the audit there", warn=True)
    say(bool(st), "bridge reachable with the driver's token",
        f.get("bridge_url", "") + ("" if st else f": {f.get('driver_error')}"))
    drv = ((st or {}).get("rights") or {}).get("floor")
    say(drv == "owner", "driver at owner floor", f"floor {drv}" + ("" if drv == "owner" else
        ": add [agents.driver] (prepare --external prints it), then /almighty reload"))
    obs = ((f.get("observer_status") or {}).get("rights") or {}).get("floor")
    say(obs == "guest", "observer hears guests", f"floor {obs}" + ("" if obs == "guest" else
        ": add [agents.observer] with floor guest, then /almighty reload"))
    conn = (st or {}).get("connection") or {}
    role = bot_role(conn.get("preset"), conn.get("identity"))
    gm = f.get("gm_floor")
    heard = gm in ROLES and ROLES.index(gm) <= ROLES.index(role)
    say(heard, "the runner's gm hears the bots",
        f"bots are {role}s (preset {conn.get('preset')}, identity {conn.get('identity')}), gm floor {gm}"
        + ("" if heard else ': set identity = "offline" and preset = "friends" in policy.toml'))
    say(role == "member", "bots are members as in X7", f"bots are {role}s", warn=True)
    setup = (st or {}).get("setup")
    say(not setup, "world setup done", "pending: set setup = \"done\" in <world>/almighty/world.toml" if setup else "done")
    prof = ((st or {}).get("profile") or {}).get("name")
    say(prof == PROFILE, "profile", f"{prof}" + ("" if prof == PROFILE else f" (X7 measured {PROFILE})"), warn=True)
    tps = (st or {}).get("tps")
    say(tps is not None and tps >= 19.5, "TPS before the run", f"{tps} (mspt {(st or {}).get('mspt')})", warn=True)
    rq = ((st or {}).get("requests") or {})
    idle = not rq.get("leased") and not rq.get("queued")
    say(idle, "no requests open", f"queued {rq.get('queued')}, leased {rq.get('leased')}"
        + ("" if idle else ": another runner may be serving this server (stop it: two would split the players)"), warn=True)
    mem, need = f.get("mem_avail_mb", 0), need_mem_mb(f.get("players", 10))
    say(mem >= need, "free RAM", f"{mem} MB available, {need} MB for {f.get('players', 10)} players' GM")
    cpus = f.get("cpus", 0)
    say(cpus >= 4, "cores", f"{cpus} (the server and the GM each want about 2)")
    for tool in ("node", "uv"):
        say(bool(f.get(tool)), tool, f.get(tool) or "not on PATH")
    if "mineflayer" in f:
        say(bool(f["mineflayer"]), "mineflayer installed", f["mineflayer"] or "cd tools/loadtest && npm ci (or --node-modules)")
    if "probe" in f:
        pr = f["probe"]
        say(pr.get("ok"), "a bot logs in", pr.get("detail", ""))
    return out


def report(verdicts):
    lines = [f"{s:4}  {what}: {detail}" for s, what, detail in verdicts]
    fails = sum(1 for s, _, _ in verdicts if s == "FAIL")
    lines.append(f"{'FAIL' if fails else 'PASS'}: {fails} failed, "
                 f"{sum(1 for s, _, _ in verdicts if s == 'WARN')} warnings, {len(verdicts)} checks")
    return "\n".join(lines), fails


# ---- game rules a run sets, given back after it ------------------------------------------------------------------

RULES = ("doDaylightCycle", "doWeatherCycle", "doMobSpawning")
# 1.21.11 renamed game rules to snake case, and 26.x has no `spawn-monsters` property: without these a 26.x flat
# world spawns slimes that kill the players mid-run (G43's first Fabric run: half the builds landed at spawn).
RULES_26 = ("advance_time", "advance_weather", "spawn_mobs")


def rules_for(mc_version):
    """The three rules a run turns off, by the names the server's game version knows."""
    return RULES_26 if int(str(mc_version or "1").split(".")[0]) >= 26 else RULES


SETUP = ["time set day", "weather clear"]


def rule_setup(query, external, names=RULES):
    """(rules to give back, the setup commands, a warning or None). Rules are set only where they can be given back:
    on an external server whose rules could not be read, they stay as the owner has them."""
    rules = [f"gamerule {r} false" for r in names]
    if not external:
        return [], rules[:1] + SETUP + rules[1:], None
    back = restore_commands((query or {}).get("result"), names)
    if len(back) < len(names):
        why = (query or {}).get("error") or (query or {}).get("result")
        return [], list(SETUP), f"game rules not read ({why}): left as the owner has them"
    return back, rules[:1] + SETUP + rules[1:], None


def restore_commands(results, names=RULES):
    """`gamerule <rule> true|false` for each queried boolean rule (the command's result is 1 or 0); none if unread."""
    out = []
    for rule, r in zip(names, results or []):
        if isinstance(r, dict) and r.get("ok") and r.get("result") in (0, 1):
            out.append(f"gamerule {rule} {'true' if r['result'] else 'false'}")
    return out
