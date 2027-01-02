# Install on a server

English · [Русский](../ru/install/server.md)

Put the game master on a server you run on a machine with a terminal: your own PC, a VPS or a self-hosted panel such as
Crafty. For the server's owner.

## Before you begin

- The server runs NeoForge or Fabric on a [supported version](README.md#requirements) and has been started at least
  once.
- You can open a terminal on its machine: over SSH for a VPS. Without one, see [Rented panel](panel.md).

## Install

1. Stop the server.
2. Open a terminal in the server's folder, the one with `server.properties` and `mods/`, and run the command from
   [Installation](README.md#the-command). On a VPS run it as the user the server runs as.
3. Answer its questions ([below](#what-it-asks)) and sign in. On Linux a subscription sign-in prints a token: copy it
   and paste it when the command asks.
4. Start the server, join it and write:

   ```text
   /gm hello
   ```

The game master answers in chat. `/almighty minds` in the console says `game master connected`.

## What it asks

- **How to pay:** your Claude subscription or a Claude API key. This one is always asked. For a server open to anyone
  take the key: a subscription is meant for your own use ([Who pays](../admin/costs.md)).
- **Who plays:** friends or anyone. Asked only when the server's files do not say; with a whitelist on, it is friends.
- **Who owns the server:** your player name. Asked only when the server's files do not say; with one level-4 operator,
  it is that player.
- **Your password for `sudo`,** once, on Linux, and only where it gives the game master a
  [workspace of its own](gm-host.md#the-workspace). Refuse it and everything else still works.

What the answers set is yours to change later: [presets](../admin/permissions.md#presets),
[owners](../admin/permission-tasks.md#add-another-owner), [the sign-in](gm-host.md#change-how-you-pay).

## A server for friends

Verified players talk to the game master, build with it and undo. You, the owner, may have it do anything.

With `online-mode=false` and no login mod the server cannot tell who anyone is. The command then lets everybody play as
a friend and writes no owner, since anyone could join under your name. Act as the owner from the server console, or add
the login mod MixAuth on NeoForge ([Login mods](../admin/permissions.md#login-mods)).

## A server for anyone

Everyone may talk to the game master, and on its own it acts as a guest would. Read
[Before opening the server to strangers](../admin/public-server.md) first.

## If nothing was installed

The command changes nothing and says what is missing when the server is Paper, Spigot, Forge or plain Minecraft, or when
Almighty has no jar for its Minecraft version. When there is no server in the folder, it asks where yours is. When the
folder belongs to another user, it says how to run it as that user or with `sudo`; the files then belong to the
folder's owner all the same.

Next: [Your first session](../start/first-session.md)
