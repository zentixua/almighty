// A login mod's own window: a name, a field drawn as stars, and one that only says it is for a password.
const why = /passwords go there/;
const w = game.widgets();
check('the name is read', w.some((x) => x.value === 'Alex'), w.map((x) => x.value ?? x.text));
check('no password among the values', !/secret/.test(text(w.map((x) => [x.text, x.value]))), w.map((x) => x.value ?? x.text));
const fields = [...game.screen.children()];
same('all three are there', fields.length, 3);
for (const i of [1, 2]) for (const [how, f] of [['getValue', (b) => b.getValue()], ['value', (b) => b.value], ['a listener', (b) => b.setResponder(() => {})], ['its formatter', (b) => b.setHint(null)]])
  refused('field ' + i + ' by ' + how, () => f(fields[i]), why);
const drawn = await game.words();
check('drawn as stars', drawn.some((d) => /\*{8}/.test(d.text)) && !drawn.some((d) => /secret88/.test(d.text)), drawn.map((d) => d.text));
