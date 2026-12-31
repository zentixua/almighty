package ua.zentix.almighty.bot;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * What the keys do to a flying body, read from the game each tick, and how to stop with them. Vanilla
 * ({@code LivingEntity.travel}, {@code Player.travel}) adds a key's push to the speed, moves the body by it and keeps a part
 * for the next tick. So with the keys up it glides {@code speed / lost} further, and one press moves the end of the glide by
 * {@code push / lost}, whenever it is made.
 * For flight in the air: a body counts as on the ground, which slows it more, only while something presses it down, and {@link FlyTo}
 * holds no key against a floor. What is left is the one tick of touching down or taking off, whose glide comes out a little shorter.
 *
 * @param kept the part of its speed across the body keeps each tick
 * @param push the speed a key across adds in a tick; sprinting forward adds twice that
 * @param pushUp the speed the keys up and down add in a tick; not changed by sprinting
 */
record Flight(double kept, double push, double pushUp) {
    private static final double KEPT = 0.91, KEPT_UP = 0.6;
    /** Vanilla's damping of a key's impulse, and what is left of one while an item is in use. */
    private static final double KEY = 0.98, USING = 0.2;
    /** Ticks of braking looked ahead at most; a body has lost all but its last thousandth by then. */
    private static final int AHEAD = 200;

    static Flight of(ServerPlayer p) {
        double kept = KEPT, speed = p.getAbilities().getFlyingSpeed();
        //? if >=26.4
        /*kept = 1 - (1 - KEPT) * p.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.AIR_DRAG_MODIFIER);*/
        // No drag at all, or nothing kept, would make a glide endless or a brake beyond reckoning: just short of both the keys answer the same.
        return new Flight(Math.clamp(kept, 0.01, 0.999), speed * KEY * (p.isUsingItem() ? USING : 1), speed * 3);
    }

    double lost() {
        return 1 - kept;
    }

    /** How far a body at this speed goes on with the keys up. */
    double glide(double speed) {
        return speed / lost();
    }

    static double glideUp(double speed) {
        return speed / (1 - KEPT_UP);
    }

    /** How far one press carries the body, its glide included; also the speed at which a held key adds what the air takes. */
    double tap() {
        return push / lost();
    }

    double tapUp() {
        return pushUp / (1 - KEPT_UP);
    }

    /** The speed flight comes to with the key held. */
    double top(boolean sprint) {
        return tap() * (sprint ? 2 : 1);
    }

    /**
     * The most a body may move in this tick and still stop within {@code way} blocks, this tick's included, with the opposite key
     * held from the next tick on. Reckoned back from the stop, tick by tick; between two ticks it is in proportion.
     */
    double fastest(double way) {
        double speed = 0;
        for (int i = 0; i < AHEAD; i++) {
            double before = (speed + push) / kept;
            if (before >= way) return speed + (before - speed) * way / before;
            way -= before;
            speed = before;
        }
        return speed;
    }

    /**
     * The next press towards a glide that ends at the point, null for no key. Pushes add up whatever their order, and each is as
     * long as the other: presses along the need take it down to less than two of them, and two at an angle make up the rest. That
     * is exact, where presses along one line end only at every {@link #tap}.
     *
     * @param nx,nz the push that is needed in all
     * @param dx,dz where the point is: of the two ways the first press can go, the one nearer to it is taken
     * @param enough how much of the need may stay
     */
    Vec3 settle(double nx, double nz, double dx, double dz, double enough) {
        return Math.hypot(nx, nz) <= enough ? null : first(nx, nz, dx, dz, push, enough);
    }

    /** The next press to stand still, wherever that is, null for no key: as {@link #settle}, but the air takes its part of the speed between the two. */
    Vec3 stop(Vec3 v) {
        double second = push / kept;
        return v.horizontalDistance() <= second - push ? null : first(-v.x, -v.z, 0, 0, second, push / 500);
    }

    /** The first press of a need that one more press of the length {@code second} is to finish: the angle at the corner of that triangle. */
    private Vec3 first(double nx, double nz, double dx, double dz, double second, double enough) {
        double need = Math.hypot(nx, nz);
        if (need >= push + second || Math.abs(need - push) <= enough) return new Vec3(nx, 0, nz);
        double along = Math.clamp((push * push + need * need - second * second) / (2 * push * need), -1, 1);
        double aside = Math.sqrt(1 - along * along) * (dz * nx - dx * nz >= 0 ? 1 : -1);
        return new Vec3((nx * along - nz * aside) / need, 0, (nz * along + nx * aside) / need);
    }
}
