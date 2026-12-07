package ua.zentix.almighty.gametest;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.bot.Eye;
import ua.zentix.almighty.view.EyeView;
import ua.zentix.almighty.view.Png;

import java.util.Arrays;

/**
 * What the eye view shows of vanilla content a player sees (game 07.12): a filled map on an item frame is drawn as its
 * picture, also on an invisible frame (a screen of maps on invisible, fixed frames once looked black); a frame holding
 * any other item keeps today's look (a box when visible, nothing when invisible); the picture is oriented as vanilla
 * draws it (not mirrored, turned by the frame's rotation).
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmViewGameTests {
    private GmViewGameTests() {}

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    /** A map whose every texel is bright red. */
    private static ItemStack redMap(ServerLevel level) {
        ItemStack map = MapItem.create(level, 0, 0, (byte) 0, false, false);
        MapItemSavedData data = MapItem.getSavedData(map, level);
        Arrays.fill(data.colors, (byte) (MapColor.COLOR_RED.id * 4 + 2));
        return map;
    }

    /** A map whose left half (u below 64) is red and right half blue: a mirrored or turned picture shows. */
    private static ItemStack halvesMap(ServerLevel level) {
        ItemStack map = MapItem.create(level, 0, 0, (byte) 0, false, false);
        MapItemSavedData data = MapItem.getSavedData(map, level);
        for (int i = 0; i < data.colors.length; i++) {
            data.colors[i] = (byte) ((i % 128 < 64 ? MapColor.COLOR_RED.id : MapColor.COLOR_BLUE.id) * 4 + 2);
        }
        return map;
    }

    private static ItemFrame frame(GameTestHelper h, BlockPos at, ItemStack item, boolean invisible) {
        ItemFrame f = new ItemFrame(h.getLevel(), h.absolutePos(at), Direction.NORTH);
        f.setItem(item);
        f.setInvisible(invisible);
        h.getLevel().addFreshEntity(f);
        return f;
    }

    /** The colour at a pixel beside the crosshair, looking south at the frame's centre from 3 blocks. */
    private static int seen(GameTestHelper h, int x) {
        return seen(h, x, 14);
    }

    /** The colour at column {@code px} of 32 (the map spans about 14 to 18 from there: the field of view is vertical), on the frame's middle row. */
    private static int seen(GameTestHelper h, int x, int px) {
        Vec3 eye = Vec3.atCenterOf(h.absolutePos(new BlockPos(x, 3, 4)));
        Eye.Camera cam = Eye.Camera.of(eye, 0, 0, 70, 32.0 / 18);
        Png png = new EyeView(h.getLevel(), cam, 32, 18, 32, null, new JsonObject()).drawAll();
        return png.get(px, 8);
    }

    private static boolean blue(int c) {
        int r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
        return b > 24 && b > 2 * r && b > g;
    }

    private static boolean red(int c) {
        int r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
        // The hue, not the brightness: a map takes the light where it hangs, which differs between test worlds.
        return r > 24 && r > 2 * g && r > 2 * b;
    }

    @GameTest(template = "floor", batch = "gm_view_maps", timeoutTicks = 200, skyAccess = true)
    public static void eyeViewDrawsMapsOnFramesInvisibleOnesToo(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        // Three walls of stone, a frame on the north face of each.
        for (int x : new int[] {2, 6, 10}) {
            for (int y = 2; y <= 4; y++) h.setBlock(new BlockPos(x, y, 8), Blocks.STONE);
        }
        check(!red(seen(h, 2)), "the bare wall is not red");
        ItemFrame invisible = frame(h, new BlockPos(2, 3, 7), redMap(level), true);
        ItemFrame visible = frame(h, new BlockPos(6, 3, 7), redMap(level), false);
        ItemFrame other = frame(h, new BlockPos(10, 3, 7), new ItemStack(Items.DIAMOND), false);
        try {
            int a = seen(h, 2), b = seen(h, 6), c = seen(h, 10);
            check(red(a), "a map on an invisible frame is drawn: " + Integer.toHexString(a));
            check(red(b), "a map on a visible frame is drawn: " + Integer.toHexString(b));
            check(!red(c), "a frame with another item keeps its box: " + Integer.toHexString(c));
            // Orientation: at rotation 0 the map's left half is on the viewer's left, as a player sees it (not mirrored);
            // two steps (180 degrees) put it on the right.
            visible.setItem(halvesMap(level));
            int left = seen(h, 6, 15), right = seen(h, 6, 17);
            check(red(left) && blue(right), "rotation 0: red left, blue right: " + Integer.toHexString(left) + " " + Integer.toHexString(right));
            visible.setRotation(2);
            left = seen(h, 6, 15);
            right = seen(h, 6, 17);
            check(blue(left) && red(right), "rotation 2: blue left, red right: " + Integer.toHexString(left) + " " + Integer.toHexString(right));
            h.succeed();
        } finally {
            invisible.discard();
            visible.discard();
            other.discard();
        }
    }
}
