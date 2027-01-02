package ua.zentix.almighty.client.door;

import java.net.Inet6Address;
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
    /** Hosts looked up, and hosts with the port gone to, before any program came: one looked up may be looked up again, no more. */
    private static final Set<String> KNOWN = ConcurrentHashMap.newKeySet();
    private static final int MAX_WORDS = 200_000, MAX_KNOWN = 10_000;
    /** The game's own services: named by nobody else, and no place in anyone's home. */
    private static final Pattern MOJANG = Pattern.compile("(.+\\.)?(minecraft\\.net|mojang\\.com|minecraftservices\\.com)");
    private static final Pattern CONNECTS = Pattern.compile(".*\\.(connect|send\\w*|isReachable|open\\w*)|java/net/(Socket|DatagramPacket)\\.<init>");
    /**
     * A datagram: a voice mod sends them to every player's own address, at home too in a world opened to it. So one is refused only where a
     * program's word names the place, and never to somebody the socket has heard from.
     */
    private static final Pattern LETTERS = Pattern.compile("java/net/DatagramPacket\\.<init>|java/nio/channels/DatagramChannel\\.send");
    private static final Set<InetAddress> HEARD = ConcurrentHashMap.newKeySet();
    private static final Pattern DOTS = Pattern.compile("[\u3002\uff0e\uff61]"), BETWEEN = Pattern.compile("[^\\p{L}\\p{N}.-]+");

    private Words() {}

    /** As before the first program (tests). */
    static void forget() {
        WORDS.clear();
        KNOWN.clear();
        SERVERS.clear();
        HEARD.clear();
    }

    static void heard(Object from) {
        InetAddress a = address(from);
        if (a != null && HEARD.size() < MAX_KNOWN) HEARD.add(a);
    }

    static void add(String text) {
        for (String w : split(text)) if (WORDS.size() < MAX_WORDS) WORDS.add(w);
    }

    /** A call the game makes by itself. */
    static void check(String kind, String what, Object[] args) {
        if (kind.equals("network")) {
            // The player's own click on a server: a program's click is held, and so is one in a window it opened.
            boolean own = Thread.currentThread().getName().startsWith("Server Connector");
            for (int i = 0; i < args.length; i++) {
                Object o = args[i];
                String host = host(o);
                if (host == null || MOJANG.matcher(host).matches()) continue;
                // By its port as well: the machine one plays on has other doors than the game's.
                int port = port(o, i + 1 < args.length && !what.endsWith(".isReachable") ? args[i + 1] : null); // there it is a time
                String place = port < 0 ? host : host + ":" + port;
                if (own) {
                    SERVERS.add(host);
                    continue;
                }
                if (SERVERS.contains(host) && address(o) != null && !home(o)) continue; // whose name may stand in any program's text
                boolean letter = LETTERS.matcher(what).matches();
                if (letter && address(o) != null && HEARD.contains(address(o))) continue;
                if (WORDS.isEmpty()) {
                    if (KNOWN.size() < MAX_KNOWN) KNOWN.add(place);
                } else if (!KNOWN.contains(place) && (brought(host) || address(o) != null && brought(address(o).getHostAddress()) || !letter && CONNECTS.matcher(what).matches() && home(o) && !SERVERS.contains(host))) {
                    Guard.refuse(kind, "a place at home or a program's words: " + place);
                }
            }
        } else if (kind.equals("process") && !WORDS.isEmpty()) {
            for (Object o : args) {
                String command = o instanceof ProcessBuilder b ? String.join(" ", b.command()) : o instanceof Object[] a ? Arrays.toString(a) : String.valueOf(o);
                for (String part : command.split("\\s+")) {
                    // A web link the player clicked: the browser's business, whoever wrote it.
                    if (part.matches("(?i)https?://.*")) continue;
                    for (String w : split(part)) if (w.length() > 3 && brought(w)) Guard.refuse(kind, "a program's words in " + w);
                }
            }
        }
    }

    /** Hosts of the servers the player joined: a mod's voice may go to another port there. */
    private static final Set<String> SERVERS = ConcurrentHashMap.newKeySet();

    /** An address inside the player's machine or home: once a program came, the game goes to no new one by itself, whatever words led there. */
    private static boolean home(Object o) {
        InetAddress a = address(o);
        return a != null && (a.isLoopbackAddress() || a.isAnyLocalAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()
                || a instanceof Inet6Address && (a.getAddress()[0] & 0xfe) == 0xfc);
    }

    private static InetAddress address(Object o) {
        return o instanceof InetSocketAddress s ? s.getAddress() : o instanceof InetAddress i ? i : null;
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
            case InetAddress a -> a.toString().startsWith("/") ? a.getHostAddress() : a.toString().replaceFirst("/.*", ""); // its name, without asking for one
            case URI u -> u.getHost();
            case URL u -> u.getHost();
            case HttpRequest q -> q.uri().getHost();
            case null, default -> null;
        };
        return host == null || host.isEmpty() ? null : plain(host);
    }

    /** The port that goes with a host, in it or as the number after it; -1: none is named. */
    private static int port(Object o, Object next) {
        return switch (o) {
            case InetSocketAddress a -> a.getPort();
            case URL u -> u.getPort() < 0 ? u.getDefaultPort() : u.getPort();
            case URI u -> u.getPort() >= 0 ? u.getPort() : "https".equalsIgnoreCase(u.getScheme()) ? 443 : "http".equalsIgnoreCase(u.getScheme()) ? 80 : -1;
            case HttpRequest q -> port(q.uri(), null);
            case null -> -1;
            default -> next instanceof Integer port ? port : -1;
        };
    }

    /** One name or id, or places in the world: what a player picks from a list of them is the player's, whoever else knows the word. */
    private static final Pattern NAME = Pattern.compile("[@#]?[\\p{L}\\p{N}_.:-]*|[\\d~^. -]*");

    /** Is it more than a name, and every word in it one that programs brought? */
    static boolean sentence(String text) {
        return !WORDS.isEmpty() && !NAME.matcher(text).matches() && split(text).stream().allMatch(Words::brought);
    }

    /** Is the word one a program brought, or can it be put together from pieces it brought, typed into a field in any order? */
    static boolean brought(String word) {
        if (WORDS.size() >= MAX_WORDS) return true;
        boolean[] reached = new boolean[word.length() + 1];
        reached[0] = true;
        for (int i = 0; i < word.length(); i++) {
            for (int k = i + 1; reached[i] && k <= word.length(); k++) if (!reached[k]) reached[k] = WORDS.contains(word.substring(i, k));
        }
        return reached[word.length()];
    }
}
