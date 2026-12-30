package ua.zentix.almighty.client.program;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import ua.zentix.almighty.client.ClientConfig;
import ua.zentix.almighty.client.ClientMc;

import java.util.List;

/** The player's list of the server's programs, from the pause menu: stop one, or let servers run none at all. */
public final class ProgramsScreen extends Screen {
    private static final int BUTTON = 150, STEP = 22;
    private final Screen parent;
    private List<String> shown = List.of();

    private ProgramsScreen(Screen parent) {
        super(Component.translatable("almighty.programs.title"));
        this.parent = parent;
    }

    /** The pause menu's button, or null when no program runs and none could be stopped. */
    public static Button button(Screen pause) {
        int n = Programs.names().size();
        if (n == 0) return null;
        return Button.builder(Component.translatable("almighty.programs.button", n),
                b -> ClientMc.setScreen(Minecraft.getInstance(), new ProgramsScreen(pause))).bounds(4, 4, 120, 20).build();
    }

    @Override
    protected void init() {
        int x = width / 2 - BUTTON - 2, y = Math.max(20, height / 2 - 110);
        addRenderableWidget(new StringWidget(0, y - 14, width, 10, getTitle(), font));
        addRenderableWidget(CycleButton.onOffBuilder(ClientConfig.PROGRAMS.get()).create(x, y, 2 * BUTTON + 4, 20,
                Component.translatable("almighty.programs.allow"), (b, on) -> {
                    ClientConfig.PROGRAMS.set(on);
                    ClientConfig.save.run();
                }));
        List<String> names = shown = Programs.names();
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i);
            Button stop = Button.builder(Component.translatable("almighty.programs.stop", name), b -> Programs.stopped(name)).bounds(x + i % 2 * (BUTTON + 4), y + STEP * (1 + i / 2), BUTTON, 20).build();
            stop.setTooltip(Tooltip.create(Component.literal(name)));
            addRenderableWidget(stop);
        }
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(width / 2 - BUTTON / 2, y + STEP * (1 + Programs.MAX / 2) + 4, BUTTON, 20).build());
    }

    /** A program started or ended meanwhile: the list says so. */
    @Override
    public void tick() {
        if (!shown.equals(Programs.names())) rebuildWidgets();
    }

    @Override
    public void onClose() {
        ClientMc.setScreen(Minecraft.getInstance(), parent);
    }
}
