# Install on a rented panel

English · [Русский](../ru/install/panel.md)

Put the game master on hosting where you have only a file manager and a console, such as Pterodactyl or Pelican. You
prepare one archive on your own PC and upload it.

1. On your PC run the command from [Installation](README.md#the-command) in an empty folder, and answer that the server
   is on a rented panel.
2. Choose how to pay and sign in. The sign-in goes into the archive, so the panel never asks for it. **Give the archive
   to nobody:** whoever has it can use your Claude account.
3. In the panel's file manager open the server's folder, the one with `server.properties`. Upload the archive there and
   unpack it, and upload the Almighty jar into `mods/`.
4. Delete the archive from the panel, and restart the server.
5. Join and write:

   ```text
   /gm hello
   ```

The archive is under 100 MB, the usual upload limit of a panel. At its first start the host downloads the rest, which
takes about half a minute.

## Good to know

- **Memory.** The host counts toward your plan's limit: about 90 MB, and about 165 MB more for each player it is
  answering. If Java is given almost all of the plan, lower that first, or the panel may stop the server.
- **No workspace.** Panels do not allow the [boxes](gm-host.md#the-workspace) the game master's own shell and files
  need. It sees, builds and plays as everywhere else.
- **Updating:** put the new jar into `mods/` and restart. The host follows by itself.

Next: [Your first session](../start/first-session.md)
