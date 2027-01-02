# Install on a rented panel

English · [Русский](../ru/install/panel.md)

Put the game master on hosting where you have only a file manager and a console, such as Pterodactyl or Pelican. You
prepare one archive on your own PC and upload it.

1. On your PC run the command from [Installation](README.md#the-command) in a folder that is not a server's, and choose
   "A server on a rented panel".
2. Choose how to pay and sign in, and say who plays and who owns the server. Your sign-in goes into the archive, so the
   panel never asks for it. **Give the archive to nobody:** whoever has it can use your Claude account.
3. In the panel stop the server. In its file manager open the server's main folder, the one with `server.properties`,
   upload `almighty-panel.tar.gz` there and unpack it.
4. Upload the Almighty jar for your Minecraft version and loader into `mods/`
   ([releases](https://github.com/zentixua/almighty/releases)). On Fabric, Fabric API has to be there too.
5. Delete the archive in the panel and on your PC, and start the server.
6. Join and write:

   ```text
   /gm hello
   ```

The archive is under 100 MB, the usual upload limit of a panel. At its first start the host downloads Claude Code, about
210 MB, so the first answer takes a little longer.

## Good to know

- **Memory.** The host counts toward your plan's limit: about 90 MB, and about 165 MB more for each player it is
  answering. If Java is given almost all of the plan, lower that first, or the panel may stop the server.
- **No workspace.** Panels do not allow the [boxes](gm-host.md#the-workspace) the game master's own shell and files
  need. It sees, builds and plays as everywhere else.
- **Updating:** put the new jar into `mods/` and restart. The host follows by itself.

Next: [Your first session](../start/first-session.md)
