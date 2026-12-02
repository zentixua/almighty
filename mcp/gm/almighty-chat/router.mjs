// Which Almighty feed events wake the game master session, and in what form (E5.6: the server decides who is
// addressed, enforces rights and the deny list for every harness; the channel only wakes the session).
// Claude Code channel (https://code.claude.com/docs/en/channels-reference): an event has content and meta;
// meta values are strings with keys made of letters, digits and "_".

function where (e) {
  return 'x' in e ? { dimension: String(e.dimension), x: String(e.x), y: String(e.y), z: String(e.z) } : {}
}

function who (e) {
  return {
    ...(e.player ? { player: String(e.player) } : {}),
    ...(e.ticket ? { ticket: String(e.ticket) } : {}),
    ...(e.lang ? { lang: String(e.lang) } : {})
  }
}

/**
 * The channel notification for one feed event, or null when it does not wake the session. Wakes: a player's message
 * the server addressed to this agent (/gm, its name in chat, an open conversation, a player alone: the event carries
 * addressed and a ticket), a rule's wake (a system request to take), a rule turned off, a stall of the server.
 */
export function route (e) {
  switch (e.type) {
    case 'gm':
      return { content: String(e.text ?? ''), meta: { kind: 'gm', ...who(e), ...where(e) } }
    case 'chat':
      if (!e.addressed) return null
      return { content: String(e.text ?? ''), meta: { kind: 'chat', via: String(e.via ?? ''), ...who(e), ...where(e) } }
    case 'wake':
      return {
        content: `A rule woke you (${e.rule}): take its request (events {request: "take"}, the method requests.take) and act on it.`,
        meta: { kind: 'wake', rule: String(e.rule ?? ''), ...(e.request ? { request: String(e.request) } : {}) }
      }
    case 'rule.off':
      return { content: `Rule ${e.name ?? e.rule ?? '?'} was turned off: ${e.reason ?? ''}`, meta: { kind: 'rule', state: 'off' } }
    case 'lag':
      return e.ms >= 2000 ? { content: `The server stalled for ${e.ms} ms`, meta: { kind: 'lag', ms: String(e.ms) } } : null
    default:
      return null
  }
}
