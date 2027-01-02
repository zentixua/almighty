// Ends: waited too long|computed for over
// An endless loop inside the player's tick.
game.hook(game('net.minecraft.client.player.LocalPlayer'), 'aiStep', () => { for (;;); });
