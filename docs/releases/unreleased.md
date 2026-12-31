# Almighty: unreleased

English · [Русский](../ru/releases/unreleased.md)

What `main` has that the latest release does not. Every pull request that changes what an owner, a player or an
agent sees adds its line here and to the Russian twin; at release this file becomes `<version>.md`.

## Changed

- **Calls and jobs are counted per scope alone.** The header `X-Almighty-Worker` and `?worker=` are gone: a call that
  names a `scope` has its own `calls_per_minute`, and so has each game master mind and helper. The setting
  `work.jobs_per_worker` is now `work.jobs_per_scope`, and one busy mind no longer uses up the others' jobs.
- **`/rpc` takes no `key` any more.** A script of yours that sent one gets 400: leave it out. After a timeout (504) look
  at `changes` before you repeat a call.

## Fixed

- **A new app can always sign in.** Requests without a key no longer count as wrong ones, so several apps behind one proxy
  or on one computer do not lock each other out of the sign-in.
