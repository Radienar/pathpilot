import dev.pathpilot.core.*;
import java.util.*;

public class PathfinderTest {
    static class Flat implements Grid {
        final Map<Pos, Cell> blocks = new HashMap<>();
        final Set<Pos> honey = new HashSet<>(), slabs = new HashSet<>(), lava = new HashSet<>();
        public boolean canJumpFrom(Pos p) { return !honey.contains(p); }
        public double surface(Pos p) { return slabs.contains(p) ? 0.5 : 1; }
        public boolean hazard(Pos p) { return lava.contains(p); }
        final Set<Pos> junk = new HashSet<>();
        public boolean avoid(Pos p) { return junk.contains(p); }
        public Cell cell(Pos p) { return blocks.getOrDefault(p, p.y() < 0 ? Cell.SOLID : Cell.OPEN); }
        public double breakCost(Pos p) { return p.y() < -5 ? Double.POSITIVE_INFINITY : 4; }
        void set(int x, int y, int z, Cell c) { blocks.put(new Pos(x, y, z), c); }
    }

    static int failures;

    static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (!ok) failures++;
    }

    static Pathfinder.Result run(Grid g, Pos from, Goal to, boolean dig) {
        return new Pathfinder(g, dig).find(from, to, 20000, 2000);
    }

    static Tactics.Action decide(String mob, double distance, float health, int armor, boolean shieldAiming) {
        return Tactics.decide(new Tactics.Situation(mob, distance, health, armor, true, false, shieldAiming, 1,
                false, shieldAiming, false));
    }

    public static void main(String[] args) {
        Pos start = new Pos(0, 0, 0), end = new Pos(6, 0, 0);

        Flat g = new Flat();
        var r = run(g, start, Goal.block(end), false);
        check("straight line", r.complete() && r.path().size() == 7);

        for (int z = -3; z <= 3; z++) for (int y = 0; y < 3; y++) g.set(3, y, z, Grid.Cell.SOLID);
        r = run(g, start, Goal.block(end), false);
        check("walks around wall", r.complete() && r.path().stream().anyMatch(p -> Math.abs(p.z()) >= 4));
        r = run(g, start, Goal.block(end), true);
        check("path valid when digging allowed", r.complete());

        g = new Flat();
        for (int z = -30; z <= 30; z++) g.set(3, 0, z, Grid.Cell.SOLID);
        r = run(g, start, Goal.block(end), false);
        check("jumps over step", r.complete() && r.path().stream().anyMatch(p -> p.y() == 1));

        g = new Flat();
        for (int z = -30; z <= 30; z++) g.set(3, -1, z, Grid.Cell.BLOCKED);
        r = run(g, start, Goal.block(end), false);
        check("goes round lava, never over it", r.path().stream().noneMatch(p -> p.x() == 3 && Math.abs(p.z()) <= 30));

        g = new Flat();
        for (int x = -3; x <= 3; x++) for (int z = -3; z <= 3; z++)
            if (Math.max(Math.abs(x), Math.abs(z)) == 3) g.set(x, -1, z, Grid.Cell.BLOCKED);
        r = run(g, start, Goal.block(end), false);
        check("stays put inside lava ring", !r.complete()
                && r.path().stream().allMatch(p -> Math.abs(p.x()) < 3 && Math.abs(p.z()) < 3));

        g = new Flat();
        for (int y = 0; y < 3; y++) g.set(0, y, 0, Grid.Cell.SOLID);
        r = run(g, new Pos(0, 3, 0), Goal.block(end), false);
        check("drops at most 3", r.complete());

        g = new Flat();
        for (int y = 0; y < 6; y++) g.set(0, y, 0, Grid.Cell.SOLID);
        r = run(g, new Pos(0, 6, 0), Goal.block(end), false);
        check("refuses long fall", !r.complete());

        g = new Flat();
        g.set(5, 0, 0, Grid.Cell.SOLID);
        r = run(g, start, Goal.mine(List.of(new Pos(5, 0, 0))), false);
        check("stops beside mine target", r.complete()
                && Goal.canReach(r.path().get(r.path().size() - 1), new Pos(5, 0, 0)));

        r = run(new Flat(), start, Goal.block(new Pos(2, -3, 0)), true);
        check("digs down to target", r.complete());

        g = new Flat();
        for (int x = 1; x <= 5; x++) for (int z = -1; z <= 1; z++) g.set(x, 0, z, Grid.Cell.WATER);
        r = run(g, start, Goal.block(end), false);
        check("prefers land over water", r.complete()
                && r.path().stream().noneMatch(p -> p.x() >= 1 && p.x() <= 5 && Math.abs(p.z()) <= 1));

        g = new Flat();
        for (int z = -30; z <= 30; z++) for (int x = 2; x <= 4; x++) g.set(x, 0, z, Grid.Cell.WATER);
        r = run(g, start, Goal.block(end), false);
        check("swims when there is no other way", r.complete());

        Spiral spiral = new Spiral();
        Set<Spiral.Cell> cells = new HashSet<>();
        int ring = 0;
        boolean outward = true;
        for (int i = 0; i < 120; i++) {
            var c = spiral.next();
            outward &= c.ring() >= ring;
            ring = c.ring();
            cells.add(c);
        }
        check("spiral covers an 11x11 square once, outward", outward && cells.size() == 120 && ring == 5);

        r = run(new Flat(), start, Goal.column(5000, 0, 48), false);
        check("reaches a goal 5000 blocks away",
                r.complete() && r.path().get(r.path().size() - 1).x() >= 4952);

        g = new Flat();
        for (int z = -40; z <= 40; z++) for (int x = 2; x <= 4; x++) g.set(x, -1, z, Grid.Cell.OPEN);
        for (int z = -40; z <= 40; z++) for (int x = 2; x <= 4; x++) for (int y = -9; y < -1; y++) g.set(x, y, z, Grid.Cell.OPEN);
        r = new Pathfinder(g, false, 8, false).find(start, Goal.block(end), 20000, 2000);
        check("bridges a gap", r.complete());
        r = new Pathfinder(g, false, 2, false).find(start, Goal.block(end), 20000, 2000);
        check("won't bridge without enough blocks",
                !r.complete() || r.path().stream().anyMatch(p -> Math.abs(p.z()) > 40));

        r = new Pathfinder(new Flat(), false, 8, false).find(start, Goal.block(new Pos(0, 4, 0)), 20000, 2000);
        check("pillars upward", r.complete() && r.path().size() == 5);

        g = new Flat();
        for (int y = 0; y < 2; y++) g.set(3, y, 0, Grid.Cell.WATER);
        r = new Pathfinder(g, false, 0, true).find(start, Goal.block(end), 20000, 2000);
        check("no-dive path avoids deep water",
                r.complete() && !r.path().contains(new Pos(3, 0, 0)));

        g = new Flat();
        g.set(5, -1, 5, Grid.Cell.SOLID);
        g.set(5, 0, 5, Grid.Cell.WATER);
        check("ore under water counts as submerged", Goal.submerged(g, new Pos(5, -1, 5)));
        check("dry ore does not", !Goal.submerged(g, new Pos(8, -1, 8)));

        r = run(new Flat(), start, Goal.flee(List.of(new Pos(1, 0, 0)), 10), false);
        check("flees from a threat", r.complete()
                && r.path().get(r.path().size() - 1).distance(new Pos(1, 0, 0)) >= 10);
        check("open ground allows a straight walk",
                Pathfinder.straightWalk(new Flat(), 0.5, 0.5, new Pos(6, 0, 3)));
        g = new Flat();
        g.set(3, 0, 1, Grid.Cell.SOLID);
        check("an obstacle blocks the straight walk",
                !Pathfinder.straightWalk(g, 0.5, 0.5, new Pos(6, 0, 3)));
        check("counts rock in the way",
                Goal.solidBetween(new Flat(), new Pos(0, -1, 0), new Pos(20, -1, 0), 13) == 13
                        && Goal.solidBetween(new Flat(), start, new Pos(20, 0, 0), 13) == 0);

        for (String kind : new String[] {"honey", "slab"}) {
            g = new Flat();
            for (int z = -40; z <= 40; z++) g.set(3, 0, z, Grid.Cell.SOLID);
            for (int z = -40; z <= 40; z++) (kind.equals("honey") ? g.honey : g.slabs).add(new Pos(2, -1, z));
            r = run(g, start, Goal.block(end), false);
            check("no jump up from " + kind, !r.complete() || r.path().stream().anyMatch(p -> Math.abs(p.z()) > 40));
        }

        g = new Flat();
        g.lava.add(new Pos(3, -1, 0));
        g.set(3, -1, 0, Grid.Cell.BLOCKED);
        r = run(g, start, Goal.block(end), false);
        check("keeps a block away from lava", r.complete() && r.path().stream()
                .noneMatch(p -> Math.abs(p.x() - 3) <= 1 && Math.abs(p.z()) <= 1));

        g = new Flat();
        check("floor under a block is safe to mine", Goal.safeBelow(g, new Pos(0, 0, 0)));
        for (int y = -6; y < -1; y++) g.set(0, y, 0, Grid.Cell.OPEN);
        check("a long drop under a block is not", !Goal.safeBelow(g, new Pos(0, -1, 0)));

        g = new Flat();
        for (int z = -40; z <= 40; z++) for (int y = 0; y < 2; y++) g.set(3, y, z, Grid.Cell.SOLID);
        r = new Pathfinder(g, false, 16, false).find(start, Goal.block(end), 30000, 2000);
        check("builds over a long wall instead of going round",
                r.complete() && r.path().stream().allMatch(p -> Math.abs(p.z()) <= 1));

        g = new Flat();
        g.junk.add(new Pos(3, 0, 0));
        r = run(g, start, Goal.block(end), false);
        check("walks round dropped junk", r.complete() && !r.path().contains(new Pos(3, 0, 0)));

        g = new Flat();
        for (int z = -40; z <= 40; z++) for (int x = 2; x <= 5; x++) {
            g.set(x, -1, z, Grid.Cell.OPEN);
        }
        r = new Pathfinder(g, false, 64, false).find(start, Goal.block(new Pos(8, 0, 0)), 30000, 2000);
        check("drops into a ditch instead of bridging it",
                r.complete() && r.path().stream().anyMatch(p -> p.y() == -1));

        g = new Flat();
        g.set(3, 3, 0, Grid.Cell.SOLID);
        r = run(g, start, Goal.mine(g, new Pos(3, 3, 0), p -> true), false);
        check("mines a high ore from the ground", r.complete()
                && r.path().get(r.path().size() - 1).y() == 0);
        g.set(2, 2, 0, Grid.Cell.SOLID);
        g.set(2, 3, 0, Grid.Cell.SOLID);
        check("can't see through rock", !Goal.canSee(g, new Pos(0, 0, 0), new Pos(3, 3, 0)));

        g = new Flat();
        g.set(0, 0, 0, Grid.Cell.WATER);
        g.set(0, 1, 0, Grid.Cell.WATER);
        r = new Pathfinder(g, false, 16, false).find(start, Goal.block(new Pos(0, 1, 0)), 20000, 2000);
        check("swims up without building", r.complete() && r.path().size() == 2);

        check("separate veins are told apart", Veins.group(List.of(new Pos(0, 0, 0), new Pos(1, 1, 1),
                new Pos(5, 0, 0), new Pos(6, 0, 0), new Pos(2, 2, 2))).size() == 2);

        g = new Flat();
        for (int y = 0; y < 8; y++) g.set(0, y, 0, Grid.Cell.SOLID);
        for (int x = 1; x <= 3; x++) for (int z = -2; z <= 2; z++) g.set(x, 0, z, Grid.Cell.WATER);
        r = run(g, new Pos(0, 8, 0), Goal.block(new Pos(6, 0, 0)), false);
        check("drops a long way into water", r.complete());

        boolean followed = true;
        for (Pos middle : new Pos[] {new Pos(1, 0, 0), new Pos(1, 0, 1)}) {
            r = new Pathfinder(new Flat(), false).prefer(List.of(middle, new Pos(2, 0, 1)))
                    .find(start, Goal.block(new Pos(2, 0, 1)), 20000, 2000);
            followed &= r.path().contains(middle);
        }
        check("sticks with the previous route when two are as good", followed);

        g = new Flat();
        for (int z = -2; z <= 2; z++) for (int y = 0; y < 2; y++) g.set(3, y, z, Grid.Cell.SOLID);
        r = new Pathfinder(g, false, 16, false).find(start, Goal.block(end), 30000, 2000);
        check("walks a short detour instead of building",
                r.complete() && r.path().stream().anyMatch(p -> Math.abs(p.z()) >= 3)
                        && r.path().stream().allMatch(p -> p.y() == 0));

        // A shallow dip: walk down into it and jump out rather than bridging over.
        g = new Flat();
        for (int z = -20; z <= 20; z++) for (int x = 2; x <= 4; x++) g.set(x, -1, z, Grid.Cell.OPEN);
        r = new Pathfinder(g, false, 16, false).find(start, Goal.block(end), 30000, 2000);
        check("uses the ground below instead of bridging",
                r.complete() && r.path().stream().anyMatch(p -> p.y() == -1));

        g = new Flat();
        g.set(0, 0, 0, Grid.Cell.WATER);
        r = run(g, start, Goal.block(new Pos(0, 1, 0)), false);
        check("does not swim up into open air", !r.complete());

        // Solid rock all round: a short search must still start a tunnel toward the goal.
        Grid rock = new Grid() {
            public Cell cell(Pos p) { return p.x() == 0 && p.z() == 0 && (p.y() == 0 || p.y() == 1) ? Cell.OPEN : Cell.SOLID; }
            public double breakCost(Pos p) { return 14; }
        };
        r = new Pathfinder(rock, true).find(start, Goal.block(new Pos(30, 0, 0)), 400, 2000);
        check("starts tunnelling when it can't finish in one search",
                !r.complete() && r.path().size() > 1 && r.path().get(r.path().size() - 1).x() >= 4);

        r = run(new Flat(), start, Goal.any(List.of(Goal.block(new Pos(20, 0, 0)), Goal.block(new Pos(-4, 0, 0)))), false);
        check("composite goal takes the cheaper target",
                r.complete() && r.path().get(r.path().size() - 1).equals(new Pos(-4, 0, 0)));

        Flat noPlace = new Flat() {
            public boolean canPlace(Pos p) { return false; }
        };
        r = new Pathfinder(noPlace, false, 16, false).find(start, Goal.block(new Pos(0, 4, 0)), 5000, 2000);
        check("stops asking to place where placing failed", !r.complete());

        check("reads variable-length block data",
                Arrays.equals(Schematic.varints(new byte[] {1, (byte) 0x80, 1, 5}, 3), new int[] {1, 128, 5}));
        int[] values = new int[40];
        long[] words = new long[4];
        for (int i = 0; i < 40; i++) {
            values[i] = (i * 7) % 20;
            int bit = i * 5, word = bit / 64, offset = bit % 64;
            words[word] |= (long) values[i] << offset;
            if (offset + 5 > 64) words[word + 1] |= (long) values[i] >>> (64 - offset);
        }
        check("reads packed block data across longs", Arrays.equals(Schematic.packed(words, 20, 40), values));
        Schematic s = new Schematic(2, 2, 2);
        s.set(1, 1, 1, "minecraft:stone");
        s.set(0, 0, 0, "minecraft:air");
        check("schematic keeps blocks and drops air",
                "minecraft:stone".equals(s.get(1, 1, 1)) && s.get(0, 0, 0) == null);
        check("placing goal keeps out of the target cell",
                !Goal.place(start).reached(start) && !Goal.place(start).reached(new Pos(0, -1, 0))
                        && Goal.place(start).reached(new Pos(2, 0, 0)));

        r = new Pathfinder(new Flat(), true, 64, false).find(start, Goal.spots(List.of(new Pos(3, 12, 0))), 30000, 2000);
        check("pillars high up to a standing spot", r.complete());

        check("best heights", Ores.bestY("minecraft:deepslate_diamond_ore") == -54
                && Ores.bestY("minecraft:iron_ore") == 16 && Ores.bestY("minecraft:stone") == null);
        check("knows ore drops", Ores.drops("minecraft:deepslate_iron_ore").contains("raw_iron")
                && Ores.drops("minecraft:iron_ore").contains("deepslate_iron_ore")
                && Ores.drops("minecraft:ancient_debris").contains("ancient_debris"));
        Trail trail = new Trail();
        boolean looped = false;
        for (int i = 0; i < 4; i++) looped |= trail.visit(start) | trail.visit(end);
        check("a few visits are not a loop", !looped);
        check("going back and forth is a loop", trail.visit(start));
        trail.clear();
        looped = false;
        for (int i = 0; i < 2000; i++) looped |= trail.visit(new Pos(i, 0, 0));
        check("walking on is never a loop", !looped && trail.cells().size() <= 240);

        g = new Flat();
        r = new Pathfinder(g, false).blockages(Set.of(new Pos(3, 0, 0))).find(start, Goal.block(end), 20000, 2000);
        check("routes round a spot it got stuck at", r.complete() && !r.path().contains(new Pos(3, 0, 0)));
        r = new Pathfinder(g, false).threats(List.of(new Pos(3, 0, 1))).find(start, Goal.block(end), 20000, 2000);
        check("keeps clear of mobs", r.complete()
                && r.path().stream().allMatch(p -> p.distance(new Pos(3, 0, 1)) >= 2.5));

        g = new Flat();
        r = new Pathfinder(g, true, 64, false).find(start, Goal.mine(g, new Pos(4, 7, 0), p -> true), 30000, 2000);
        int[] work = Pathfinder.work(g, r.path());
        check("builds up to an ore out of reach", r.complete() && work[1] >= 2);
        r = new Pathfinder(g, false, 64, false).find(start, Goal.pickup(new Pos(3, 5, 0)), 30000, 2000);
        check("builds up to an item out of reach", r.complete());

        g = new Flat();
        for (int z = -4; z <= 4; z++) for (int y = 0; y < 3; y++) g.set(3, y, z, Grid.Cell.SOLID);
        r = new Pathfinder(g, true, 64, false).find(start, Goal.block(end), 30000, 2000);
        work = Pathfinder.work(g, r.path());
        check("tunnels a thin wall instead of building over it", r.complete() && work[1] == 0 && work[0] > 0);

        g = new Flat() {
            public Cell cell(Pos p) { return blocks.getOrDefault(p, p.y() < 20 ? Cell.SOLID : Cell.OPEN); }
            public double breakCost(Pos p) { return 3; }
        };
        r = new Pathfinder(g, true).find(new Pos(0, 20, 0), Goal.level(40, 0, 8, 4), 60000, 4000);
        check("digs down to the wanted height", r.complete() && r.path().get(r.path().size() - 1).y() <= 10);

        g = new Flat();
        Danger spawner = new Danger(new Pos(10, 0, 0), 6);
        r = new Pathfinder(g, false).avoiding(List.of(spawner)).find(start, Goal.block(new Pos(20, 0, 0)), 30000, 2000);
        check("routes round a spawner", r.complete() && r.path().stream().noneMatch(spawner::contains));
        r = new Pathfinder(g, false).avoiding(List.of(spawner)).find(new Pos(8, 0, 0), Goal.block(start), 30000, 2000);
        check("can leave a spawner zone it starts in", r.complete());

        check("leaves neutral mobs alone", decide("enderman", 3, 20, 0, false) == Tactics.Action.IGNORE);
        check("retreats from a warden", decide("warden", 10, 20, 0, false) == Tactics.Action.RETREAT);
        check("retreats when badly hurt", decide("zombie", 3, 6, 0, false) == Tactics.Action.RETREAT);
        check("hits a creeper and backs off", decide("creeper", 3, 20, 0, false) == Tactics.Action.HIT_AND_BACK);
        check("blocks an aiming skeleton", decide("skeleton", 8, 20, 0, true) == Tactics.Action.BLOCK);
        check("outnumbered means a narrow spot", Tactics.decide(new Tactics.Situation("zombie", 3, 20, 0, true,
                false, false, 3, false, false, false)) == Tactics.Action.CHOKE);
        check("flees a swelling creeper without a shield", Tactics.decide(new Tactics.Situation("creeper", 3, 20,
                20, true, true, false, 1, true, false, false)) == Tactics.Action.RETREAT);
        check("braces against a creeper too close to outrun", Tactics.decide(new Tactics.Situation("creeper", 3, 6,
                0, true, false, true, 1, true, false, false)) == Tactics.Action.BRACE);

        g = new Flat();
        for (int z = -14; z <= 14; z++) for (int y = 0; y < 2; y++) g.set(3, y, z, Grid.Cell.SOLID);
        r = new Pathfinder(g, false, 64, false).find(start, Goal.block(end), 30000, 2000);
        check("builds over rather than taking the long way round", r.complete() && Pathfinder.work(g, r.path())[1] > 0
                && r.path().stream().allMatch(p -> Math.abs(p.z()) < 3));

        g = new Flat();
        for (int z = -30; z <= 30; z++) for (int x = 2; x <= 6; x++) for (int y = 0; y < 2; y++)
            g.set(x, y, z, Grid.Cell.SOLID);
        r = new Pathfinder(g, false, 64, false).find(start, Goal.block(new Pos(4, 2, 0)), 30000, 2000);
        check("places a single step to get up a ledge", r.complete() && Pathfinder.work(g, r.path())[1] == 1);

        g = new Flat();
        for (int z = -30; z <= 30; z++) g.set(3, -1, z, Grid.Cell.OPEN);
        r = new Pathfinder(g, false, 64, false).find(start, Goal.block(end), 30000, 2000);
        check("hops down and up a shallow ditch rather than bridging", r.complete()
                && Pathfinder.work(g, r.path())[1] == 0);

        g = new Flat();
        g.set(7, 0, 0, Grid.Cell.SOLID);
        for (int y = 0; y < 3; y++) g.set(-18, y, 0, Grid.Cell.SOLID);
        Targets targets = new Targets(g, List.of(new Pos(-18, 0, 0), new Pos(7, 0, 0)), (p, o) -> true);
        r = new Pathfinder(g, true).exact().find(start, targets, 40000, 2000);
        check("picks the closest of several ores", r.complete()
                && targets.from(r.path().get(r.path().size() - 1)).equals(new Pos(7, 0, 0)));

        g = new Flat();
        g.set(6, 5, 0, Grid.Cell.SOLID);
        g.set(-22, 0, 0, Grid.Cell.SOLID);
        targets = new Targets(g, List.of(new Pos(-22, 0, 0), new Pos(6, 5, 0)), (p, o) -> true);
        r = new Pathfinder(g, true, 64, false).exact().find(start, targets, 40000, 2000);
        check("picks a near ore that needs building over a far one", r.complete()
                && targets.from(r.path().get(r.path().size() - 1)).equals(new Pos(6, 5, 0)));

        g = new Flat() {
            public double ownCost(Pos p) {
                return p.x() == 0 && p.z() == 0 && p.y() >= 0 ? 2 : Double.POSITIVE_INFINITY;
            }
        };
        for (int y = 0; y < 6; y++) g.set(0, y, 0, Grid.Cell.SOLID);
        r = new Pathfinder(g, false, 64, false).find(new Pos(0, 6, 0), Goal.block(new Pos(3, 0, 0)), 30000, 2000);
        check("takes its own pillar down rather than being stuck on it", r.complete()
                && r.path().stream().allMatch(p -> p.x() <= 3 && (p.y() == 0 || p.x() == 0 || p.y() < 4)));

        Schematic plan = new Schematic(3, 1, 2);
        plan.set(0, 0, 0, "a");
        plan.set(2, 0, 0, "b");
        plan.set(0, 0, 1, "c");
        Schematic turned = plan.transformed(1, false);
        check("turns a schematic a quarter clockwise", turned.width == 2 && turned.length == 3
                && "a".equals(turned.get(1, 0, 0)) && "b".equals(turned.get(1, 0, 2)) && "c".equals(turned.get(0, 0, 0)));
        check("mirrors a schematic east to west", "a".equals(plan.transformed(0, true).get(2, 0, 0))
                && "c".equals(plan.transformed(0, true).get(2, 0, 1)));
        Schematic back = plan.transformed(1, true).transformed(3, false).transformed(0, true);
        boolean same = back.width == 3 && back.length == 2;
        for (int x = 0; same && x < 3; x++) {
            for (int z = 0; z < 2; z++) same &= java.util.Objects.equals(back.get(x, 0, z), plan.get(x, 0, z));
        }
        check("undoing a turn and mirror gives the original back", same);

        System.exit(failures == 0 ? 0 : 1);
    }
}
