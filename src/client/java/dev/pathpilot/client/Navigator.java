package dev.pathpilot.client;

import dev.pathpilot.core.Goal;
import dev.pathpilot.core.Grid.Cell;
import dev.pathpilot.core.Pathfinder;
import dev.pathpilot.core.Pos;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Runs one task at a time and turns paths into key presses. */
final class Navigator {
    private enum Task { IDLE, GOTO, MINE, FOLLOW }

    private static final int SCAN_RADIUS = 32, SCAN_HEIGHT = 24;

    private final Minecraft mc = Minecraft.getInstance();
    boolean allowDigging = false;
    boolean showPath = true;
    Pos home;

    private Task task = Task.IDLE;
    private Goal goal;
    private Block mineBlock;
    private Pos mineTarget, collect;
    private final Set<Pos> vein = new HashSet<>();
    private boolean veinStarted;
    private final Set<Pos> skipped = new HashSet<>();
    private Player followed;
    private List<Pos> path = List.of();
    private int index, ticks, stuckTicks, miningTicks, replans, collectTicks;
    private double bestDistance, bestGoalEstimate;
    private float lastHealth;
    private boolean holdingKeys;

    String status() {
        return switch (task) {
            case IDLE -> "Idle";
            case GOTO -> "Travelling";
            case MINE -> "Mining " + BuiltInRegistries.BLOCK.getKey(mineBlock);
            case FOLLOW -> "Following " + followed.getName().getString();
        };
    }

    void goTo(Pos target) {
        reset();
        task = Task.GOTO;
        // A solid target means "stand on top of it".
        WorldGrid grid = new WorldGrid(mc.level);
        goal = Goal.block(grid.cell(target) == Cell.SOLID ? target.up() : target);
    }

    void mine(Block block) {
        reset();
        task = Task.MINE;
        mineBlock = block;
    }

    void follow() {
        reset();
        Player nearest = mc.level.players().stream()
                .filter(p -> p != mc.player)
                .min(Comparator.comparingDouble(p -> mc.player.distanceTo(p)))
                .orElse(null);
        if (nearest == null) {
            say("No other player in sight.");
            return;
        }
        followed = nearest;
        task = Task.FOLLOW;
    }

    void stop(String reason) {
        boolean wasRunning = task != Task.IDLE;
        reset();
        if (wasRunning && reason != null) say(reason);
    }

    private void reset() {
        release();
        task = Task.IDLE;
        goal = null;
        followed = null;
        mineTarget = null;
        collect = null;
        skipped.clear();
        vein.clear();
        veinStarted = false;
        path = List.of();
        index = ticks = stuckTicks = miningTicks = replans = collectTicks = 0;
        bestGoalEstimate = Double.MAX_VALUE;
        if (mc.player != null) lastHealth = mc.player.getHealth();
    }

    private void say(String text) {
        if (mc.player != null) mc.player.displayClientMessage(Component.literal("[PathPilot] " + text), false);
    }

    void tick() {
        if (task == Task.IDLE) return;
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) {
            stop(null);
            return;
        }
        if (mc.screen != null) {
            release();
            return;
        }
        if (player.getHealth() < lastHealth) {
            stop("Stopped: you took damage.");
            return;
        }
        lastHealth = player.getHealth();
        ticks++;
        release();

        WorldGrid grid = new WorldGrid(mc.level);
        Pos feet = new Pos((int) Math.floor(player.getX()), (int) Math.floor(player.getY() + 0.5),
                (int) Math.floor(player.getZ()));
        // Bobbing at the surface can put the feet in the air cell above the water.
        if (player.isInWater() && grid.cell(feet) != Cell.WATER && grid.cell(feet.down()) == Cell.WATER) {
            feet = feet.down();
        }

        if (task == Task.MINE && mineTick(grid, feet)) return;

        if (task == Task.FOLLOW) {
            if (followed.isRemoved()) {
                stop("Lost sight of the player.");
                return;
            }
            Pos there = new Pos((int) Math.floor(followed.getX()), (int) Math.floor(followed.getY() + 0.5),
                    (int) Math.floor(followed.getZ()));
            goal = Goal.near(there, 3);
            if (goal.reached(feet)) {
                path = List.of();
                return;
            }
            if (ticks % 20 == 0) path = List.of();
        }

        if (goal == null) return;
        if (task == Task.GOTO && goal.reached(feet)) {
            stop("Arrived.");
            return;
        }
        if (path.isEmpty() || index >= path.size()) {
            if (!plan(grid, feet)) return;
        }
        walk(grid, feet);
        if (showPath && ticks % 10 == 0) drawPath();
    }

    private boolean plan(WorldGrid grid, Pos feet) {
        // Wait until landed so the path starts from a real standing position.
        if (!mc.player.onGround() && !mc.player.isInWater()) return false;
        var result = new Pathfinder(grid, mayDig()).find(feet, goal, 30000, 40);
        double estimate = goal.estimate(feet);
        if (task != Task.FOLLOW) {
            // Give up if repeated replanning is not getting any closer.
            replans = estimate < bestGoalEstimate - 1 ? 0 : replans + 1;
            bestGoalEstimate = Math.min(bestGoalEstimate, estimate);
        }
        if (result.path().size() < 2 || replans > 8) {
            if (task == Task.MINE) {
                collect = null;
                if (mineTarget != null) skip();
                replans = 0;
            } else if (task == Task.GOTO) {
                stop("Can't find a way there" + (allowDigging ? "." : ". Try turning digging on."));
            }
            return false;
        }
        path = result.path();
        index = 1;
        stuckTicks = 0;
        bestDistance = Double.MAX_VALUE;
        return true;
    }

    private void walk(WorldGrid grid, Pos feet) {
        LocalPlayer player = mc.player;
        Pos from = path.get(index - 1), to = path.get(index);

        // Clear anything in the way before moving.
        List<Pos> needed = new ArrayList<>();
        if (to.y() > from.y()) needed.add(from.add(0, 2, 0));
        for (int y = Math.max(to.y(), from.y()) + 1; y >= to.y(); y--) needed.add(new Pos(to.x(), y, to.z()));
        for (Pos p : needed) {
            if (grid.cell(p) == Cell.SOLID) {
                if (!mayDig() || !grid.safeToBreak(p) || ++miningTicks > 400) {
                    path = List.of();
                    miningTicks = 0;
                } else {
                    dig(grid, p);
                }
                return;
            }
            if (grid.cell(p) == Cell.BLOCKED) {
                path = List.of();
                return;
            }
        }
        miningTicks = 0;

        double dx = to.x() + 0.5 - player.getX(), dz = to.z() + 0.5 - player.getZ();
        double flat = Math.sqrt(dx * dx + dz * dz);
        boolean level = feet.y() == to.y()
                || (player.isInWater() && player.getY() > to.y() - 0.6 && player.getY() < to.y() + 0.9);
        if (flat < 0.35 && level) {
            index++;
            stuckTicks = 0;
            bestDistance = Double.MAX_VALUE;
            return;
        }

        double distance = flat + Math.abs(to.y() - player.getY());
        if (distance < bestDistance - 0.05) {
            bestDistance = distance;
            stuckTicks = 0;
        } else if (++stuckTicks > 60 || distance > 6) {
            path = List.of();
            return;
        }

        Options keys = mc.options;
        holdingKeys = true;
        if (flat > 0.15) {
            player.setYRot((float) (Math.toDegrees(Math.atan2(dz, dx)) - 90));
            player.setXRot(10);
            keys.keyUp.setDown(true);
        }
        boolean stepUp = to.y() > feet.y() && player.onGround() && flat < 1.4;
        boolean swim = player.isInWater()
                && (to.y() > feet.y() || player.getY() < to.y() + 0.3 || player.horizontalCollision);
        boolean dive = player.isInWater() && grid.cell(to) == Cell.WATER && player.getY() > to.y() + 0.8;
        keys.keyJump.setDown(stepUp || swim);
        keys.keyShift.setDown(dive && !swim);
    }

    /** Returns true while this tick is spent on mining work that needs no path. */
    private boolean mineTick(WorldGrid grid, Pos feet) {
        if (collect != null) {
            // Walk into the gap to pick up the drop.
            if (feet.equals(collect) || ++collectTicks > 60) {
                collect = null;
                goal = null;
                path = List.of();
                return true;
            }
            goal = Goal.block(collect);
            return false;
        }
        if (mineTarget != null && !matches(grid.state(mineTarget).getBlock())) {
            Pos gap = mineTarget;
            while (grid.cell(gap.down()) == Cell.OPEN && gap.y() > feet.y() - 2) gap = gap.down();
            collect = grid.cell(gap.down()) == Cell.SOLID ? gap : null;
            collectTicks = 0;
            vein.remove(mineTarget);
            veinStarted = true;
            skipped.clear(); // the new gap may expose blocks that were out of reach
            mineTarget = null;
            goal = null;
            path = List.of();
            replans = 0;
            bestGoalEstimate = Double.MAX_VALUE;
            return true;
        }
        if (mineTarget == null) {
            mineTarget = nextTarget(grid, feet);
            if (mineTarget == null) {
                stop("No more reachable blocks of that type within " + SCAN_RADIUS + " blocks.");
                return true;
            }
            goal = Goal.mine(List.of(mineTarget));
            path = List.of();
            miningTicks = 0;
            replans = 0;
            bestGoalEstimate = Double.MAX_VALUE;
        }
        boolean steady = mc.player.onGround() || mc.player.isInWater();
        boolean visible = blocking(mineTarget) == null;
        if (steady && (visible || goal.reached(feet))) {
            boolean underFeet = mineTarget.x() == feet.x() && mineTarget.z() == feet.z() && mineTarget.y() < feet.y();
            Pos inTheWay = blocking(mineTarget);
            boolean stuck = ++miningTicks > 400
                    // Never open a hole under the player unless there is ground right below it.
                    || (underFeet && grid.cell(mineTarget.down()) != Cell.SOLID)
                    || mineTarget.equals(inTheWay)
                    || (inTheWay != null && !(mayDig() && grid.safeToBreak(inTheWay)));
            if (stuck) {
                skip();
            } else {
                dig(grid, inTheWay == null ? mineTarget : inTheWay);
            }
            return true;
        }
        return false;
    }

    private void skip() {
        skipped.add(mineTarget);
        vein.remove(mineTarget);
        mineTarget = null;
        goal = null;
        path = List.of();
        miningTicks = 0;
    }

    /** Tunnelling is allowed when switched on, or to finish a vein that was already started. */
    private boolean mayDig() {
        return allowDigging || (task == Task.MINE && veinStarted && mineTarget != null && vein.contains(mineTarget));
    }

    /** Stone and deepslate forms of an ore count as the same thing. */
    private boolean matches(Block block) {
        return family(block).equals(family(mineBlock));
    }

    private static String family(Block block) {
        return BuiltInRegistries.BLOCK.getKey(block).toString().replace(":deepslate_", ":");
    }

    /** Finish the current vein before looking for another one. */
    private Pos nextTarget(WorldGrid grid, Pos feet) {
        vein.removeIf(p -> skipped.contains(p) || !matches(grid.state(p).getBlock()) || !grid.safeToMine(p));
        Pos inVein = vein.stream().min(Comparator.comparingDouble(p -> p.distance(feet))).orElse(null);
        if (inVein != null) return inVein;

        veinStarted = false;
        Pos found = findTarget(grid, feet);
        if (found == null) return null;
        // Remember every connected block, including diagonal neighbours.
        ArrayDeque<Pos> queue = new ArrayDeque<>(List.of(found));
        Set<Pos> seen = new HashSet<>(queue);
        while (!queue.isEmpty() && seen.size() < 128) {
            Pos p = queue.poll();
            vein.add(p);
            for (int x = -1; x <= 1; x++) {
                for (int y = -1; y <= 1; y++) {
                    for (int z = -1; z <= 1; z++) {
                        Pos n = p.add(x, y, z);
                        if (seen.add(n) && matches(grid.state(n).getBlock())) queue.add(n);
                    }
                }
            }
        }
        return found;
    }

    private Pos findTarget(WorldGrid grid, Pos feet) {
        Pos best = null;
        double bestDist = Double.MAX_VALUE;
        for (int x = -SCAN_RADIUS; x <= SCAN_RADIUS; x++) {
            for (int y = -SCAN_HEIGHT; y <= SCAN_HEIGHT; y++) {
                for (int z = -SCAN_RADIUS; z <= SCAN_RADIUS; z++) {
                    Pos p = feet.add(x, y, z);
                    double d = p.distance(feet);
                    if (d < bestDist && !skipped.contains(p) && matches(grid.state(p).getBlock())
                            && grid.safeToMine(p)) {
                        best = p;
                        bestDist = d;
                    }
                }
            }
        }
        return best;
    }

    /** The point on a block to look at: the near side, at middle height. */
    private Vec3 aimPoint(Pos p) {
        Vec3 eye = mc.player.getEyePosition();
        return new Vec3(Math.max(p.x() + 0.1, Math.min(eye.x, p.x() + 0.9)), p.y() + 0.5,
                Math.max(p.z() + 0.1, Math.min(eye.z, p.z() + 0.9)));
    }

    /** Null if the block is in reach and in sight, otherwise what is in front (or itself if too far). */
    private Pos blocking(Pos p) {
        Vec3 eye = mc.player.getEyePosition(), point = aimPoint(p);
        if (eye.distanceTo(point) > mc.player.blockInteractionRange() - 0.2) return p;
        BlockHitResult hit = mc.level.clip(new ClipContext(eye, point, ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE, mc.player));
        if (hit.getType() != HitResult.Type.BLOCK) return null;
        BlockPos at = hit.getBlockPos();
        Pos seen = new Pos(at.getX(), at.getY(), at.getZ());
        return seen.equals(p) ? null : seen;
    }

    /** Aim at a block and hold attack, only while the crosshair is really on that block. */
    private void dig(WorldGrid grid, Pos p) {
        LocalPlayer player = mc.player;
        var state = grid.state(p);
        int slot = player.getInventory().getSelectedSlot();
        float speed = player.getInventory().getItem(slot).getDestroySpeed(state);
        for (int i = 0; i < 9; i++) {
            float s = player.getInventory().getItem(i).getDestroySpeed(state);
            if (s > speed) {
                slot = i;
                speed = s;
            }
        }
        player.getInventory().setSelectedSlot(slot);

        Vec3 point = aimPoint(p), eye = player.getEyePosition();
        double dx = point.x - eye.x, dy = point.y - eye.y, dz = point.z - eye.z;
        player.setYRot((float) (Math.toDegrees(Math.atan2(dz, dx)) - 90));
        player.setXRot((float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))));
        holdingKeys = true;
        if (mc.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
                && hit.getBlockPos().equals(WorldGrid.toBlock(p))) {
            mc.options.keyAttack.setDown(true);
        }
        // Stay afloat while mining from water.
        if (player.isInWater()) mc.options.keyJump.setDown(true);
    }

    /** Only releases keys this mod pressed, so manual play is never affected. */
    private void release() {
        if (!holdingKeys) return;
        mc.options.keyUp.setDown(false);
        mc.options.keyJump.setDown(false);
        mc.options.keyShift.setDown(false);
        mc.options.keyAttack.setDown(false);
        holdingKeys = false;
    }

    private void drawPath() {
        for (int i = index; i < Math.min(path.size(), index + 40); i++) {
            Pos p = path.get(i);
            mc.level.addParticle(ParticleTypes.END_ROD, p.x() + 0.5, p.y() + 0.2, p.z() + 0.5, 0, 0, 0);
        }
    }
}
