#!/usr/bin/env python3
"""Question 8: python3 signin.py <claude binary>: both sign-in commands as a child without a terminal, an empty home, a made-up code.
Programs that open a browser are replaced in PATH by one that notes its argument. Secrets of the link (state, challenge) are not shown."""
import os, re, subprocess, sys, tempfile, threading, time
claude = os.path.abspath(sys.argv[1]); WIN = os.name == "nt"
home = tempfile.mkdtemp(); bin_ = tempfile.mkdtemp(); note = os.path.join(bin_, "opened")
if not WIN:
    for n in ("xdg-open", "open"):
        f = os.path.join(bin_, n); open(f, "w").write(f'#!/bin/sh\necho "$0 $@" >> {note}\n'); os.chmod(f, 0o755)
env = {k: v for k, v in os.environ.items() if not re.match("CLAUDE|ANTHROPIC|GITHUB|RUNNER|CI$|ACTIONS", k, re.I)}
env.update(HOME=home, USERPROFILE=home, PATH=bin_ + os.pathsep + env["PATH"])
if os.environ.get("DISPLAY_FAKE"): env["DISPLAY"] = ":99"
hide = lambda s: re.sub(r"(state|code_challenge)=[^&\s\"]+", r"\1=...", re.sub(r"\x1b\][^\x07\x1b]*(\x07|\x1b\\)|\x1b\[[0-9;?]*[A-Za-z]", "", s))
def names():
    try: import psutil
    except ImportError: return {}
    return {p.pid: p.info['name'] or '' for p in psutil.process_iter(['name'])}
def run(args, code):
    was = names()
    print(f"\n$ claude {' '.join(args)}   (stdin and stdout are pipes)", flush=True)
    p = subprocess.Popen([claude, *args], env=env, cwd=home, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    out = bytearray(); threading.Thread(target=lambda: [out.extend(b) for b in iter(lambda: p.stdout.read(1), b"")], daemon=True).start()
    time.sleep(8); seen = len(out); print(hide(out.decode("utf-8", "replace")) or "(nothing printed in 8 s)", "| exit", p.poll())
    new = sorted({n for i, n in names().items() if i not in was and "claude" not in n.lower()})
    if WIN: print("-- new processes:", new)
    if os.path.exists(note): print("-- browser:", hide(open(note).read()).strip()); os.remove(note)
    if p.poll() is None and code:
        try: p.stdin.write(code); p.stdin.flush()
        except OSError as e: print("-- write:", e)
        time.sleep(6); print("-- after the made-up code:", hide(out[seen:].decode("utf-8", "replace")), "| exit", p.poll())
    if p.poll() is None: p.kill()
print(subprocess.run([claude, "--version"], env=env, capture_output=True, text=True).stdout.strip())
print(hide(subprocess.run([claude, "auth", "status"], env=env, capture_output=True, text=True).stdout))
run(["auth", "login", "--claudeai"], b"made-up-code#made-up-state\n")
run(["auth", "login", "--console"], None)
run(["setup-token"], b"made-up-code#made-up-state\r")
print("files:", [os.path.relpath(os.path.join(d, f), home) for d, _, fs in os.walk(home) for f in fs])
