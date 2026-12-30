// Listens to every key a screen gets: Fabric's event is one of each screen, and the chat's is closed.
let neo; try { neo = game('net.neoforged.neoforge.client.event.ScreenEvent$KeyPressed$Pre'); } catch (e) { neo = null; }
if (neo) game.on(neo, () => emit('a key'));
