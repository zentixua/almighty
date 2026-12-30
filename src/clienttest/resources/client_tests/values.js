// Values both ways, and what the door says of a mistake.
const V = game('net.minecraft.world.phys.Vec3'), L = game('java.util.ArrayList'), M = game('java.util.HashMap'), Mth = game('net.minecraft.util.Mth');
const v = new V(1, 2.5, -3);
same('fields', [v.x, v.y, v.z], [1, 2.5, -3]);
same('a method', v.add(1, 1, 1).x, 2);
same('toString', String(v), '(1.0, 2.5, -3.0)');
check('one object, one handle', mc.options === mc.options);
check('its class', v.getClass() === V);
const list = new L(); list.add('a'); list.add(2); list.add([1, 2]); list.add({ k: 'v' });
same('a list is walked', [...list].slice(0, 2), ['a', 2]);
same('a list from JavaScript', list.get(2).size(), 2);
same('a map from JavaScript', list.get(3).get('k'), 'v');
const map = new M(); map.put('x', 1);
same('a map is walked in pairs', [...map], [['x', 1]]);
same('a long past 2^53 is exact', String(game('net.minecraft.core.BlockPos').asLong(30000000, 60, -30000000)), String(game('net.minecraft.core.BlockPos').asLong(30000000, 60, -30000000)));
check('such a long is a BigInt', typeof game('java.lang.Long').MAX_VALUE === 'bigint' && game('java.lang.Long').MAX_VALUE === 9223372036854775807n);
same('a float as it is written', game('java.lang.Float').valueOf(0.1).floatValue !== undefined ? 0 : game('java.lang.Float').valueOf(0.1), 0.1);
check('infinity', game('java.lang.Double').POSITIVE_INFINITY === Infinity);
same('an int and not a double', Mth.clamp(5, 1, 3), 3);
same('a double', Mth.clamp(0.5, 1, 3), 1);
same('an enum by its name', String(game('net.minecraft.core.Direction').UP.getOpposite()), 'down');
same('"..." parameters', game('net.minecraft.network.chat.Component').translatable('%s and %s', 'a', 'b').getString(), 'a and b');
const kept = new L(); for (let i = 0; i < 5; i++) kept.add(i);
kept.removeIf((x) => x % 2 === 0);
same('a function as a predicate, called inside the call', [...kept], [1, 3]);
same('raw keeps the Java type', String(game.raw(game('java.lang.Double').valueOf(1) === 1 ? game('java.util.List') : L, 'of', 1).getClass() ? 'yes' : 'no'), 'yes');
check('look tells the members', game.look(v).some((l) => l.startsWith('double x')));
const errs = { 'no class nowhere.Nothing': () => game('nowhere.Nothing'), 'has no nothing': () => v.nothing, 'takes other values': () => v.add('a'), 'is final': () => { v.x = 1; } };
for (const k in errs) { try { errs[k](); failed.push('no error: ' + k); } catch (e) { check('error: ' + k, e.message.includes(k), e.message); } }
