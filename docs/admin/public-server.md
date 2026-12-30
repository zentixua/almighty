# Before opening the server to strangers

English · [Русский](../ru/admin/public-server.md)

What to check before people you do not know join a server with Almighty.

- Set `preset = "public"` in `config/almighty/policy.toml` and make sure you are an owner (`/almighty whoami`; the
  first level-4 operator who approves a sign-in becomes one, or `/almighty owner add <name>` in the console, for a
  player who has joined). Check `identity` matches how players join ([verified
  players](permissions.md#verified-players)).
- Keep the bridge on loopback; reach it through an SSH tunnel or a reverse proxy with HTTPS
  ([Hosting](hosting.md)).
- Protect spawn and builds with zones, and keep quotas ([Permissions](limits.md#zones)).
- Turn scripts off if you do not need them: `scripts.enabled = false`.
- Approve only sign-ins you started yourself, and remove agents you no longer use.

See also: [Safety and security](safety.md) · [Zones, quotas and limits](limits.md) · [Hosting](hosting.md)
