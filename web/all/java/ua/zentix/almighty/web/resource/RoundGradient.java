package ua.zentix.almighty.web.resource;

import ua.zentix.almighty.web.parser.CssString;
import ua.zentix.almighty.web.parser.Gradient;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code radial-gradient} and {@code conic-gradient} as a picture of the box they fill. Written for Almighty: ApricityUI paints
 * straight ones alone. Its address is the gradient itself and the size, so one that moves with time is another picture each frame, made at once.
 */
public final class RoundGradient {
    public static final String ADDRESS = "gradient:";
    /** The longest side: beyond it the picture is stretched, which a gradient hardly shows. */
    private static final int SIDE = 512;
    private static final Pattern LENGTH = Pattern.compile("(-?[\\d.]+)(px|%|)"), ANGLE = Pattern.compile("(-?[\\d.]+)(deg|turn|rad|grad)");

    private RoundGradient() {}

    /** The address of this image of a background, or null: it is none of these. */
    public static String address(String css, int currentColor) {
        String s = css.trim().toLowerCase(Locale.ROOT);
        return s.matches("(?s)(repeating-)?(radial|conic)-gradient\\(.*\\)") ? ADDRESS + currentColor + ":" + s : null;
    }

    /** The same for a box of this size. */
    public static String sized(String address, float width, float height) {
        double much = Math.max(1, Math.max(width, height) / SIDE);
        return address + "@" + Math.max(1, Math.round(width / much)) + "x" + Math.max(1, Math.round(height / much)) + "x" + much;
    }

    /** One written wrongly is clear. */
    public static BufferedImage picture(String address) {
        try {
            return made(address);
        } catch (RuntimeException wrong) {
            return new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        }
    }

    private static BufferedImage made(String address) {
        int at = address.lastIndexOf('@'), colon = address.indexOf(':', ADDRESS.length());
        String[] size = address.substring(at + 1).split("x");
        int width = Integer.parseInt(size[0]), height = Integer.parseInt(size[1]);
        double much = Double.parseDouble(size[2]);
        BufferedImage out = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        String css = address.substring(colon + 1, at);
        List<String> parts = CssString.splitTopLevel(css.substring(css.indexOf('(') + 1, css.lastIndexOf(')')), ',');
        boolean conic = css.contains("conic-gradient("), repeats = css.startsWith("repeating-");
        String first = parts.get(0).trim();
        boolean told = conic ? first.startsWith("from ") || first.startsWith("at ") : first.matches("(?s)(circle|ellipse|closest|farthest|at\\b|-?[\\d.]+(px|%)).*");
        if (parts.size() - (told ? 1 : 0) < 2) return out;
        String shape = told ? first : "";
        double[] middle = {width / 2.0, height / 2.0};
        int where = shape.startsWith("at ") ? 0 : shape.indexOf(" at ");
        if (where >= 0) {
            middle(shape.substring(shape.indexOf("at ") + 3).trim().split("\\s+"), middle, width, height, much);
            shape = shape.substring(0, where).trim();
        }
        double rx = 1, ry = 1, from = 0;
        if (conic) {
            Matcher angle = ANGLE.matcher(shape);
            if (angle.find()) from = turn(angle);
        } else {
            double[] radii = radii(shape, middle, width, height, much);
            rx = radii[0];
            ry = radii[1];
        }
        // Its colours and their places are read as a straight one's, whose length is the radius or the whole turn.
        StringBuilder line = new StringBuilder("linear-gradient(90deg");
        for (String stop : parts.subList(told ? 1 : 0, parts.size())) line.append(',').append(conic ? percents(stop) : stop);
        Gradient read = Gradient.parse(line.append(')').toString(), Integer.parseInt(address.substring(ADDRESS.length(), colon)));
        if (read == null || read.stops().isEmpty()) return out;
        List<Gradient.Stop> stops = read.stops();
        int n = stops.size();
        double[] places = new double[n];
        for (int i = 0; i < n; i++) places[i] = stops.get(i).absolutePx ? stops.get(i).position / (rx * much) : stops.get(i).position;
        double begin = places[0], end = places[n - 1];
        int[] pixels = ((DataBufferInt) out.getRaster().getDataBuffer()).getData();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                double dx = x + 0.5 - middle[0], dy = y + 0.5 - middle[1], t;
                if (conic) {
                    t = Math.atan2(dx, -dy) / (2 * Math.PI) - from;
                    t -= Math.floor(t);
                } else t = Math.hypot(dx / rx, dy / ry);
                if (repeats && end > begin) t = begin + (t - begin) - Math.floor((t - begin) / (end - begin)) * (end - begin);
                int i = 0, over = n;
                while (i < over) {
                    int half = (i + over) >>> 1;
                    if (places[half] <= t) i = half + 1;
                    else over = half;
                }
                if (i == 0 || i == n) pixels[y * width + x] = stops.get(i == 0 ? 0 : n - 1).color;
                else pixels[y * width + x] = mixed(stops.get(i - 1).color, stops.get(i).color, (t - places[i - 1]) / (places[i] - places[i - 1]));
            }
        }
        return out;
    }

    /** Between two colours, by how much there is of each: one that is clear lends no black. */
    private static int mixed(int a, int b, double t) {
        double alphaA = (a >>> 24) * (1 - t), alphaB = (b >>> 24) * t, alpha = alphaA + alphaB;
        if (alpha <= 0) return 0;
        int out = (int) Math.round(alpha) << 24;
        for (int shift = 0; shift < 24; shift += 8) out |= (int) Math.round(((a >> shift & 255) * alphaA + (b >> shift & 255) * alphaB) / alpha) << shift;
        return out;
    }

    private static double turn(Matcher angle) {
        double v = Double.parseDouble(angle.group(1));
        return switch (angle.group(2)) {
            case "turn" -> v;
            case "rad" -> v / (2 * Math.PI);
            case "grad" -> v / 400;
            default -> v / 360;
        };
    }

    /** The places of a conic stop as parts of the turn. */
    private static String percents(String stop) {
        return ANGLE.matcher(stop).replaceAll(m -> String.format(Locale.ROOT, "%.4f%%", turn((Matcher) m) * 100));
    }

    private static double length(String s, double whole, double much, double otherwise) {
        Matcher m = LENGTH.matcher(s);
        if (!m.matches()) return otherwise;
        double v = Double.parseDouble(m.group(1));
        return m.group(2).equals("%") ? v / 100 * whole : v / much;
    }

    private static void middle(String[] words, double[] middle, int width, int height, double much) {
        int side = 0;
        for (String w : words) {
            switch (w) {
                case "left" -> middle[0] = 0;
                case "right" -> middle[0] = width;
                case "top" -> middle[1] = 0;
                case "bottom" -> middle[1] = height;
                case "center" -> { }
                default -> middle[side] = length(w, side == 0 ? width : height, much, middle[side]);
            }
            side = 1;
        }
    }

    /** How far its last colour is, across and down. */
    private static double[] radii(String shape, double[] c, int width, int height, double much) {
        double left = Math.abs(c[0]), right = Math.abs(width - c[0]), up = Math.abs(c[1]), down = Math.abs(height - c[1]);
        double nearX = Math.min(left, right), nearY = Math.min(up, down), farX = Math.max(left, right), farY = Math.max(up, down);
        String size = shape.replaceAll("\\b(circle|ellipse)\\b", "").trim();
        boolean near = size.startsWith("closest"), corner = !size.endsWith("side");
        double rx, ry;
        if (!size.isEmpty() && !size.contains("-side") && !size.contains("-corner")) {
            String[] two = size.split("\\s+");
            rx = length(two[0], width, much, 1);
            ry = two.length > 1 ? length(two[1], height, much, 1) : rx;
        } else if (shape.contains("circle")) {
            rx = ry = corner ? Math.hypot(near ? nearX : farX, near ? nearY : farY) : near ? Math.min(nearX, nearY) : Math.max(farX, farY);
        } else {
            // Through the corner, in the proportions of the sides.
            rx = (near ? nearX : farX) * (corner ? Math.sqrt(2) : 1);
            ry = (near ? nearY : farY) * (corner ? Math.sqrt(2) : 1);
        }
        return new double[]{Math.max(rx, 1e-3), Math.max(ry, 1e-3)};
    }
}
