package ua.zentix.almighty.mind;

import java.util.UUID;

/**
 * Which mind takes a person's line (gm-sessions C4): one seam, so the claim rules that replace the default route (WP4)
 * change only this. The default is the person's companion mind {@code companion-<name>}, opened by the owner's default
 * route the first time it is needed ({@link Minds#companion}). Null: no mind takes the line (the person is told so).
 */
@FunctionalInterface
public interface Router {
    String route(UUID person, String name);
}
