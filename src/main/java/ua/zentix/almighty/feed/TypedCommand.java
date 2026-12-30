package ua.zentix.almighty.feed;

import net.minecraft.commands.CommandSourceStack;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.policy.CommandWalk;

import java.util.Set;

/**
 * What the game master may read of a command somebody ran: the one answer for the stream {@code game/command} and for a
 * loader's command event as data ({@code script/Json}: a rule's fields, {@code gm.fields}).
 *
 * <p>Any mod's command may take a password, and nothing in a command tree marks it. So it is read on the parse: only a
 * command the server understood whole (a mistyped {@code /lgoin secret} is not one), its free text by the argument's name
 * ({@link CommandWalk#withoutText}).
 */
public final class TypedCommand {
    /** Roots that stay out altogether: a player's private words (tell, w, tm are read as their target) and our own commands. */
    private static final Set<String> PRIVATE = Set.of("msg", "teammsg", GmCommand.NAME, "almighty");

    private TypedCommand() {}

    /** The command as the game master may read it, or null when it may not know of it. Server thread. */
    public static String readable(CommandSourceStack source, String command) {
        var dispatcher = CommandTree.of(source.getServer());
        var parse = dispatcher.parse(CommandWalk.unslash(command.strip()), source);
        if (!CommandWalk.complete(parse)) return null;
        for (String root : CommandWalk.roots(dispatcher, parse)) if (PRIVATE.contains(root)) return null;
        return CommandWalk.withoutText(parse);
    }
}
