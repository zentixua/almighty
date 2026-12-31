package ua.zentix.almighty.web.resource;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.web.style.FontShorthand;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Round gradients, in the colours a browser gives; and what {@code font:} stands for. */
final class RoundGradientTest {
    private static BufferedImage made(String css, int width, int height) {
        return RoundGradient.picture(RoundGradient.sized(RoundGradient.address(css, 0xFF000000), width, height));
    }

    private static void near(int want, int got) {
        for (int shift = 0; shift < 32; shift += 8) assertTrue(Math.abs((want >>> shift & 255) - (got >>> shift & 255)) < 12, Integer.toHexString(got) + " is not " + Integer.toHexString(want));
    }

    @Test
    void aPieStandsAtItsQuarters() {
        BufferedImage p = made("conic-gradient(red 25%, blue 0)", 100, 100);
        assertEquals(0xFFFF0000, p.getRGB(80, 20));
        assertEquals(0xFF0000FF, p.getRGB(80, 80));
        assertEquals(0xFF0000FF, p.getRGB(20, 20));
        assertEquals(0xFFFF0000, made("conic-gradient(from 0.5turn, red 90deg, blue 0)", 100, 100).getRGB(20, 80));
    }

    @Test
    void aRadialOneGoesToItsCorner() {
        BufferedImage p = made("radial-gradient(white, black)", 100, 100);
        near(0xFFFFFFFF, p.getRGB(50, 50));
        near(0xFF000000, p.getRGB(0, 0));
        near(0xFF4B4B4B, p.getRGB(0, 50));
        assertEquals(0xFF0000FF, made("radial-gradient(circle 10px at left top, red 100%, blue 0)", 100, 50).getRGB(20, 20));
        assertEquals(0xFFFF0000, made("radial-gradient(circle 10px at left top, red 100%, blue 0)", 100, 50).getRGB(2, 2));
        near(0x80FF0000, made("radial-gradient(circle 100px at 0 0, red, transparent)", 100, 100).getRGB(50, 0));
    }

    @Test
    void anAngleInAColourIsNoPlace() {
        near(0xFF00FF00, made("conic-gradient(hsl(120deg 100% 50%) 90deg, blue 0)", 100, 100).getRGB(80, 20));
    }

    @Test
    void aStraightOneMixesPixelsAndParts() {
        var stops = ua.zentix.almighty.web.parser.Gradient.parse("linear-gradient(90deg, red 0%, blue 40px, lime 100%)", 0).scaledTo(100, 10).stops();
        assertEquals("0.0 0.4 1.0", stops.get(0).position + " " + stops.get(1).position + " " + stops.get(2).position);
        stops = ua.zentix.almighty.web.parser.Gradient.parse("linear-gradient(90deg, red 60px, blue 30%)", 0).scaledTo(100, 10).stops();
        assertEquals("0.6 0.6", stops.get(0).position + " " + stops.get(1).position);
    }

    @Test
    void itsAddressIsNoneAPageCanName() {
        assertEquals("", ua.zentix.almighty.web.loader.Loader.resolve("", "gradient:0:conic-gradient(red,blue)@12000x12000x1"));
        assertEquals(1, RoundGradient.picture("gradient:0:conic-gradient(red,blue)@12000x12000x1").getWidth());
    }

    @Test
    void whatIsNoneIsEmptyAndNeverAnError() {
        assertNull(RoundGradient.address("linear-gradient(red, blue)", 0));
        for (String css : new String[]{"radial-gradient()", "conic-gradient(red)", "radial-gradient(circle at, red, blue)", "conic-gradient(from x, red, blue)", "repeating-radial-gradient(red, red 0)", "radial-gradient(circle 0px, red, blue)"}) {
            RoundGradient.picture(RoundGradient.sized(RoundGradient.address(css, 0), 9, 9));
        }
    }

    @Test
    void aFontInOneLine() {
        assertEquals("{font-style=italic, font-weight=bold, font-size=14px, line-height=1.4, font-family=\"Some Font\", sans-serif}", FontShorthand.expand("italic bold 14px/1.4 \"Some Font\", sans-serif").toString());
        assertEquals("{font-style=normal, font-weight=600, font-size=2em, line-height=normal, font-family=monospace}", FontShorthand.expand("600 2em monospace").toString());
        for (String none : new String[]{"", "inherit", "14px", "bold", "bold bold bold bold bold 1px x"}) assertEquals("{}", FontShorthand.expand(none).toString(), none);
    }
}
