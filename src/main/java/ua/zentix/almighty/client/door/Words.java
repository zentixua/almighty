package ua.zentix.almighty.client.door;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpRequest;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * The words programs brought into the game. A program can leave an address in the game's own list, and the game goes
 * there by itself a moment later, no longer held. So a host or a command made of a program's words is refused then too:
 * else a server could make its players' computers knock on any door of their home network.
 */
final class Words {
    private static final Set<String> WORDS = ConcurrentHashMap.newKeySet();
    /** Hosts looked up, and hosts with a port gone to, before any program came. */
    private static final Set<String> KNOWN = ConcurrentHashMap.newKeySet();
    private static final int MAX_WORDS = 200_000, MAX_KNOWN = 10_000, SHORT = 4, MAX_TYPED = 512;
    /** Single letters and short pieces in the order they came, as a program types into a field. */
    private static final StringBuilder TYPED = new StringBuilder();
    private static final Pattern DOTS = Pattern.compile("[\u3002\uff0e\uff61]"), BETWEEN = Pattern.compile("[^\\p{L}\\p{N}.-]+");

    private Words() {}

    static void add(String text) {
        for (String w : split(text)) {
            if (w.length() >= SHORT) {
                if (WORDS.size() < MAX_WORDS) WORDS.add(w);
            }
            if (w.length() <= SHORT) {
                synchronized (TYPED) {
                    TYPED.append(w);
                    if (TYPED.length() > MAX_TYPED) TYPED.delete(0, TYPED.length() - MAX_TYPED);
                }
            }
        }
    }

    /** A call the game makes by itself. */
    static void check(String kind, Object[] args) {
        if (kind.equals("network")) {
            // The player's own click on a server: a program's click is held, and so is one in a window it opened.
            if (Thread.currentThread().getName().startsWith("Server Connector")) return;
            for (Object o : args) {
                String host = host(o);
                if (host == null) continue;
                // By its port as well: the machine one plays on has other doors than the game's.
                String place = o instanceof InetSocketAddress a ? host + ":" + a.getPort() : host;
                if (WORDS.isEmpty()) {
                    if (KNOWN.size() < MAX_KNOWN) KNOWN.add(place);
                } else if (!KNOWN.contains(place) && brought(host)) {
                    Guard.refuse(kind, "a program's words in " + place);
                }
            }
        } else if (kind.equals("process") && !WORDS.isEmpty()) {
            for (Object o : args) {
                String command = o instanceof ProcessBuilder b ? String.join(" ", b.command()) : o instanceof Object[] a ? Arrays.toString(a) : String.valueOf(o);
                for (String part : command.split("\\s+")) {
                    // A web link the player clicked: the browser's business, whoever wrote it.
                    if (part.matches("(?i)https?://.*")) continue;
                    for (String w : split(part)) if (w.length() >= SHORT && brought(w)) Guard.refuse(kind, "a program's words in " + w);
                }
            }
        }
    }

    private static String plain(String s) {
        return DOTS.matcher(Normalizer.normalize(s, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)).replaceAll(".");
    }

    private static List<String> split(String s) {
        List<String> words = new ArrayList<>();
        for (String w : BETWEEN.split(plain(s))) if (!w.isEmpty()) words.add(w);
        return words;
    }

    private static String host(Object o) {
        String host = switch (o) {
            case String s -> s;
            case InetSocketAddress a -> a.getHostString();
            case InetAddress a -> a.toString().replaceFirst("/.*", "");
            case URI u -> u.getHost();
            case URL u -> u.getHost();
            case HttpRequest q -> q.uri().getHost();
            case null, default -> null;
        };
        return host == null || host.isEmpty() ? null : plain(host);
    }

    /** Is the word one a program brought, or put together from at most three pieces, or typed letter by letter? */
    static boolean brought(String word) {
        if (WORDS.size() >= MAX_WORDS || pieces(word, 3)) return true;
        synchronized (TYPED) {
            return TYPED.indexOf(word) >= 0;
        }
    }

    private static boolean pieces(String word, int most) {
        if (WORDS.contains(word)) return true;
        if (most == 1) return false;
        for (int i = SHORT; i <= word.length() - SHORT; i++) {
            if (WORDS.contains(word.substring(0, i)) && pieces(word.substring(i), most - 1)) return true;
        }
        return false;
    }
}
