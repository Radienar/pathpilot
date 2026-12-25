package dev.pathpilot.core;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;

/**
 * All candidate ores as one goal, so a single search finds whichever is cheapest to reach. The spots each
 * can be mined from are worked out once, up front.
 */
public final class Targets implements Goal {
    private final Map<Pos, Pos> spots = new HashMap<>();
    private final List<Pos> ores;

    /** spotOk is given a standing place and the ore it would be mined from. */
    public Targets(Grid grid, Collection<Pos> candidates, BiPredicate<Pos, Pos> spotOk) {
        ores = List.copyOf(candidates);
        for (Pos ore : ores) {
            for (int x = -3; x <= 3; x++) {
                for (int y = -4; y <= 2; y++) {
                    for (int z = -3; z <= 3; z++) {
                        Pos p = ore.add(x, y, z);
                        if (!spots.containsKey(p) && spotOk.test(p, ore)
                                && (Goal.canReach(p, ore) || Goal.canSee(grid, p, ore))) {
                            spots.put(p, ore);
                        }
                    }
                }
            }
        }
    }

    /** The ore that can be mined from here, or null. */
    public Pos from(Pos spot) {
        return spots.get(spot);
    }

    @Override
    public boolean reached(Pos p) {
        return spots.containsKey(p);
    }

    /** Never more than the true cost, so the first ore found is the cheapest one. */
    @Override
    public double estimate(Pos p) {
        double best = Double.MAX_VALUE;
        for (Pos ore : ores) best = Math.min(best, p.distance(ore));
        return Math.max(0, best - 5);
    }
}
