# Addendum: what the owner approved (2026-12-07, 21:18 UTC)

Items A–E of `design.en.md` (1–5 of `PROPOSAL.ru.md`) as revised after `review.en.md`, the disk-cap check (V), and
item 6 below.

## Item 6 (approved): the voice utterance cap becomes a setting

Today `VoiceQuota.MAX_UTTERANCE = 60` is a constant: every token reserves at most 60 s, the provider session closes
after that plus `ElevenLabs.SESSION_GRACE`, and the client stops at the same hard cap (`Voice.java:184`
`max_seconds`).

- It becomes a `[voice]` setting beside the minutes (the owner's lever, like the per-player and per-server minutes).
  `VoiceQuota`'s reservation, the token's `max_session_duration_seconds` and the client's hard cap all use the
  setting; `CeilingsTest` drops the constant.
- **Default: the realtime STT provider's own session limit, verified from current ElevenLabs docs, never guessed.**
  Checked 2026-12-07: the token endpoint (`/docs/api-reference/tokens/create`, `/docs/api-reference/single-use/create`)
  documents `max_session_duration_seconds` with no maximum, range or default; the realtime event reference names a
  `session_time_limit_exceeded` error with no number; the speech-to-text overview gives realtime only a concurrency
  chart. No official number exists today (one third-party listing says 10 minutes; not a source).
  The builder re-checks the official docs; if a number is documented by then, it is the default and the bound, with
  the URL in the setting's comment. If it is still undocumented, the default stays 60 (today's behaviour, nothing
  guessed) and the setting's bound is the provider's answer: a `session_time_limit_exceeded` close is treated like the
  cap (the utterance ends, the reservation settles), and an issue records the open question.
- The `MIN_CHARGE` abuse bound in the `VoiceQuota` class comment is restated in terms of the setting.

Dropped: any progress-bar norm (see "What we deliberately do not do" in `design.en.md`).

## Item 4: verify on the real host before the archive

The closed-by-default box (D) is checked on the netcup host before the in-place update archive is built: a mind box
starts, closed paths (`/srv`, other users' homes, the Crafty servers) are unreadable from inside it, and the mind
still runs.
