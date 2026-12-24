package dev.pathpilot.core;

import java.util.Collection;
import java.util.List;

public interface Goal {
    boolean reached(Pos p);

    /** Estimated remaining cost. */
    double estimate(Pos p);

    static Goal block(Pos target) {
        return near(target, 0);
    }

    static Goal near(Pos target, double range) {
        return new Goal() {
            public boolean reached(Pos p) { return p.distance(target) <= range; }
            public double estimate(Pos p) { return Math.max(0, p.distance(target) - range); }
        };
    }

    /** Anywhere near an x/z position, at any height. Used for long-distance travel. */
    static Goal column(int x, int z, double range) {
        return new Goal() {
            public boolean reached(Pos p) { return Math.hypot(p.x() - x, p.z() - z) <= range; }
            public double estimate(Pos p) { return Math.max(0, Math.hypot(p.x() - x, p.z() - z) - range); }
        };
    }

    /** True when the player, standing at p, has a clear face of the block t to mine. */
    static boolean canReach(Pos p, Pos t) {
        int dx = Math.abs(t.x() - p.x()), dz = Math.abs(t.z() - p.z()), dy = t.y() - p.y();
        if (dx + dz == 1) return dy >= -1 && dy <= 2;
        return dx + dz == 0 && (dy == -1 || dy == 2);
    }

    /** True if mining this block would mean working underwater. */
    static boolean submerged(Grid grid, Pos ore) {
        if (grid.cell(ore.up()) == Grid.Cell.WATER) return true;
        Pos[] sides = {ore.down(), ore.add(1, 0, 0), ore.add(-1, 0, 0), ore.add(0, 0, 1), ore.add(0, 0, -1)};
        boolean wet = false;
        for (Pos side : sides) {
            Grid.Cell c = grid.cell(side);
            if (c == Grid.Cell.OPEN) return false;
            wet |= c == Grid.Cell.WATER;
        }
        return wet;
    }

    /** Get at least this far from every threat. */
    static Goal flee(Collection<Pos> threats, double distance) {
        List<Pos> copy = List.copyOf(threats);
        return new Goal() {
            private double nearest(Pos p) {
                double best = distance;
                for (Pos t : copy) best = Math.min(best, p.distance(t));
                return best;
            }
            public boolean reached(Pos p) { return nearest(p) >= distance; }
            public double estimate(Pos p) { return (distance - nearest(p)) * 1.5; }
        };
    }

    /** How many solid blocks lie on the straight line between two positions, counting up to limit. */
    static int solidBetween(Grid grid, Pos from, Pos to, int limit) {
        int steps = (int) Math.ceil(from.distance(to)), solid = 0;
        for (int i = 1; i < steps && solid < limit; i++) {
            double t = (double) i / steps;
            Pos p = new Pos((int) Math.round(from.x() + (to.x() - from.x()) * t),
                    (int) Math.round(from.y() + (to.y() - from.y()) * t),
                    (int) Math.round(from.z() + (to.z() - from.z()) * t));
            if (grid.cell(p) == Grid.Cell.SOLID) solid++;
        }
        return solid;
    }

    /** True if there is something to land on, and no lava, within 3 blocks under this block. */
    static boolean safeBelow(Grid grid, Pos block) {
        Pos p = block.down();
        for (int i = 0; i < 3; i++, p = p.down()) {
            if (grid.hazard(p)) return false;
            Grid.Cell c = grid.cell(p);
            if (c == Grid.Cell.SOLID || c == Grid.Cell.WATER) return true;
            if (c == Grid.Cell.BLOCKED) return false;
        }
        return false;
    }

    static Goal mine(Collection<Pos> targets) {
        return mine(targets, p -> true);
    }

    static Goal mine(Collection<Pos> targets, java.util.function.Predicate<Pos> spotOk) {
        List<Pos> copy = List.copyOf(targets);
        return new Goal() {
            public boolean reached(Pos p) { return spotOk.test(p) && copy.stream().anyMatch(t -> canReach(p, t)); }
            public double estimate(Pos p) {
                double best = Double.MAX_VALUE;
                for (Pos t : copy) best = Math.min(best, p.distance(t) - 1);
                return Math.max(0, best);
            }
        };
    }
}
