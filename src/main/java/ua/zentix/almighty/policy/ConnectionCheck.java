package ua.zentix.almighty.policy;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.List;
import java.util.function.Predicate;

/**
 * The agent's connection check (plan 9.1 step 5): what its first {@code status} shows about this server's setup —
 * preset, who counts as verified, the permission handler, claim mods, TLS, Bedrock — and anything wrong, each with
 * its plain fix, so the agent can suggest a first setup in words. Pure: the facts come in, unit-tested.
 */
public final class ConnectionCheck {
    /** Facts about this server that the policy does not hold. */
    public record Facts(boolean onlineMode, Predicate<String> modLoaded, List<String> claimMods, String bridgeHost,
                        boolean tls, boolean plainAllowed, String publicUrl, boolean scriptsEnabled, Logins.Check login) {}

    private ConnectionCheck() {}

    public static JsonObject of(Policy policy, Facts f) {
        JsonObject out = new JsonObject();
        out.addProperty("preset", policy.preset().id());
        out.addProperty("owners", policy.owners().size());
        out.addProperty("identity", policy.identity().name().toLowerCase(java.util.Locale.ROOT));
        out.addProperty("online_mode", f.onlineMode());
        // With online-mode=false: whether a mod we know checks who players are (Logins).
        if (!f.onlineMode()) out.addProperty("login_mod", f.login().name().toLowerCase(java.util.Locale.ROOT));
        String handler = f.modLoaded().test("luckperms") ? "luckperms"
                : f.modLoaded().test("fabric-permissions-api-v0") ? "fabric-permissions-api" : "role ladder (/almighty role)";
        out.addProperty("permissions", handler);
        if (!handler.startsWith("role ladder")) {
            // F15: with a permission plugin the GM's rights are its groups. Lines for the owner to adapt (group names are
            // placeholders, so nothing here runs as it stands): the role and level by meta, one effect kind per node.
            JsonArray lines = new JsonArray();
            lines.add("lp group <group> meta set almighty.role member   (guest, member, builder or admin; never owner)");
            lines.add("lp group <group> meta set almighty.max_level 2   (the command level the role's requests run at, 0-3)");
            lines.add("lp group <group> permission set almighty.kind.others.harm true   (one effect kind beyond the profile)");
            lines.add("lp group <group> permission set almighty.kind.world.explosive false   (false takes a kind away)");
            out.add("permission_setup", lines);
        }
        JsonArray claims = new JsonArray();
        f.claimMods().forEach(claims::add);
        out.add("claims", claims);
        // Bedrock players join with their own identity only through Floodgate (Geyser alone needs Java accounts).
        out.addProperty("bedrock", f.modLoaded().test("floodgate") ? "floodgate" : "none");
        out.addProperty("tls", f.tls());
        if (!f.publicUrl().isBlank()) out.addProperty("public_url", f.publicUrl());
        out.addProperty("scripts", f.scriptsEnabled());

        JsonArray problems = new JsonArray();
        if (policy.owners().isEmpty()) {
            problems.add("No owners in policy.toml: nobody is trusted as the owner" + (policy.preset() == Policy.Preset.PRIVATE
                    ? ", and on preset private only players at an agent's ceiling (owners, for the owner's agent) reach it" : "")
                    + ". Fix: the owner, as a level-4 operator in game, approves a sign-in with /almighty approve <code> (the first"
                    + " approver becomes the owner and the app gets their rights), or at the console: /almighty owner add <their name>.");
        }
        Identity.Mode id = policy.identity();
        if (!f.onlineMode() && (id == Identity.Mode.AUTO && f.login() == Logins.Check.NONE || id == Identity.Mode.MOJANG)) {
            problems.add("online-mode=false with identity " + id.name().toLowerCase(java.util.Locale.ROOT)
                    + ": no player counts as verified, so everyone acts as a guest. Fix: behind Velocity with modern forwarding set"
                    + " identity = \"proxy\"; on a server where a login mod asks for a password, use MixAuth with identity = \"auto\"; on a truly"
                    + " offline server set identity = \"offline\" (anyone can take any name).");
        }
        if (f.login() == Logins.Check.UNSUPPORTED) {
            problems.add("This version of the login mod is not supported: who has typed a password cannot be known, so players without a"
                    + " Mojang account are not heard and bots may not get in. Fix: the MixAuth version named in Almighty's docs (Other mods), or an"
                    + " Almighty that supports this one.");
        }
        if (id == Identity.Mode.OFFLINE) {
            problems.add(f.login() != Logins.Check.NONE ? "identity = \"offline\": every name is trusted, also if the login mod is ever missing. Fix: identity ="
                    + " \"auto\", which trusts names only while that mod checks them."
                    : "identity = \"offline\": anyone can join under any name, owners included. Fix: online-mode=true, or a proxy with"
                    + " forwarding and identity = \"proxy\".");
        }
        if (policy.preset() == Policy.Preset.PUBLIC && f.scriptsEnabled()) {
            problems.add("Preset public with scripts on (scripts.enabled): an owner-level agent can run code in the server. Fix: set"
                    + " scripts.enabled = false in " + ConfigFiles.SETTINGS_WHERE + " unless you need scripts.");
        }
        if (!f.publicUrl().isBlank() && f.publicUrl().startsWith("http://") && !ua.zentix.almighty.mcp.signin.SignIn.loopback(host(f.publicUrl()))) {
            problems.add("bridge.public_url is plain http: tokens cross the internet readable. Fix: an https address (a reverse proxy or"
                    + " tunnel with a certificate).");
        }
        if (!f.tls() && f.plainAllowed() && !ua.zentix.almighty.mcp.signin.SignIn.loopback(f.bridgeHost())) {
            problems.add("The bridge listens on " + f.bridgeHost() + " without TLS (bridge.allow_plain_http_off_loopback). Fix: keep that"
                    + " address reachable only from this machine, or set bridge.tls_cert and bridge.tls_key.");
        }
        if (f.modLoaded().test("ftbranks")) {
            problems.add("FTB Ranks decides who may type which command (its command.* nodes). The game master runs a request as the"
                    + " player's own command, so FTB Ranks may refuse what this server's profile allows, or allow what it refuses."
                    + " Fix: give each rank the commands its role may use here, or set command nodes in FTB Ranks to match.");
        }
        out.add("problems", problems);
        return out;
    }

    private static String host(String url) {
        try {
            String h = java.net.URI.create(url).getHost();
            return h == null ? "" : h;
        } catch (IllegalArgumentException e) {
            return "";
        }
    }
}
