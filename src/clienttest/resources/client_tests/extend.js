// Classes of the game extended by functions.
const T = game('net.minecraft.network.chat.Component');
const wait = (ms) => new Promise((yes) => setTimeout(yes, ms));
const Screen = game('net.minecraft.client.gui.screens.Screen');
const calls = [];
const Mine = works('a screen of its own', () => game.extend(Screen, {
  init(self) { calls.push('init'); self.super$init(); },
  tick(self) { calls.push('tick'); },
  isPauseScreen: () => false,
}));
if (!Mine) return verdict();
const s = works('made', () => new Mine(T.literal('mine')));
if (!s) return verdict();
works('shown', () => game.show(s));
await wait(600);
check('the game calls it', calls.includes('init') && calls.includes('tick'), calls);
same('its own answer', s.isPauseScreen(), false);
same('the parent\'s methods', s.getTitle().getString(), 'mine');
check('it is on the screen', game.screen === s);
works('closed', () => game.show(null));
const Goal = game('net.minecraft.world.SimpleContainer');
const Box = works('a constructor with a number', () => game.extend(Goal, { getMaxStackSize: () => 3 }));
if (Box) same('a number', new Box(5).getContainerSize(), 5);
