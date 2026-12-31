package ua.zentix.almighty.web.render;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.layout.LayoutClock;
import ua.zentix.almighty.web.resource.Pictures;

import java.awt.geom.Line2D;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the engine throws stays with its page, and what pages hold together has an end. */
final class PageGuardTest {
    @AfterEach
    void none() {
        PageGuard.fault = (d, e) -> {};
        PageGuard.layers = 0;
    }

    @Test
    void whatIsThrownIsTold() {
        List<Throwable> told = new ArrayList<>();
        PageGuard.fault = (d, e) -> told.add(e);
        for (Throwable t : List.of(new IllegalStateException(), new StackOverflowError(), new OutOfMemoryError(), new NoSuchMethodError(), new AssertionError())) {
            PageGuard.run(null, () -> {
                if (t instanceof Error e) throw e;
                throw (RuntimeException) t;
            });
            assertEquals(t, told.getLast());
        }
    }

    /** A wait for the computer's fonts, in a layout or in the drawing, ends no page; as long a one of its own does. */
    @Test
    void whatIsNotThePagesIsNotCounted() {
        for (boolean layout : new boolean[]{true, false}) {
            for (boolean own : new boolean[]{false, true}) {
                Document page = Document.create("test.html");
                PageGuard.run(page, () -> {
                    if (layout) assertTrue(LayoutClock.enter(page));
                    long from = System.nanoTime();
                    try {
                        Thread.sleep(1300);
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                    if (!own) LayoutClock.outside(System.nanoTime() - from);
                    if (layout) LayoutClock.leave();
                });
                boolean goes = LayoutClock.enter(page);
                if (goes) LayoutClock.leave();
                assertEquals(!own, goes, "layout " + layout + ", its own " + own);
            }
        }
    }

    @Test
    void layersHaveAnEnd() {
        assertThrows(IllegalStateException.class, () -> PageGuard.layer(PageGuard.MAX_DEEP));
        for (int i = 0; i < PageGuard.MAX_LAYERS; i++) PageGuard.layer(0);
        assertThrows(IllegalStateException.class, () -> PageGuard.layer(0));
    }

    @Test
    void dashesHaveAnEnd() {
        assertTrue(Pictures.dashes(new Line2D.Double(0, 0, 4_000, 0), new double[]{4, 4}, 0));
        assertFalse(Pictures.dashes(new Line2D.Double(0, 0, 1e12, 0), new double[]{4, 4}, 0));
        assertFalse(Pictures.dashes(new Line2D.Double(0, 0, 100, 0), new double[]{1e-6, 1e-6}, 0));
        assertFalse(Pictures.dashes(new Line2D.Double(0, 0, 100, 0), new double[]{4, 4}, 1e12));
        double[] many = new double[100_000];
        java.util.Arrays.fill(many, 0.001);
        assertFalse(Pictures.dashes(new Line2D.Double(0, 0, 4_000, 0), many, 0));
        assertFalse(Pictures.dashes(new Line2D.Double(0, 0, Double.NaN, 0), new double[]{4, 4}, 0));
    }

    @Test
    void aPagesPicturesHaveAnEnd() {
        assertFalse(Pictures.hold(null, Pictures.ALL));
        assertTrue(Pictures.hold(null, Pictures.ALL / 2));
        assertFalse(Pictures.hold(null, 1));
        Pictures.release(null, Pictures.ALL / 2);
        assertTrue(Pictures.hold(null, 1));
        Pictures.release(null, 1);
    }
}
