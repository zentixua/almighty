#!/usr/bin/env python3
"""SPIKE: the one tree (Baritone's 26.3 branch) put on every node; the older games differ by names only, listed here.
In the product these lines are Stonecutter replacements or //? conditions, not a script."""
import difflib, pathlib, re, subprocess, sys
here, wt, up = pathlib.Path(__file__).parent, pathlib.Path('/home/user/wt/bots'), '/opt/dl/bots/baritone-26.3'
OLD26 = [('Enderman', 'EnderMan')]
OLD21 = OLD26 + [('monster.spider.Spider', 'monster.Spider'), ('monster.zombie.ZombifiedPiglin', 'monster.ZombifiedPiglin'),
    ('getUnitVec3i', 'getNormal'), ('MobEffects.JUMP_BOOST', 'MobEffects.JUMP'), ('MobEffects.HASTE', 'MobEffects.DIG_SPEED'),
    ('MobEffects.MINING_FATIGUE', 'MobEffects.DIG_SLOWDOWN'), ('LilyPadBlock', 'WaterlilyBlock'), ('getInventory().getSelectedSlot()', 'getInventory().selected'),
    ('getPos().x()', 'getPos().x'), ('getPos().z()', 'getPos().z'), ('getMinY()', 'getMinBuildHeight()')]
for node, names in {'1.21.1-neoforge': OLD21, '26.1.2-neoforge': OLD26, '26.1.2-fabric': OLD26, '26.3-neoforge': [], '26.3-fabric': []}.items():
    out = wt / 'versions' / node / 'engine'
    subprocess.run([sys.executable, here / 'sync.py', up, out], check=True)
    changed = 0
    for f in out.rglob('*.java'):
        s = t = f.read_text()
        for a, b in names: t = t.replace(a, b)
        if node.startswith('1.21.1'):
            t = re.sub(r'getInventory\(\)\.setSelectedSlot\((.*)\);', r'getInventory().selected = \1;', t)
            # Which tool to spend when breaking; the tags came after 1.21.1, and breaking is off.
            t = re.sub(r'materialTagsPriorityList = List\.of\(.*?\);', 'materialTagsPriorityList = List.of();', t, flags=re.S)
        changed += sum(l.startswith('- ') for l in difflib.ndiff(s.splitlines(), t.splitlines())) if s != t else 0
        f.write_text(t)
    print(node, 'lines renamed:', changed)
