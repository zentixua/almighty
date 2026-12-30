package ua.zentix.almighty.feed;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.policy.Grants;
import ua.zentix.almighty.policy.Logins;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.Map;

/** What follows a change to a person's grant: the server tells them what they allowed, and claims on their lines follow. */
public final class ConsentNotice {
    private final GmServer gm;

    public ConsentNotice(GmServer gm) {
        this.gm = gm;
    }

    /**
     * A grant's file was written, undone or purged: the gate reads the grants again at once, the grantor reads
     * the server's own words of what they allowed (never the button's label), and a grant gone tells the leave
     * listeners (claims on their lines for it end).
     */
    public void changed(String path) {
        // What the gate knew before this change (the store's write already marked the grants stale; reading them
        // through at() would read the change itself, and a grant removed would never tell its leave listeners).
        var before = gm.grants().cached(path);
        gm.grants().reload();
        var after = gm.grants().at(path);
        gm.server().execute(() -> {
            if (after != null && after.live(System.currentTimeMillis())) {
                // A new join (no live lines grant before): the claims it covers hear the person again, though they left
                // before. A renewal or rewrite of a live grant never overrides their own take-back (/gm who release).
                long now = System.currentTimeMillis();
                boolean had = before != null && before.live(now) && before.kinds().contains(Grants.LINES);
                if (!had && after.kinds().contains(Grants.LINES)) {
                    Map<String, String> scoped = gm.minds().scoped();
                    gm.rules().joined(after.grantorId(), after.grantor(), c -> after.reaches(Grants.LINES,
                            Grants.acting(c.mind(), c.scope(), scoped::get)) && after.sameMind(gm.minds()::openedAt));
                }
                var p = Logins.player(gm.server(), after.grantorId());
                if (p == null) return;
                String lang = GmMessages.language(p);
                MutableComponent what = Component.empty();
                boolean first = true;
                for (String k : after.kinds()) {
                    if (k.equals(Grants.LINES)) continue;
                    if (!first) what.append(", ");
                    first = false;
                    what.append(GmMessages.get("almighty.consent.kind." + k, lang));
                }
                MutableComponent where = (after.zone() != null && !first
                        ? GmMessages.get("almighty.consent.zone", lang, after.zone())
                        : Component.empty()).copy();
                // A zone bounds the effect kinds only: the lines, heard wherever the person is, come after it.
                if (after.kinds().contains(Grants.LINES)) {
                    where.append(first ? "" : ", ").append(GmMessages.get("almighty.consent.kind.lines", lang));
                }
                ZonedDateTime end = Instant.ofEpochMilli(after.until()).atZone(gm.policies().current().timezone());
                String until = end.toLocalDate().equals(LocalDate.now(end.getZone()))
                        ? end.toLocalTime().withSecond(0).withNano(0).toString() : end.toLocalDateTime().withSecond(0).withNano(0).toString().replace('T', ' ');
                String grantee = Grants.shortName(after.grantee());
                p.sendSystemMessage(GmMessages.get("almighty.consent.given", lang, grantee, what, where, until, grantee)
                        .copy().withStyle(ChatFormatting.GRAY));
            } else if (before != null) {
                gm.grants().left(before.grantorId(), before.grantor(), before.grantee());
            }
        });
    }
}
