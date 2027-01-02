# Before opening the server to strangers

English · [Русский](../ru/admin/public-server.md)

What to check before people you do not know join a server with Almighty.

- Pay with an API key and keep its spending cap: a Claude subscription is meant for personal use
  ([Who pays](costs.md#choose-how-to-pay-for-the-model)).
- Answer "anyone" when the command asks who plays. On a server already set up, set `preset = "public"` in
  `config/almighty/policy.toml` and make sure you are an owner (`/almighty whoami`; `/almighty owner add <name>` in
  the console adds one who has joined). Check `identity` matches how players join ([verified
  players](permissions.md#verified-players)).
- Keep the bridge on loopback; reach it through an SSH tunnel or a reverse proxy with HTTPS
  ([Hosting](hosting.md)).
- Protect spawn and builds with zones, and keep quotas ([Permissions](limits.md#zones)).
- Turn scripts off if you do not need them: `scripts.enabled = false`.
- Approve only sign-ins you started yourself, and remove agents you no longer use.

See also: [Safety and security](safety.md) · [Zones, quotas and limits](limits.md) · [Hosting](hosting.md)
