// Ends: the result of isShiftKeyDown
// An answer that is none, where the game goes on with it.
game.hook(game.mc.player, 'isShiftKeyDown', null, () => ({ result: 'yes' }));
