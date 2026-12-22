#!/usr/bin/env python3
"""SPIKE: take the pathing core of an upstream Baritone checkout, relocated and retargeted at ServerPlayer.
  sync.py <baritone checkout> <out dir>
Copies the listed upstream files with textual changes only (package, LocalPlayer, stdout, null markers, aim smoothing, block reads), generates a Settings class
holding only the settings those files read, and adds the adapter/ classes in place of the client-side ones."""
import pathlib, re, shutil, sys
up, out = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
here = pathlib.Path(__file__).parent
ROOT = 'ua.zentix.almighty.engine'
API = 'src/api/java/baritone/api/'; MAIN = 'src/main/java/baritone/'
TAKE = [API + p for p in ('pathing/calc/*.java', 'pathing/goals/Goal.java', 'pathing/goals/GoalBlock.java', 'pathing/goals/GoalNear.java',
        'pathing/goals/GoalXZ.java', 'pathing/goals/GoalYLevel.java', 'pathing/movement/*.java', 'pathing/path/*.java',
        'utils/BetterBlockPos.java', 'utils/PathCalculationResult.java', 'utils/Rotation.java', 'utils/RotationUtils.java',
        'utils/VecUtils.java', 'utils/Pair.java', 'utils/input/Input.java', 'utils/interfaces/IGoalRenderPos.java')]
TAKE += [MAIN + p for p in ('pathing/calc/**/*.java', 'pathing/movement/**/*.java', 'pathing/path/*.java', 'pathing/precompute/*.java',
         'utils/ToolSet.java', 'utils/BlockStateInterfaceAccessWrapper.java', 'utils/pathing/*.java', 'utils/accessor/IBlockStateFlags.java')]
SKIP = {'IPathingControlManager.java', 'PathingCommandContext.java'}
shutil.rmtree(out, ignore_errors=True)
def put(rel, s):
    s = re.sub(r'^(package |import static |import )baritone\b', r'\g<1>' + ROOT, s, flags=re.M)
    s = s.replace('net.minecraft.client.player.LocalPlayer', 'net.minecraft.server.level.ServerPlayer')
    s = re.sub(r'\bLocalPlayer\b', 'ServerPlayer', s)
    s = re.sub(r'^(\s*)System\.out\.println\(', r'\1Helper.quiet(', s, flags=re.M)
    if 'Helper.quiet(' in s and '.utils.Helper;' not in s: s = re.sub(r'^(package .*;)$', r'\1\nimport ' + ROOT + '.api.utils.Helper;', s, count=1, flags=re.M)
    # Not on Fabric's classpath, and only markers.
    s = re.sub(r'^import javax\.annotation\.\w+;\n', '', s, flags=re.M); s = re.sub(r'@(Nonnull|Nullable)\b\s*', '', s)
    # Upstream smooths the aim through a global lookup of the player's engine; here the aim is exact.
    s = s.replace('BaritoneAPI.getProvider().getBaritoneForPlayer(ctx.player()).getLookBehavior().getAimProcessor().peekRotation(rotation)', 'rotation')
    # Level.getBlockState loads a missing chunk on the spot: every block read goes through BlockStateInterface (getChunkNow) instead.
    if rel != 'utils/BlockStateInterface.java':
        s = s.replace('ctx.world().getFluidState(ctx.playerFeet())', ROOT + '.utils.BlockStateInterface.get(ctx, ctx.playerFeet()).getFluidState()')
        s = s.replace('ctx.world().getBlockState(', ROOT + '.utils.BlockStateInterface.get(ctx, ')
        s = s.replace('entity.level().getBlockState(', ROOT + '.utils.BlockStateInterface.ready(entity.level(), ')
        s = s.replace('= world.getBlockState(', '= ' + ROOT + '.utils.BlockStateInterface.ready(world, ')
        assert 'bsi' in s or not re.search(r'(world\(\)|level\(\)|\bworld)\.get(BlockState|FluidState|Chunk|BlockEntity)\(', s), rel
    p = out / ROOT.replace('.', '/') / rel; p.parent.mkdir(parents=True, exist_ok=True); p.write_text(s)
    return s
used, n, lines = set(), 0, 0
for g in TAKE:
    for f in sorted(up.glob(g)):
        if f.name in SKIP: continue
        rel = str(f.relative_to(up)).replace('src/api/java/baritone/', '').replace('src/main/java/baritone/', '')
        s = put(rel, f.read_text()); n += 1; lines += s.count('\n')
        used |= set(re.findall(r'ettings\(\)\s*\.(\w+)', s))
src = re.sub(r'/\*.*?\*/', '', (up / (API + 'Settings.java')).read_text(), flags=re.S)
imports = '\n'.join(m for m in re.findall(r'^import .*;', src, flags=re.M) if 'client' not in m and 'baritone' not in m)
fields = [m.group(0) for m in re.finditer(r'public final Setting<.*?> (\w+) = new Setting<>\(.*?\);', src, flags=re.S) if m.group(1) in used]
put('api/Settings.java', 'package baritone.api;\n' + imports + '\npublic final class Settings {\n' + '\n'.join('    ' + f for f in fields)
    + '\n    public static final class Setting<T> { public T value; Setting(T v) { value = v; } }\n}\n')
a = 0
for f in sorted((here / 'adapter').rglob('*.java')):
    s = f.read_text()
    if '26.3' in str(up) or '26.1' in str(up): s = s.replace('getPos().x', 'getPos().x()').replace('getPos().z', 'getPos().z()')
    put(str(f.relative_to(here / 'adapter')), s); a += s.count('\n')
print(f'{n} upstream files, {lines} lines; {len(fields)} settings; adapter {a} lines')
missing = used - {re.search(r'> (\w+) =', f).group(1) for f in fields}
if missing: print('settings not found:', missing)
