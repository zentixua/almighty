---
name: flying
description: Flying Immersive Aircraft with a bot - keys, getting out in the air, boost.
---

# Immersive Aircraft

Served only while Immersive Aircraft is installed. A bot flies its aircraft with the player's own keys (`bot act`):

- left/right, jump/sneak, forward/back as for a player: throttle, pitch and turn as the mod maps them;
- leave with `press key.immersive_aircraft.dismount` (twice within a second in the air);
- boost with `key.immersive_aircraft.boost`.

Get in with `click use` on the aircraft, as with any vehicle. Rule autopilots hold keys with `ticks`, so a stopped rule
leaves the controls neutral (`file {action: "read", path: "notes/almighty/bots.md"}`).
