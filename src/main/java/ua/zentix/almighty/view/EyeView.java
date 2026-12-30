package ua.zentix.almighty.view;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.GlowItemFrame;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import ua.zentix.almighty.bot.Eye;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.work.Budget;
import ua.zentix.almighty.world.Rays;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;

/**
 * Eye image: perspective, one block ray per pixel (map block color; faces brighter on top, darker below and on
 * the sides, as in the game; sky light accounts for time of day, plus light sources; distant haze), entities as
 * colored boxes by kind, translucent water and tinted glass. Unloaded chunks are a checkerboard. Crosshair at
 * the center. Blocks are read on the server thread in portions within the tick budget ({@link View});
 * the image comes with what {@link Eye} sees without it.
 */
public final class EyeView extends View {
    public static final int MAX_WIDTH = 480, MAX_HEIGHT = 270, MAX_DISTANCE = 256, MAX_BOXES = 128, MAX_PICTURES = 512;
    private static final int GLASS = 0xF0FAFF, WATER = 0x3F76E4, LAVA = 0xFF6A00;

    /** Face axes of a map picture: flat (no face shading), and on a glow frame also fully lit. */
    private static final int FLAT = -1, GLOWING = -2;

    /** Pixels a thing may cover, both ends included: a pixel asks only the things whose frame holds it. */
    private record Frame(int x0, int y0, int x1, int y1) {
        boolean holds(int i, int j) {
            return i >= x0 && i <= x1 && j >= y0 && j <= y1;
        }
    }

    private record Box(AABB box, int colour, Frame at) {}

    /**
     * A filled map on an item frame, as a player sees it: a 1x1 picture on the frame's front face ({@code centre},
     * facing {@code normal}; {@code right} and {@code down} span it in the picture's own orientation), its 128x128
     * packed map colours; {@code glow}: a glow frame, lit fully.
     */
    private record Picture(Vec3 centre, Vec3 normal, Vec3 right, Vec3 down, byte[] colours, boolean glow, Frame at) {}

    private final ServerLevel level;
    private final Eye.Camera cam;
    private final int width, height;
    private final double distance;
    private final JsonObject seen;
    private final List<Box> boxes = new ArrayList<>();
    private final List<Picture> pictures = new ArrayList<>();
    private final Png png;
    private Rays.Chunks chunks;
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    private final int sky;
    private final float ambient;
    private final int darken;
    private int next;

    /** {@code self} is the viewer (excluded from the image, along with its vehicle); null means a free camera. */
    public EyeView(ServerLevel level, Eye.Camera cam, int width, int height, double distance, Entity self, JsonObject seen) {
        this(level, cam, width, height, distance, self, seen, e -> true);
    }

    /** {@code shown}: which entities the picture draws (without observe.players, no players but bots). */
    private final Predicate<Entity> shown;

    public EyeView(ServerLevel level, Eye.Camera cam, int width, int height, double distance, Entity self, JsonObject seen,
                   Predicate<Entity> shown) {
        super("eye");
        this.shown = shown;
        this.level = level;
        this.cam = cam;
        this.width = width;
        this.height = height;
        this.distance = distance;
        this.seen = seen;
        this.png = new Png(width, height);
        this.darken = level.getSkyDarken();
        this.ambient = level.dimensionType().ambientLight();
        if (!level.dimensionType().hasSkyLight()) sky = Mc.ultraWarm(level) ? 0x3A0E0A : 0x140F1E;
        else sky = lerp(0x0B1020, 0x7BA4FF, 1.0 - darken / 11.0);
        collect(self);
    }

    /** Entities within image range as boxes, maps on item frames as their pictures. */
    private void collect(Entity self) {
        AABB around = new AABB(cam.eye(), cam.eye()).inflate(distance);
        Entity root = self == null ? null : self.getRootVehicle();
        // A map on a frame is drawn as its picture, also on an invisible frame (a player still sees the map there;
        // game 07.12: a screen of maps on invisible frames looked black).
        // Nearest first, each frame's map resolved once (the first read of a map not yet in memory reads its file, as a
        // player's client asking for it would); a picture is a cheap rectangle test per pixel, so its cap is larger than
        // the boxes'. Only a frame that got its picture leaves the boxes: past the cap it is still drawn as a box.
        List<Entity> frames = new ArrayList<>(level.getEntities(self, around, e -> e instanceof ItemFrame));
        frames.sort(Comparator.comparingDouble(e -> e.distanceToSqr(cam.eye())));
        java.util.Set<Entity> drawn = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (Entity e : frames) {
            if (pictures.size() >= MAX_PICTURES) break;
            if (e instanceof ItemFrame f && picture(f)) drawn.add(e);
        }
        List<Entity> found = new ArrayList<>(level.getEntities(self, around, e -> !e.isSpectator() && !e.isInvisible() && !drawn.contains(e)
                && (root == null || e.getRootVehicle() != root) && shown.test(e)));
        found.sort(Comparator.comparingDouble(e -> e.distanceToSqr(cam.eye())));
        for (Entity e : found) {
            if (boxes.size() >= MAX_BOXES) break;
            AABB b = e.getBoundingBox();
            Vec3[] corners = new Vec3[8];
            for (int i = 0; i < 8; i++) {
                corners[i] = new Vec3((i & 1) == 0 ? b.minX : b.maxX, (i & 2) == 0 ? b.minY : b.maxY, (i & 4) == 0 ? b.minZ : b.maxZ);
            }
            Frame at = frame(corners);
            if (at != null) boxes.add(new Box(b, Eye.colour(e), at));
        }
    }

    /** Where in the picture points lie: the pixels around them all, one to spare on each side; null: off screen or behind. */
    private Frame frame(Vec3... points) {
        int x0 = width, y0 = height, x1 = -1, y1 = -1, behind = 0;
        for (Vec3 p : points) {
            Vec3 c = p.subtract(cam.eye());
            double z = c.dot(cam.forward());
            if (z <= 0.05) {
                behind++;
                continue;
            }
            int px = (int) Math.floor((c.dot(cam.right()) / (z * cam.tanH()) + 1) / 2 * width);
            int py = (int) Math.floor((1 - c.dot(cam.up()) / (z * cam.tanV())) / 2 * height);
            x0 = Math.min(x0, px);
            x1 = Math.max(x1, px);
            y0 = Math.min(y0, py);
            y1 = Math.max(y1, py);
        }
        // A corner behind the eye has no place in the picture: the whole of it, then, unless they all are.
        if (behind > 0 && behind < points.length) return new Frame(0, 0, width - 1, height - 1);
        if (x1 < 0 || y1 < 0 || x0 >= width || y0 >= height) return null;
        return new Frame(Math.max(0, x0 - 1), Math.max(0, y0 - 1), Math.min(width - 1, x1 + 1), Math.min(height - 1, y1 + 1));
    }

    /**
     * The map's colours on this frame (server data: {@code MapItemSavedData}), or null when it holds no map. A map is
     * any stack with a map id, as vanilla's frame renderer decides ({@code ItemFrame.getFramedMapId}).
     */
    private byte[] mapOf(ItemFrame f) {
        MapId id = f.getFramedMapId(f.getItem());
        if (id == null) return null;
        MapItemSavedData data = MapItem.getSavedData(id, level);
        return data == null ? null : data.colors;
    }

    /** A frame's map as a picture on its front face, oriented by its facing and rotation (90 degrees a step). */
    private boolean picture(ItemFrame f) {
        byte[] colours = mapOf(f);
        if (colours == null) return false;
        Direction facing = f.getDirection();
        Vec3 normal = new Vec3(facing.getStepX(), facing.getStepY(), facing.getStepZ());
        AABB b = f.getBoundingBox();
        // The front face of the frame: its box's side toward the facing.
        Vec3 centre = b.getCenter().add(normal.scale(0.5 * Math.abs(normal.x * b.getXsize() + normal.y * b.getYsize() + normal.z * b.getZsize()) + 0.001));
        // Up in the picture: world up on a wall, north on the floor, south on a ceiling (vanilla's rotation 0).
        Vec3 up = facing.getAxis() != Direction.Axis.Y ? new Vec3(0, 1, 0)
                : facing == Direction.UP ? new Vec3(0, 0, -1) : new Vec3(0, 0, 1);
        Vec3 right = normal.scale(-1).cross(up);
        // Each rotation step turns the picture 90 degrees clockwise as the viewer sees it.
        for (int k = f.getRotation() % 4; k > 0; k--) {
            Vec3 oldUp = up;
            up = right;
            right = oldUp.scale(-1);
        }
        Vec3 down = up.scale(-1);
        Vec3[] corners = new Vec3[4];
        for (int i = 0; i < 4; i++) corners[i] = centre.add(right.scale((i & 1) == 0 ? -0.5 : 0.5)).add(down.scale((i & 2) == 0 ? -0.5 : 0.5));
        Frame at = frame(corners);
        // Off screen: nothing to draw, and nothing to box either.
        if (at != null) pictures.add(new Picture(centre, normal, right, down, colours, f instanceof GlowItemFrame, at));
        return true;
    }

    /** A packed map colour (id and shade, as the client draws it) to RGB; 0 for a transparent texel. */
    static int mapRgb(byte packed) {
        int id = packed & 255;
        if (id < 4) return 0;
        // As MapView shades a map; not MapColor.getColorFromPackedId, whose channel order differs between game versions.
        return Png.shade(MapColor.byId(id >> 2).col, MapColor.Brightness.byId(id & 3).modifier / 255.0);
    }

    @Override
    protected void step(Budget budget) {
        running();
        chunks = new Rays.Chunks(level, 32);
        do {
            int i = next % width, j = next / width;
            png.set(i, j, pixel(i, j));
            if (++next == width * height) {
                complete();
                return;
            }
        } while (budget.left());
    }

    private int pixel(int i, int j) {
        double sx = (i + 0.5) / width * 2 - 1, sy = 1 - (j + 0.5) / height * 2;
        Vec3 dir = cam.forward().add(cam.right().scale(sx * cam.tanH())).add(cam.up().scale(sy * cam.tanV())).normalize();
        // The entity is the nearest object at this pixel.
        double entityT = Double.MAX_VALUE;
        int entityColour = 0, entityAxis = 1;
        for (Box b : boxes) {
            if (!b.at.holds(i, j)) continue;
            double[] hit = slab(b.box, cam.eye(), dir);
            if (hit != null && hit[0] < entityT) {
                entityT = hit[0];
                entityColour = b.colour;
                entityAxis = (int) hit[1];
            }
        }
        // A map picture in front of everything else at this pixel is what the eye sees there (flat, not face-shaded).
        for (Picture p : pictures) {
            if (!p.at.holds(i, j)) continue;
            double facing = dir.dot(p.normal);
            if (facing >= -1e-6) continue;
            double t = p.centre.subtract(cam.eye()).dot(p.normal) / facing;
            if (t <= 0 || t >= entityT) continue;
            Vec3 on = cam.eye().add(dir.scale(t)).subtract(p.centre);
            double u = on.dot(p.right) + 0.5, v = on.dot(p.down) + 0.5;
            if (u < 0 || u >= 1 || v < 0 || v >= 1) continue;
            int rgb = mapRgb(p.colours[(int) (v * 128) * 128 + (int) (u * 128)]);
            if (rgb == 0) continue;
            entityT = t;
            entityColour = rgb;
            entityAxis = p.glow ? GLOWING : FLAT;
        }
        return march(dir, entityT, entityColour, entityAxis);
    }

    /**
     * Ray through cells (DDA): the first cell with a shape is a hit (full cube immediately, partial block by shape);
     * glass and other blocks without map color tint and continue; water continues with coloring; lava is a surface.
     */
    private int march(Vec3 dir, double entityT, int entityColour, int entityAxis) {
        Vec3 eye = cam.eye();
        int x = Mth.floor(eye.x), y = Mth.floor(eye.y), z = Mth.floor(eye.z);
        int stepX = dir.x > 0 ? 1 : -1, stepY = dir.y > 0 ? 1 : -1, stepZ = dir.z > 0 ? 1 : -1;
        double dx = Math.abs(1 / dir.x), dy = Math.abs(1 / dir.y), dz = Math.abs(1 / dir.z);
        double tx = (dir.x > 0 ? x + 1 - eye.x : eye.x - x) * dx;
        double ty = (dir.y > 0 ? y + 1 - eye.y : eye.y - y) * dy;
        double tz = (dir.z > 0 ? z + 1 - eye.z : eye.z - z) * dz;
        int minY = Mc.minBuildHeight(level), maxY = Mc.maxBuildHeight(level) - 1;
        double t = 0, waterFrom = -1, water = 0;
        int axis = -1;
        boolean glass = false;
        double limit = Math.min(distance, entityT);
        while (t <= limit) {
            if (y >= minY && y <= maxY) {
                BlockState state = chunks.state(x, y, z);
                if (state == null) return tone(((x >> 2) + (z >> 2) & 1) == 0 ? 0x303030 : 0x484848, t, glass, water);
                if (state.isAir()) {
                    if (waterFrom >= 0) {
                        water += t - waterFrom;
                        waterFrom = -1;
                    }
                    if (chunks.empty()) {
                        // Nothing but air to the end of the section: to its last cell on the way at once, the step below leaves it.
                        int nx = left(x, stepX), ny = left(y, stepY), nz = left(z, stepZ);
                        double end = Math.min(crossing(tx, dx, nx), Math.min(crossing(ty, dy, ny), crossing(tz, dz, nz)));
                        nx = before(end, tx, dx, nx);
                        ny = before(end, ty, dy, ny);
                        nz = before(end, tz, dz, nz);
                        x += stepX * nx;
                        y += stepY * ny;
                        z += stepZ * nz;
                        if (nx > 0) tx += nx * dx;
                        if (ny > 0) ty += ny * dy;
                        if (nz > 0) tz += nz * dz;
                    }
                } else {
                    pos.set(x, y, z);
                    LevelChunk chunk = chunks.at(x, z);
                    FluidState fluid = state.getFluidState();
                    boolean wet = !fluid.isEmpty() && fluid.is(FluidTags.WATER);
                    if (wet && waterFrom < 0) waterFrom = t;
                    if (!wet && waterFrom >= 0) {
                        water += t - waterFrom;
                        waterFrom = -1;
                    }
                    if (!fluid.isEmpty() && fluid.is(FluidTags.LAVA)) return surface(LAVA, axis, stepY, 15, t, glass, water);
                    VoxelShape shape = state.getShape(chunk, pos);
                    double hitT = -1;
                    int hitAxis = axis;
                    if (shape == Shapes.block()) {
                        hitT = t;
                    } else if (!shape.isEmpty()) {
                        Vec3 from = eye.add(dir.scale(t)), to = eye.add(dir.scale(Math.min(t + 1.8, limit + 1.8)));
                        BlockHitResult r = shape.clip(from, to, pos);
                        if (r != null) {
                            hitT = r.getLocation().distanceTo(eye);
                            hitAxis = r.getDirection().getAxis().ordinal();
                        }
                    }
                    if (hitT >= 0 && hitT <= limit) {
                        MapColor colour = state.getMapColor(chunk, pos);
                        if (colour == MapColor.NONE) {
                            glass = true;
                        } else {
                            if (waterFrom >= 0) water += hitT - waterFrom;
                            return surface(colour.col, hitAxis, stepY, light(x, y, z, hitAxis, stepX, stepY, stepZ), hitT, glass, water);
                        }
                    }
                }
            } else if ((y < minY && stepY < 0) || (y > maxY && stepY > 0)) {
                break;
            }
            if (tx < ty && tx < tz) {
                x += stepX;
                t = tx;
                tx += dx;
                axis = 0;
            } else if (ty < tz) {
                y += stepY;
                t = ty;
                ty += dy;
                axis = 1;
            } else {
                z += stepZ;
                t = tz;
                tz += dz;
                axis = 2;
            }
        }
        if (waterFrom >= 0) water += Math.min(t, limit) - waterFrom;
        if (entityT <= distance) {
            BlockPos at = BlockPos.containing(eye.add(dir.scale(entityT)));
            int l = Math.max(level.getBrightness(LightLayer.SKY, at) - darken, level.getBrightness(LightLayer.BLOCK, at));
            // A glow frame's map is fully lit (vanilla draws it at full light); any other in the light where it hangs.
            int lit = entityAxis == GLOWING ? 15 : Math.max(l, 6);
            return surface(entityColour, entityAxis, stepY, lit, entityT, glass, water);
        }
        return tone(sky, distance, glass, water);
    }

    /** Cells after this one in its section, the way the ray goes. */
    private static int left(int at, int step) {
        return step > 0 ? 15 - (at & 15) : at & 15;
    }

    /** Where the ray crosses its {@code n}th border from the next one ({@code first}) on; never, along an axis it does not move on. */
    private static double crossing(double first, double apart, int n) {
        return Double.isInfinite(apart) ? Double.POSITIVE_INFINITY : first + n * apart;
    }

    /** How many of the next {@code most} borders it crosses before {@code end}. */
    private static int before(double end, double first, double apart, int most) {
        return Double.isInfinite(apart) || first >= end ? 0 : Math.min(most, (int) Math.ceil((end - first) / apart));
    }

    /** Light at the face: in the cell from which the ray entered the block. */
    private int light(int x, int y, int z, int axis, int stepX, int stepY, int stepZ) {
        BlockPos p = switch (axis) {
            case 0 -> new BlockPos(x - stepX, y, z);
            case 1 -> new BlockPos(x, y - stepY, z);
            case 2 -> new BlockPos(x, y, z - stepZ);
            default -> new BlockPos(x, y, z);
        };
        return Math.max(level.getBrightness(LightLayer.SKY, p) - darken, level.getBrightness(LightLayer.BLOCK, p));
    }

    /** Face: side shading (top 1, bottom 0.5, north/south 0.8, west/east 0.6), light, haze, water and glass. */
    private int surface(int colour, int axis, int stepY, int light, double t, boolean glass, double water) {
        double face = switch (axis) {
            case 0 -> 0.6;
            case 1 -> stepY < 0 ? 1.0 : 0.5;
            case 2 -> 0.8;
            default -> 1.0;
        };
        return tone(Png.shade(colour, face * brightness(light)), t, glass, water);
    }

    /** Brightness by light level: the game's curve (including dimension ambient light) and "default" brightness. */
    private double brightness(int light) {
        float f = Math.clamp(light, 0, 15) / 15.0F;
        double curve = f / (4.0F - 3.0F * f);
        curve = Mth.lerp(ambient, curve, 1.0);
        double gamma = 1 - Math.pow(1 - curve, 4);
        return Math.max(0.06, Mth.lerp(0.5, curve, gamma));
    }

    private int tone(int colour, double t, boolean glass, double water) {
        if (water > 0) colour = lerp(colour, WATER, Math.min(0.85, 0.25 + water / 12));
        if (glass) colour = lerp(colour, GLASS, 0.33);
        double fog = Math.clamp((t - 0.6 * distance) / (0.4 * distance), 0, 1);
        return lerp(colour, sky, fog);
    }

    private static int lerp(int a, int b, double k) {
        int r = (int) Mth.lerp(k, a >> 16 & 255, b >> 16 & 255);
        int g = (int) Mth.lerp(k, a >> 8 & 255, b >> 8 & 255);
        int bl = (int) Mth.lerp(k, a & 255, b & 255);
        return r << 16 | g << 8 | bl;
    }

    /** Ray and box: {entry distance, entry face axis}; null for a miss or a box behind the ray. */
    private static double[] slab(AABB b, Vec3 o, Vec3 d) {
        double tmin = Double.NEGATIVE_INFINITY, tmax = Double.POSITIVE_INFINITY;
        int axis = 1;
        double[] lo = {b.minX, b.minY, b.minZ}, hi = {b.maxX, b.maxY, b.maxZ}, org = {o.x, o.y, o.z}, dir = {d.x, d.y, d.z};
        for (int a = 0; a < 3; a++) {
            if (Math.abs(dir[a]) < 1e-12) {
                if (org[a] < lo[a] || org[a] > hi[a]) return null;
                continue;
            }
            double t1 = (lo[a] - org[a]) / dir[a], t2 = (hi[a] - org[a]) / dir[a];
            double near = Math.min(t1, t2), far = Math.max(t1, t2);
            if (near > tmin) {
                tmin = near;
                axis = a;
            }
            tmax = Math.min(tmax, far);
            if (tmin > tmax) return null;
        }
        if (tmax < 0) return null;
        return new double[] {Math.max(0, tmin), axis};
    }

    private void complete() {
        // Crosshair: white with a dark outline, visible on any background.
        int cx = width / 2, cy = height / 2;
        for (int k = -4; k <= 4; k++) {
            if (k == 0) continue;
            mark(cx + k, cy, 0xFFFFFF);
            mark(cx, cy + k, 0xFFFFFF);
        }
        legend.add("seen", seen);
        legend.addProperty("pixels", width + "×" + height);
        legend.addProperty("fov_vertical", cam.fov());
        legend.addProperty("distance", distance);
        legend.addProperty("colours", "blocks in map colours, lit as there; boxes are entities: red player, purple hostile mob, yellow other living, white item, "
                + "orange projectile, light blue other; blue film water, whitish film glass; checkerboard: chunk not loaded");
        image(png, 0, 0, 0);
        finish();
    }

    /** Tests (a seam: the job path slices the same {@link #step}): the whole picture at once on the server thread, outside the tick budget. */
    public Png drawAll() {
        while (next < width * height) step(new Budget(() -> 0L, Long.MAX_VALUE / 2));
        return png;
    }

    private void mark(int x, int y, int colour) {
        if (x >= 0 && x < width && y >= 0 && y < height) png.set(x, y, colour);
    }

    @Override
    protected void details(JsonObject out) {
        out.addProperty("pixels_done", next);
        out.addProperty("pixels", width * height);
    }
}
