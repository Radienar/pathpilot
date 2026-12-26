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

    /** At a given height, somewhere near an x/z position: how tunnels are run at an ore's best level. */
    static Goal level(int x, int z, int y, double range) {
        return new Goal() {
            public boolean reached(Pos p) {
                return Math.abs(p.y() - y) <= 2 && Math.hypot(p.x() - x, p.z() - z) <= range;
            }
            public double estimate(Pos p) {
                return Math.max(0, Math.hypot(p.x() - x, p.z() - z) - range) + 2 * Math.abs(p.y() - y);
            }
        };
    }

    /**
     * Stand where a dropped item gets picked up: in its cell or one beside it (the pickup box reaches that
     * far, even into a gap too low to enter), with the item at foot or head height.
     */
    static Goal pickup(Pos item) {
        return new Goal() {
            public boolean reached(Pos p) {
                return Math.abs(p.x() - item.x()) + Math.abs(p.z() - item.z()) <= 1
                        && (p.y() == item.y() || p.y() == item.y() - 1);
            }
            public double estimate(Pos p) {
                int up = item.y() - p.y();
                return Math.max(0, Math.hypot(p.x() - item.x(), p.z() - item.z()) - 1) + (up > 1 ? (up - 1) * 3 : Math.max(0, -up));
            }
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

    /** True if a player standing at p can see block t and reach it, even from a few blocks off. */
    static boolean canSee(Grid grid, Pos p, Pos t) {
        double ex = p.x() + 0.5, ey = p.y() + 1.62, ez = p.z() + 0.5;
        double dx = Math.max(t.x() + 0.15, Math.min(ex, t.x() + 0.85)) - ex;
        double dy = t.y() + 0.5 - ey;
        double dz = Math.max(t.z() + 0.15, Math.min(ez, t.z() + 0.85)) - ez;
        double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (length > 4.0) return false;
        for (double d = 0; d <= length; d += 0.05) {
            double f = d / length;
            Pos at = new Pos((int) Math.floor(ex + dx * f), (int) Math.floor(ey + dy * f),
                    (int) Math.floor(ez + dz * f));
            if (at.equals(t)) return true;
            Grid.Cell c = grid.cell(at);
            if (c == Grid.Cell.SOLID || c == Grid.Cell.BLOCKED) return false;
        }
        return true;
    }

    /** Like {@link #mine(Collection, java.util.function.Predicate)}, but also counts longer reaches. */
    static Goal mine(Grid grid, Pos target, java.util.function.Predicate<Pos> spotOk) {
        return new Goal() {
            public boolean reached(Pos p) {
                return spotOk.test(p) && (canReach(p, target) || canSee(grid, p, target));
            }
            public double estimate(Pos p) {
                // Height still to be climbed weighs extra, so the search builds up toward high blocks.
                int up = target.y() - p.y() - 2;
                return Math.max(0, p.distance(target) - 3) + Math.max(0, up) * 2;
            }
        };
    }

    /** Reached when any one of the goals is; the search then picks whichever is cheapest. */
    static Goal any(Collection<Goal> goals) {
        List<Goal> copy = List.copyOf(goals);
        return new Goal() {
            public boolean reached(Pos p) {
                for (Goal g : copy) if (g.reached(p)) return true;
                return false;
            }
            public double estimate(Pos p) {
                double best = Double.MAX_VALUE;
                for (Goal g : copy) best = Math.min(best, g.estimate(p));
                return best;
            }
        };
    }

    /** Stand within reach of a cell to put a block there, without standing in it. */
    static Goal place(Pos target) {
        return new Goal() {
            public boolean reached(Pos p) {
                return !p.equals(target) && !p.up().equals(target) && p.up().distance(target) <= 3.8;
            }
            public double estimate(Pos p) { return Math.max(0, p.up().distance(target) - 3.8); }
        };
    }

    /**
     * Stand on any of these cells. The estimate counts height to be climbed heavily, so the search
     * heads upward with a pillar instead of exploring all the flat ground first.
     */
    static Goal spots(Collection<Pos> spots) {
        java.util.Set<Pos> set = java.util.Set.copyOf(spots);
        return new Goal() {
            public boolean reached(Pos p) { return set.contains(p); }
            public double estimate(Pos p) {
                double best = Double.MAX_VALUE;
                for (Pos s : set) {
                    int up = s.y() - p.y();
                    best = Math.min(best, Math.hypot(s.x() - p.x(), s.z() - p.z()) + (up > 0 ? up * 14 : -up));
                }
                return best;
            }
        };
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
