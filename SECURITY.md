# Security policy

Almighty gives AI agents operator rights and, with scripts on, code execution on the server machine, so its access
controls matter.

## Supported versions

Until 1.0.0 only the latest release gets security fixes, for every Minecraft version and loader it ships for
(the requirements table in [README.md](README.md#requirements)). Update to it before reporting.

| Version | Supported |
|---|---|
| 1.0.0-alpha.7 (latest) | Yes |
| 1.0.0-alpha.6 | No |
| 1.0.0-alpha.5 | No |
| 1.0.0-alpha.4 | No |
| 1.0.0-alpha.3 | No |
| 1.0.0-alpha.2 | No |
| 1.0.0-alpha.1 | No |
| Development builds from `main` | Fixed on `main` |

## Scope

In scope: anything that lets someone act through the bridge without an approved sign-in or token, exceed the rights
`policy.toml` gives them, read a token, forge a confirmation or a player's identity, or crash the server through a
call the deny list should refuse. Out of scope: what an agent you approved with owner rights does with them, and
setups that expose the bridge on a public network without TLS.

## Reporting

Do not post exploit details, tokens or private logs in a public issue. Use **Report a vulnerability** on the
repository's [Security page](https://github.com/zentixua/almighty/security) if it is available. If it is not, open a
[Private contact request](https://github.com/zentixua/almighty/issues/new?template=contact.yml) without technical
details, and the maintainer will arrange a private channel.

Include the affected versions, steps to reproduce, the impact, and any workaround. No response time is guaranteed.

How Almighty protects a server, and how to set it up safely: [Safety and security](docs/admin/safety.md).
