# Voice for players

English · [Русский](../ru/players/voice.md)

On a server where the owner has turned voice on, you can talk to the game master instead of typing `/gm`. You need
the Almighty jar on your client; without it you join as usual and type.

## Install

Put the jar for your Minecraft version and loader into your client's `mods/` folder. A client with the jar still
joins servers without Almighty.

## Talk

Hold V ("Talk to Almighty" in Controls, where you can change it; the game reminds you once). Hold the key and speak,
then release it to send; or tap it once, speak, and tap again to send. Your words appear above the hotbar as you talk
and you keep playing. Esc cancels. The text goes to the game master exactly as `/gm <text>` would.

## Settings

Settings (`config/almighty-client.toml`, or the mod list on NeoForge): microphone, language (auto). On macOS the
launcher needs microphone access (System Settings, Privacy and Security, Microphone).

With `auto` you speak any language and may change it from line to line. A short line gives little to tell a language
by, so one of up to 8 seconds that comes in a language you are not known to speak is read a second time in those you
are, and the reading the speech model is surer of is sent. Known are the languages of your last lines, of your game
and of your computer. Short lines in a language new to the game take longer to send for it (at most 4 seconds),
until two lines were heard in it; none is shut out.

To have only certain languages recognised, write them in `language`, the main one first: `ru`, or `ru, en, uk`.

## Where your voice goes

While you talk, your client streams the speech to ElevenLabs with a single-use token from the server, on the
server owner's account; the text that comes back goes to the game master. The owner's setup is in
[Voice](../features/voice.md).
