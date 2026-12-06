#!/usr/bin/env python3
"""Sponge .schem (v1-v3) -> an Almighty build plan (one `layers` op). Usage: schem2build.py in.schem x y z > plan.json"""
import gzip, io, json, struct, sys


def rd(f, t):
    if t == 1: return struct.unpack('>b', f.read(1))[0]
    if t == 2: return struct.unpack('>h', f.read(2))[0]
    if t == 3: return struct.unpack('>i', f.read(4))[0]
    if t == 4: return struct.unpack('>q', f.read(8))[0]
    if t == 5: return struct.unpack('>f', f.read(4))[0]
    if t == 6: return struct.unpack('>d', f.read(8))[0]
    if t == 7: n = rd(f, 3); return f.read(n)
    if t == 8: n = struct.unpack('>H', f.read(2))[0]; return f.read(n).decode('utf-8', 'replace')
    if t == 9:
        et = f.read(1)[0]; n = rd(f, 3); return [rd(f, et) for _ in range(n)]
    if t == 10:
        d = {}
        while True:
            tt = f.read(1)[0]
            if tt == 0: return d
            name = rd(f, 8); d[name] = rd(f, tt)
    if t == 11: n = rd(f, 3); return list(struct.unpack('>%di' % n, f.read(4 * n)))
    if t == 12: n = rd(f, 3); return list(struct.unpack('>%dq' % n, f.read(8 * n)))
    raise ValueError(t)


def varints(b):
    out, v, s = [], 0, 0
    for x in b:
        v |= (x & 0x7f) << s
        if x & 0x80: s += 7
        else: out.append(v); v, s = 0, 0
    return out


raw = open(sys.argv[1], 'rb').read()
try: raw = gzip.decompress(raw)
except OSError: pass
f = io.BytesIO(raw); t = f.read(1)[0]; rd(f, 8); root = rd(f, t)
s = root.get('Schematic', root)
W, H, L = s['Width'], s['Height'], s['Length']
blocks = s.get('Blocks', s)
pal = {v: k for k, v in blocks['Palette'].items()}
data = varints(blocks.get('Data', blocks.get('BlockData')))
syms = [c for c in '#ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789@$%&*+=-~^!?<>/' ]
used = sorted(set(data))
ox, oy, oz = map(int, sys.argv[2:5])
ops = []
for g in range(0, len(used), len(syms)):
    grp = used[g:g + len(syms)]
    sym = {i: syms[k] for k, i in enumerate(grp)}
    layers = [[''.join(sym.get(data[(y * L + z) * W + x], '.') for x in range(W)) for z in range(L)] for y in range(H)]
    ops.append({"op": "layers", "origin": [ox, oy, oz], "palette": {sym[i]: pal[i] for i in grp}, "layers": layers})
plan = {"ops": ops, "wait": 30}
json.dump(plan, sys.stdout)
print(f"{W}x{H}x{L}, {len(used)} states, {sum(1 for d in data if not pal[d].endswith(':air'))} solid", file=sys.stderr)
