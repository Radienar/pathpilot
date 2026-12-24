package dev.pathpilot.core;

import dev.pathpilot.core.Grid.Cell;
import java.util.*;

/** A* over standing positions: walk, diagonal, jump, drop, swim and (optionally) dig. */
public final class Pathfinder {
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int MAX_DROP = 3, MAX_WATER_DROP = 20;
    private static final double NO = Double.POSITIVE_INFINITY;
    /** Placing is expensive, so ground that already exists is used first. */
    private static final double PLACE_COST = 20;
    /** A walking route this much longer than the direct distance is worth comparing with building. */
    private static final double DETOUR_ALLOWANCE = 30;
    /**
     * Ways of judging an unfinished route. Small divisors favour cheap routes; large ones favour
     * ground gained, which is what gets a tunnel started when rock is in the way.
     */
    private static final double[] COEFFICIENTS = {1.5, 2.5, 5, 10, 25, 60};
    private static final double MIN_PARTIAL_DISTANCE = 4;

    /** complete is false when the path only gets closer to the goal. */
    public record Result(List<Pos> path, boolean complete) {}

    /** placed counts blocks laid so far; onPlaced means this node stands on one of them. */
    private record Node(Pos pos, Node parent, double cost, double score, int placed, boolean onPlaced) {}

    private final Grid grid;
    private final boolean canDig;

    private final int blocks;
    private final boolean noDiving;

    public Pathfinder(Grid grid, boolean canDig) {
        this(grid, canDig, 0, false);
    }

    /** blocks is how many building blocks may be placed; noDiving forbids going fully underwater. */
    public Pathfinder(Grid grid, boolean canDig, int blocks, boolean noDiving) {
        this.grid = grid;
        this.canDig = canDig;
        this.blocks = blocks;
        this.noDiving = noDiving;
    }

    private Set<Pos> previous = Set.of();

    /** Make positions on the last route slightly cheaper, so replanning doesn't flip between routes. */
    public Pathfinder prefer(Collection<Pos> route) {
        previous = new HashSet<>(route);
        return this;
    }

    private record Search(Result result, double cost) {}

    public Result find(Pos start, Goal goal, int maxNodes, long maxMillis) {
        Search walking = search(start, goal, maxNodes, maxMillis, 0);
        if (blocks == 0) return walking.result;
        boolean walks = walking.result.complete();
        if (walks && walking.cost <= goal.estimate(start) + DETOUR_ALLOWANCE) return walking.result;

        Search building = search(start, goal, maxNodes, maxMillis, blocks);
        if (building.result.complete()) {
            return !walks || building.cost < walking.cost ? building.result : walking.result;
        }
        if (walks) return walking.result;
        // Neither arrives: only build if it gets noticeably closer.
        return goal.estimate(end(building.result)) < goal.estimate(end(walking.result)) - 6
                ? building.result : walking.result;
    }

    private static Pos end(Result result) {
        return result.path().get(result.path().size() - 1);
    }

    private Search search(Pos start, Goal goal, int maxNodes, long maxMillis, int blocks) {
        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::score));
        Map<Pos, Double> best = new HashMap<>();
        Node first = new Node(start, null, 0, goal.estimate(start), 0, false);
        open.add(first);
        best.put(start, 0.0);
        Node[] closest = new Node[COEFFICIENTS.length];
        double[] closestScore = new double[COEFFICIENTS.length];
        Arrays.fill(closest, first);
        Arrays.fill(closestScore, goal.estimate(start));
        double weight = canDig ? 1.8 : 1;
        long deadline = System.nanoTime() + maxMillis * 1_000_000;
        int expanded = 0;

        while (!open.isEmpty() && expanded++ < maxNodes && System.nanoTime() < deadline) {
            Node node = open.poll();
            if (node.cost > best.get(node.pos)) continue;
            if (goal.reached(node.pos)) return new Search(new Result(trace(node), true), node.cost);
            // For partial routes, weigh the effort spent as well as the distance left.
            double spent = node.cost - node.placed * (PLACE_COST - 1);
            for (int i = 0; i < COEFFICIENTS.length; i++) {
                double score = goal.estimate(node.pos) + spent / COEFFICIENTS[i];
                if (score < closestScore[i]) {
                    closest[i] = node;
                    closestScore[i] = score;
                }
            }
            neighbours(node.pos, (next, step) -> {
                double cost = node.cost + step * (previous.contains(next) ? 0.85 : 1) + caution(next) + turning(node, next);
                if (cost < best.getOrDefault(next, NO)) {
                    best.put(next, cost);
                    open.add(new Node(next, node, cost, cost + goal.estimate(next) * weight, node.placed, false));
                }
            });
            if (node.placed < blocks) {
                building(node, (next, step) -> {
                    double cost = node.cost + step + caution(next);
                    if (cost < best.getOrDefault(next, NO)) {
                        best.put(next, cost);
                        open.add(new Node(next, node, cost, cost + goal.estimate(next) * weight, node.placed + 1, true));
                    }
                });
            }
        }
        // The most economical partial route that still gets somewhere.
        Node partial = closest[COEFFICIENTS.length - 1];
        for (Node candidate : closest) {
            if (candidate.pos.distance(start) >= MIN_PARTIAL_DISTANCE) {
                partial = candidate;
                break;
            }
        }
        return new Search(new Result(trace(partial), false), partial.cost);
    }

    private final Map<Pos, Double> cautions = new HashMap<>();

    /** A careful player keeps away from things that burn and from the edges of long drops. */
    private double caution(Pos p) {
        return cautions.computeIfAbsent(p, at -> {
            if (grid.avoid(at)) return 8.0;
            for (int x = -1; x <= 1; x++) {
                for (int z = -1; z <= 1; z++) {
                    if (grid.hazard(at.add(x, 0, z)) || grid.hazard(at.add(x, -1, z))) return 12.0;
                }
            }
            for (int[] s : SIDES) {
                Pos side = at.add(s[0], 0, s[1]);
                if (grid.cell(side) == Cell.OPEN && grid.cell(side.down()) == Cell.OPEN
                        && grid.cell(side.add(0, -2, 0)) == Cell.OPEN && grid.cell(side.add(0, -3, 0)) == Cell.OPEN
                        && grid.cell(side.add(0, -4, 0)) != Cell.WATER) {
                    return 0.7;
                }
            }
            return 0.0;
        });
    }

    /** A slight preference for carrying on in the same direction, so routes don't zigzag. */
    private static double turning(Node node, Pos next) {
        if (node.parent == null) return 0;
        boolean same = node.pos.x() - node.parent.pos.x() == next.x() - node.pos.x()
                && node.pos.z() - node.parent.pos.z() == next.z() - node.pos.z();
        return same ? 0 : 0.3;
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
            if (rise < NO && grid.cell(side) == Cell.SOLID && canRise(p, side, swimming)) out.accept(up, 2 + rise);

            // Dig a stair step downward, safer than sinking a shaft.
            Pos step = side.down();
            if (canDig && grid.cell(step) == Cell.SOLID && supported(step)) {
                double stair = clear(side) + clear(side.up()) + clear(step);
                if (stair < NO) out.accept(step, 1.5 + stair);
            }

            // Walk off a ledge. Only through open space, never digging.
            if (passable(side) && passable(side.up()) && !supported(side)) {
                Pos below = side.down();
                for (int fall = 1; fall <= MAX_WATER_DROP && passable(below); fall++, below = below.down()) {
                    // Water breaks a fall of any height; solid ground only a short one.
                    if (grid.cell(below) == Cell.WATER || (fall <= MAX_DROP && supported(below))) {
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
        if (swimming && grid.cell(above) == Cell.WATER && passable(above.up())) out.accept(above, 2);
        Pos below = p.down();
        if (grid.cell(below) == Cell.WATER) out.accept(below, travel(below));

        // Dig straight down one block, only onto something safe.
        double dig = clear(below);
        if (grid.cell(below) == Cell.SOLID && dig < NO && supported(below)) out.accept(below, 1 + dig);
    }

    /** Whether a jump from p can get on top of the block at side. */
    private boolean canRise(Pos p, Pos side, boolean swimming) {
        if (swimming) return true;
        Pos floor = p.down();
        boolean natural = grid.cell(floor) == Cell.SOLID;
        if (natural && !grid.canJumpFrom(floor)) return false;
        // A jump clears about 1.25 blocks.
        return 1 + grid.surface(side) - (natural ? grid.surface(floor) : 1) <= 1.2;
    }

    /** Moves that need a block placed: bridging sideways and pillaring up. */
    private void building(Node node, Sink out) {
        Pos p = node.pos;
        if (grid.cell(p) == Cell.WATER) return;
        if (!node.onPlaced && grid.cell(p.down()) != Cell.SOLID) return;
        for (int[] s : SIDES) {
            Pos side = p.add(s[0], 0, s[1]);
            // Never over lava or unloaded chunks: those read as BLOCKED.
            if (grid.cell(side) == Cell.OPEN && passable(side.up()) && !supported(side)
                    && grid.cell(side.down()) != Cell.BLOCKED && grid.canPlace(side.down())) {
                out.accept(side, PLACE_COST);
            }
        }
        double headroom = clear(p.add(0, 2, 0));
        if (grid.cell(p) == Cell.OPEN && grid.cell(p.up()) == Cell.OPEN && headroom < NO && grid.canPlace(p)
                && (grid.cell(p.down()) != Cell.SOLID || grid.canJumpFrom(p.down()))) {
            out.accept(p.up(), PLACE_COST + headroom);
        }
    }

    /** Water is slower than land, and being fully under it risks drowning. */
    private double travel(Pos to) {
        if (grid.cell(to) != Cell.WATER) return 1;
        if (grid.cell(to.up()) != Cell.WATER) return 3;
        return noDiving ? NO : 6;
    }

    /**
     * True if a player at (x, z) can walk in a straight line to the middle of the target cell on the
     * same level, with room for their width and ground all the way. Used to cut zigzags.
     */
    public static boolean straightWalk(Grid grid, double x, double z, Pos to) {
        return straightWalk(grid, x, z, to.x() + 0.5, to.z() + 0.5, to.y());
    }

    public static boolean straightWalk(Grid grid, double x, double z, double toX, double toZ, int y) {
        double dx = toX - x, dz = toZ - z, length = Math.hypot(dx, dz);
        if (length < 0.01) return true;
        double sx = -dz / length * 0.35, sz = dx / length * 0.35;
        for (int i = 0, steps = (int) Math.ceil(length / 0.2); i <= steps; i++) {
            double t = (double) i / steps;
            for (int side = -1; side <= 1; side++) {
                Pos p = new Pos((int) Math.floor(x + dx * t + sx * side), y,
                        (int) Math.floor(z + dz * t + sz * side));
                if (grid.cell(p) != Cell.OPEN || grid.cell(p.up()) != Cell.OPEN
                        || grid.cell(p.down()) != Cell.SOLID) {
                    return false;
                }
            }
        }
        return true;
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
