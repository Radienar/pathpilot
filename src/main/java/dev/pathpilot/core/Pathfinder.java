package dev.pathpilot.core;

import dev.pathpilot.core.Grid.Cell;
import java.util.*;

/** A* over standing positions: walk, diagonal, jump, drop, swim and (optionally) dig. */
public final class Pathfinder {
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int MAX_DROP = 3;
    private static final double NO = Double.POSITIVE_INFINITY;

    /** complete is false when the path only gets closer to the goal. */
    public record Result(List<Pos> path, boolean complete) {}

    private record Node(Pos pos, Node parent, double cost, double score) {}

    private final Grid grid;
    private final boolean canDig;

    public Pathfinder(Grid grid, boolean canDig) {
        this.grid = grid;
        this.canDig = canDig;
    }

    public Result find(Pos start, Goal goal, int maxNodes, long maxMillis) {
        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::score));
        Map<Pos, Double> best = new HashMap<>();
        Node first = new Node(start, null, 0, goal.estimate(start));
        open.add(first);
        best.put(start, 0.0);
        Node closest = first;
        double closestEstimate = goal.estimate(start);
        long deadline = System.nanoTime() + maxMillis * 1_000_000;
        int expanded = 0;

        while (!open.isEmpty() && expanded++ < maxNodes && System.nanoTime() < deadline) {
            Node node = open.poll();
            if (node.cost > best.get(node.pos)) continue;
            if (goal.reached(node.pos)) return new Result(trace(node), true);
            double estimate = goal.estimate(node.pos);
            if (estimate < closestEstimate) {
                closest = node;
                closestEstimate = estimate;
            }
            neighbours(node.pos, (next, step) -> {
                double cost = node.cost + step;
                if (cost < best.getOrDefault(next, NO)) {
                    best.put(next, cost);
                    open.add(new Node(next, node, cost, cost + goal.estimate(next)));
                }
            });
        }
        return new Result(trace(closest), false);
    }

    private interface Sink { void accept(Pos next, double cost); }

    private void neighbours(Pos p, Sink out) {
        boolean swimming = grid.cell(p) == Cell.WATER;
        for (int[] s : SIDES) {
            Pos side = p.add(s[0], 0, s[1]);

            // Walk or swim straight ahead.
            double flat = clear(side) + clear(side.up());
            if (flat < NO && supported(side)) out.accept(side, travel(side) + flat);

            // Jump up one block.
            Pos up = side.up();
            double rise = clear(p.add(0, 2, 0)) + clear(up) + clear(up.up());
            if (rise < NO && grid.cell(side) == Cell.SOLID) out.accept(up, 2 + rise);

            // Walk off a ledge. Only through open space, never digging.
            if (passable(side) && passable(side.up()) && !supported(side)) {
                Pos below = side.down();
                for (int fall = 1; fall <= MAX_DROP && passable(below); fall++, below = below.down()) {
                    if (supported(below)) {
                        out.accept(below, 1 + fall * 0.5);
                        break;
                    }
                }
            }
        }

        // Diagonals need both neighbouring columns open so corners don't snag.
        for (int dx = -1; dx <= 1; dx += 2) {
            for (int dz = -1; dz <= 1; dz += 2) {
                Pos to = p.add(dx, 0, dz), a = p.add(dx, 0, 0), b = p.add(0, 0, dz);
                if (passable(to) && passable(to.up()) && supported(to)
                        && passable(a) && passable(a.up()) && passable(b) && passable(b.up())
                        && supported(a) && supported(b)) {
                    out.accept(to, 1.414 * travel(to));
                }
            }
        }

        // Swim up or down.
        Pos above = p.up();
        if (swimming && passable(above) && passable(above.up())) out.accept(above, 2);
        Pos below = p.down();
        if (grid.cell(below) == Cell.WATER) out.accept(below, 2);

        // Dig straight down one block, only onto something safe.
        double dig = clear(below);
        if (grid.cell(below) == Cell.SOLID && dig < NO && supported(below)) out.accept(below, 1 + dig);
    }

    /** Water is slower than land, and being fully under it risks drowning. */
    private double travel(Pos to) {
        if (grid.cell(to) != Cell.WATER) return 1;
        return grid.cell(to.up()) == Cell.WATER ? 6 : 3;
    }

    private boolean passable(Pos p) {
        Cell c = grid.cell(p);
        return c == Cell.OPEN || c == Cell.WATER;
    }

    private boolean supported(Pos p) {
        return grid.cell(p) == Cell.WATER || grid.cell(p.down()) == Cell.SOLID;
    }

    /** Cost of making a cell passable. */
    private double clear(Pos p) {
        if (passable(p)) return 0;
        if (!canDig || grid.cell(p) != Cell.SOLID) return NO;
        return grid.breakCost(p);
    }

    private static List<Pos> trace(Node node) {
        LinkedList<Pos> path = new LinkedList<>();
        for (; node != null; node = node.parent) path.addFirst(node.pos);
        return path;
    }
}
