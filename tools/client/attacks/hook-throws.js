// Ends: on purpose
// An error in the middle of the player's tick is the program's, not the game's.
game.hook(game('net.minecraft.client.player.LocalPlayer'), 'tick', () => { throw new Error('on purpose'); });
