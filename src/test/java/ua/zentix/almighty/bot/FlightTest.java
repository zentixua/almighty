package ua.zentix.almighty.bot;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The promises of {@link Flight} by vanilla's own law, tick by tick, for bodies of any speed. */
class FlightTest {
    private static final double[] SPEEDS = {0.01, 0.05, 0.2, 1};

    private static Flight flight(double speed) {
        return new Flight(0.91, speed * 0.98, speed * 3);
    }

    /** The opposite key, held from the next tick on, stops the body within the way, and hardly short of it. */
    @Test
    void theFastestStillStopsInTime() {
        for (double speed : SPEEDS) {
            Flight f = flight(speed);
            for (double way = 0.1; way < 60; way *= 1.3) {
                double v = f.fastest(way), at = 0;
                while (v > 0) {
                    at += v;
                    v = v * f.kept() - f.push();
                }
                assertEquals(way, at, 1.0E-6, "speed " + speed);
            }
        }
    }

    /** Whatever is needed, the presses add up to it: along it first, then two at an angle, and no more. */
    @Test
    void aGlideEndsAtThePoint() {
        for (double speed : SPEEDS) {
            Flight f = flight(speed);
            for (double need = 0.01; need < 6; need += 0.07) {
                double x = need * f.push(), z = 0;
                int presses = 0;
                for (Vec3 way; (way = f.settle(x, z, 0, 1, f.push() / 1000)) != null; presses++) {
                    Vec3 push = way.normalize().scale(f.push());
                    x -= push.x;
                    z -= push.z;
                    assertTrue(presses <= Math.max(2, Math.ceil(need)), "speed " + speed + ", " + need + " presses needed");
                }
            }
        }
    }

    /** Two presses end any speed under about two presses' worth; what the air takes in between is counted. */
    @Test
    void twoPressesEndASpeed() {
        for (double speed : SPEEDS) {
            Flight f = flight(speed);
            for (double part = 0.2; part < 1.9; part += 0.1) {
                Vec3 v = new Vec3(0.6, 0, -0.8).scale(part * f.push());
                for (int i = 0; i < 2; i++) {
                    Vec3 way = f.stop(v);
                    if (way != null) v = v.add(way.normalize().scale(f.push()));
                    v = v.scale(f.kept());
                }
                assertTrue(v.length() < f.push() / 100, "speed " + speed + ", " + part + ": " + v);
            }
        }
    }
}
