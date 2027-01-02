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

With `language = auto` the speech service listens for the languages of your computer, its keyboard layouts and your
game, and for no others. If you speak one that is not among them, or your words come back in the wrong language, write
the ones you speak in `language`, the main one first: `ru`, or `ru, en, uk`. Where all three are only English, which is
also what they are before anyone chooses, the language is detected each time, as it is where the
service does not know your main language.

## Where your voice goes

While you talk, your client streams the speech to ElevenLabs with a single-use token from the server, on the
server owner's account, and with it the codes of the languages to listen for (`ru, en`), nothing else of your
computer's settings; the text that comes back goes to the game master. The owner's setup is in
[Voice](../features/voice.md).
