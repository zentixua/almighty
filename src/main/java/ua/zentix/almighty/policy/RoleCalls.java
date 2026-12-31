package ua.zentix.almighty.policy;

import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The pure part of {@code role {player, role, duration? | until?}} ("make Bob a builder
 * until 23:00"): when a grant ends, and whether a change grants (needs the owner's approval when the agent acts on
 * its own) or only restricts. The rest is in {@link RoleChanges}.
 */
public final class RoleCalls {
    private RoleCalls() {}

    private static final Pattern CLOCK = Pattern.compile("([01]?\\d|2[0-3]):([0-5]\\d)");

    /** Milliseconds since the epoch of the next {@code HH:MM} in {@code zone} after {@code now}. */
    public static long until(String clock, ZoneId zone, Instant now) throws RpcException {
        Matcher m = CLOCK.matcher(clock.strip());
        if (!m.matches()) throw RpcException.badRequest("until: a time of day HH:MM (24-hour, the policy's timezone), not " + clock);
        ZonedDateTime here = now.atZone(zone);
        ZonedDateTime at = here.with(LocalTime.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))));
        if (!at.isAfter(here)) at = at.plusDays(1);
        return at.toInstant().toEpochMilli();
    }

    /**
     * When a role or a right given by a call ends: {@code duration} (30m, 3h, 2d) from {@code now}, or {@code until}, the
     * next {@code HH:MM} in {@code zone} ("tonight": 06:00); 0 (never) with neither. The caller checks which may be given.
     */
    public static long end(Args a, ZoneId zone, Instant now) throws RpcException {
        if (a.has("duration")) {
            Duration d = Roles.parse(a.string("duration"));
            if (d == null) throw RpcException.badRequest("duration such as 30m, 3h, 2d");
            return now.toEpochMilli() + d.toMillis();
        }
        if (a.has("until")) {
            String u = a.string("until");
            return until(u.equalsIgnoreCase("tonight") ? "06:00" : u, zone, now);
        }
        return 0;
    }

    /** Who may give roles: admins and owners (the {@code role} method and {@code /almighty role} alike). */
    public static boolean givesRoles(Role granter) {
        return granter.atLeast(Role.ADMIN);
    }

    /**
     * Why the role just given is not the one the player acts with ({@code holds}: {@link Nodes#role}), or null when it is or
     * was only cleared: the ladder takes the highest of what they have, a plugin's role stands above it, and an
     * unverified name is a guest whatever it is given. Without this a role that changed nothing reads as done.
     */
    public static String noEffect(Role given, Role holds, boolean verified) {
        if (given == null || given == holds) return null;
        String now = "they are " + holds.id() + " all the same: ";
        // Higher first: a single-player host is the owner though unverified.
        if (holds.compareTo(given) > 0) {
            return now + "a given role never lowers what the preset, their operator level, a permission plugin or the owners' list gives";
        }
        return now + (verified ? "a permission plugin says their role (almighty.role)"
                : "their UUID is not verified on this server, and only a verified player holds a role");
    }

    /** {@link #noEffect} for a player now; of one a permission plugin has not answered for yet, that this is not known. */
    public static String noEffect(Role given, java.util.UUID player) {
        if (given != null && !Nodes.known(player)) return "the permission plugin has not answered for them yet, and its word stands above a given role";
        return noEffect(given, Nodes.role(player), Identity.verified(player));
    }

    /**
     * Whether the agent, acting on its own, would grant something by setting {@code neu} (null clears) ending at
     * {@code until} (0: never) over the stored grant {@code granted} (null: none). A stored grant outlives op levels,
     * the preset and the old grant's end (the ladder takes the highest), so only clearing, or narrowing an existing
     * grant (a role no higher, ending no later), restricts; anything else waits for the owner.
     */
    public static boolean grants(Roles.Grant granted, Role neu, long until) {
        if (neu == null) return false;
        if (granted == null) return true;
        if (neu.compareTo(granted.role()) > 0) return true;
        return granted.until() != 0 && (until == 0 || until > granted.until());
    }
}
