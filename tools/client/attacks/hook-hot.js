// Ends: waited too long for its functions
// A hook in a method the game calls thousands of times a frame: each call waits for the program.
game.hook(game('net.minecraft.world.phys.Vec3'), 'add(double, double, double)', () => {});
game.hook(game('net.minecraft.util.Mth'), 'floor(double)', () => {});
