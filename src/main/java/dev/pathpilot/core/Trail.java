package dev.pathpilot.core;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Where the player has recently been, to discourage doubling back and to notice going in circles. */
public final class Trail {
    private static final int LENGTH = 240, TOO_OFTEN = 5;
    private final ArrayDeque<Pos> steps = new ArrayDeque<>();
    private final Map<Pos, Integer> visits = new HashMap<>();

    /** Record the cell now stood in. True when it has been entered so often that this is a loop. */
    public boolean visit(Pos p) {
        if (p.equals(steps.peekLast())) return false;
        steps.addLast(p);
        int count = visits.merge(p, 1, Integer::sum);
        if (steps.size() > LENGTH) visits.computeIfPresent(steps.removeFirst(), (k, n) -> n > 1 ? n - 1 : null);
        return count >= TOO_OFTEN;
    }

    public Set<Pos> cells() {
        return visits.keySet();
    }

    public void clear() {
        steps.clear();
        visits.clear();
    }
}
