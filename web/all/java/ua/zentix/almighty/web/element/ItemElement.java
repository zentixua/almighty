package ua.zentix.almighty.web.element;

import net.minecraft.world.item.ItemStack;
import ua.zentix.almighty.web.layout.Size;
import ua.zentix.almighty.web.render.BodyRenderNodeProvider;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.render.RenderNode;

import java.util.List;
import java.util.function.Function;

/**
 * {@code <item count="3">minecraft:diamond_sword[enchantments={sharpness:5}]</item>}: an item of the game, as {@code /give}
 * writes it. Written for Almighty in place of ApricityUI's, which belongs to its containers.
 */
public final class ItemElement extends Element implements BodyRenderNodeProvider {
    public static final String TAG_NAME = "ITEM";
    /** Reads an item as {@code /give} does; an empty stack when it cannot. Set by the client part: the way differs by game version. */
    public static volatile Function<String, ItemStack> read = s -> ItemStack.EMPTY;

    private String shown;
    private ItemStack stack = ItemStack.EMPTY;

    public ItemElement(Document document) {
        super(document, TAG_NAME);
    }

    public ItemStack stack() {
        String text = getTextContent(), count = getAttribute("count");
        String now = count + " " + (text == null ? "" : text.trim());
        if (!now.equals(shown)) {
            shown = now;
            stack = text == null || text.isBlank() ? ItemStack.EMPTY : read.apply(text.trim());
            if (!stack.isEmpty() && count != null && count.matches("[0-9]{1,6}")) stack.setCount(Integer.parseInt(count));
        }
        return stack;
    }

    @Override
    public List<RenderNode> createBodyRenderNodes() {
        return List.of(new RenderNode.ElementBackgroundNode(this),
                new RenderNode.ItemNode(this, this::stack, () -> !stack().isEmpty(), this::scale, () -> 0, true, () -> null, () -> 0.0));
    }

    /** An item is 16 pixels in the game: as wide as the element makes it. */
    private double scale() {
        double width = Size.of(this).width();
        return width > 0 ? width / 16 : 1;
    }
}
