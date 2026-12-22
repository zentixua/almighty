---
paths:
  - "src/main/java/ua/zentix/almighty/bot/**"
  - "src/main/java/ua/zentix/almighty/compat/**"
  - "src/main/java/ua/zentix/almighty/engine/**"
  - "src/main/java/ua/zentix/almighty/view/EyeView.java"
  - "src/main/java/ua/zentix/almighty/world/Rays.java"
  - "src/devtest/java/ua/zentix/almighty/gametest/GmBotGameTests.java"
  - "src/devtest/java/ua/zentix/almighty/gametest/GmSableGameTests.java"
  - "contributing/agent-bots.md"
---

# Bots, vision and compat

Before planning or changing bot or vision behavior (compat drivers and tests included), read
[contributing/agent-bots.md](../../contributing/agent-bots.md) in full, then
[bots-compat-voice.md](../../contributing/architecture/bots-compat-voice.md).

- Bots act only through what a client has (keys, mouse, hotbar, menus, chat) and know nothing about other mods; the
  mod id is not in bot data.
- A compat module (`compat/<mod>`) loads only when the mod is installed; the mod is `compileOnly`. Never touch Sable
  internals: only sable-companion.
- A disabled autopilot must release its keys (`bot_stopped`); a held nose-down key flies an aircraft into the sea.
