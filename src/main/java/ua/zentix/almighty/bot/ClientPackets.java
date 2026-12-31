package ua.zentix.almighty.bot;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.network.protocol.game.ServerboundContainerSlotStateChangedPacket;
import net.minecraft.network.protocol.game.ServerboundEditBookPacket;
import net.minecraft.network.protocol.game.ServerboundPlaceRecipePacket;
import net.minecraft.network.protocol.game.ServerboundRenameItemPacket;
import net.minecraft.network.protocol.game.ServerboundSelectTradePacket;
import net.minecraft.network.protocol.game.ServerboundSetBeaconPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.BeaconMenu;
import net.minecraft.world.inventory.CrafterMenu;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.inventory.RecipeBookMenu;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The game's own client packets the {@code payload} step may send, by the game's names for them. Only those that work the
 * menu a bot has open or the book in its hand, which no step says: they reach nothing a survival player's click does not, so
 * they need what the menu steps need. One that a step sends is refused with that step's name, since the step is where it is
 * decided (chat, creative items, a click on somebody); any other because nothing here can tell what it would do. A new row says
 * what must be open for it, or it would go nowhere in silence.
 */
public final class ClientPackets {
    private ClientPackets() {}

    /** Those of the menu and the book. Names alone, so that the gate reads them without the game's classes. */
    private static final Set<String> OWN = Set.of("select_trade", "rename_item", "set_beacon", "place_recipe", "container_slot_state_changed",
            "edit_book", "bundle_item_selected");

    /** What sends the rest that a step is there for. */
    private static final Map<String, String> STEPS = Map.ofEntries(Map.entry("chat", "chat"), Map.entry("chat_command", "chat"), Map.entry("chat_command_signed", "chat"),
            Map.entry("container_click", "menu"), Map.entry("container_button_click", "menu_button"), Map.entry("container_close", "close"), Map.entry("sign_update", "sign"),
            Map.entry("interact", "click"), Map.entry("attack", "click"), Map.entry("use_item", "click"), Map.entry("use_item_on", "click"), Map.entry("swing", "click"), Map.entry("punch", "click"),
            Map.entry("set_carried_item", "slot"), Map.entry("set_creative_mode_slot", "pick"), Map.entry("pick_item", "pick"), Map.entry("pick_item_from_block", "pick"),
            Map.entry("pick_item_from_entity", "pick"), Map.entry("player_action", "hold, drop or swap_hands"), Map.entry("client_command", "respawn"),
            Map.entry("player_command", "player_command"), Map.entry("player_abilities", "fly"), Map.entry("player_input", "hold"), Map.entry("paddle_boat", "hold"),
            Map.entry("move_vehicle", "hold or walk_to"), Map.entry("move_player_pos", "hold or walk_to"), Map.entry("move_player_pos_rot", "hold or walk_to"),
            Map.entry("move_player_rot", "look"));

    private static String name(String id) {
        return id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id.contains(":") ? "" : id;
    }

    /** Whether {@code id} asks for no more than a bot's other steps: one of these, or one refused for the step that sends it. */
    public static boolean plain(String id) {
        return OWN.contains(name(id)) || STEPS.containsKey(name(id));
    }

    /** The step that sends {@code id}; null: none does. */
    static String step(String id) {
        return STEPS.get(name(id));
    }

    /** Those this version of the game has. */
    static List<String> names() {
        return OWN.stream().filter(n -> of(n) != null).sorted().toList();
    }

    /** {@code open}: whether what it works on is there, {@code needs}: what that is; {@code texts}: what others will read of it. */
    record Own(StreamCodec<? super RegistryFriendlyByteBuf, ? extends Packet<ServerGamePacketListener>> codec, Predicate<ServerPlayer> open, String needs,
               Function<Packet<?>, List<String>> texts) {}

    /** The row of {@code id}, or null. */
    static Own of(String id) {
        return switch (name(id)) {
            case "select_trade" -> new Own(ServerboundSelectTradePacket.STREAM_CODEC, p -> p.containerMenu instanceof MerchantMenu, "a trader's menu", x -> List.of());
            case "rename_item" -> new Own(ServerboundRenameItemPacket.STREAM_CODEC, p -> p.containerMenu instanceof AnvilMenu, "an anvil", x -> List.of(((ServerboundRenameItemPacket) x).getName()));
            case "set_beacon" -> new Own(ServerboundSetBeaconPacket.STREAM_CODEC, p -> p.containerMenu instanceof BeaconMenu, "a beacon", x -> List.of());
            case "place_recipe" -> new Own(ServerboundPlaceRecipePacket.STREAM_CODEC, p -> p.containerMenu instanceof RecipeBookMenu, "a menu with a recipe book", x -> List.of());
            case "container_slot_state_changed" -> new Own(ServerboundContainerSlotStateChangedPacket.STREAM_CODEC, p -> p.containerMenu instanceof CrafterMenu, "a crafter", x -> List.of());
            case "edit_book" -> new Own(ServerboundEditBookPacket.STREAM_CODEC, p -> p.getInventory().contains(s -> s.is(Items.WRITABLE_BOOK)), "a book and quill", x -> {
                ServerboundEditBookPacket book = (ServerboundEditBookPacket) x;
                List<String> texts = new ArrayList<>(book.pages());
                book.title().ifPresent(texts::add);
                return texts;
            });
            //? if >=26.1
            /*case "bundle_item_selected" -> new Own(net.minecraft.network.protocol.game.ServerboundSelectBundleItemPacket.STREAM_CODEC, p -> true, "a menu", x -> List.of());*/
            default -> null;
        };
    }
}
