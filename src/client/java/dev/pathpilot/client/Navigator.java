package dev.pathpilot.client;

import dev.pathpilot.core.Goal;
import dev.pathpilot.core.Grid.Cell;
import dev.pathpilot.core.Pathfinder;
import dev.pathpilot.core.Pos;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;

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
        var result = new Pathfinder(grid, allowDigging).find(feet, goal, 30000, 40);
        double estimate = goal.estimate(feet);
        if (task != Task.FOLLOW) {
            // Give up if repeated replanning is not getting any closer.
            replans = estimate < bestGoalEstimate - 1 ? 0 : replans + 1;
            bestGoalEstimate = Math.min(bestGoalEstimate, estimate);
        }
        if (result.path().size() < 2 || replans > 8) {
            if (task == Task.MINE) {
                if (mineTarget != null) skipped.add(mineTarget);
                mineTarget = null;
                goal = null;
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
                if (!allowDigging || !grid.safeToBreak(p) || ++miningTicks > 400) {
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
        boolean level = feet.y() == to.y() || (player.isInWater() && Math.abs(feet.y() - to.y()) <= 1);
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
        boolean swim = player.isInWater() && to.y() >= feet.y();
        keys.keyJump.setDown(stepUp || swim);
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
        if (mineTarget != null && grid.state(mineTarget).getBlock() != mineBlock) {
            Pos gap = mineTarget;
            while (grid.cell(gap.down()) == Cell.OPEN && gap.y() > feet.y() - 2) gap = gap.down();
            collect = grid.cell(gap.down()) == Cell.SOLID ? gap : null;
            collectTicks = 0;
            mineTarget = null;
            goal = null;
            path = List.of();
            replans = 0;
            bestGoalEstimate = Double.MAX_VALUE;
            return true;
        }
        if (mineTarget != null && Goal.canReach(feet, mineTarget) && mc.player.onGround()) {
            boolean underFeet = mineTarget.x() == feet.x() && mineTarget.z() == feet.z() && mineTarget.y() < feet.y();
            // Never open a hole under the player unless there is ground right below it.
            if (++miningTicks > 400 || (underFeet && grid.cell(mineTarget.down()) != Cell.SOLID)) {
                skipped.add(mineTarget);
                mineTarget = null;
                goal = null;
                miningTicks = 0;
            } else {
                dig(grid, mineTarget);
            }
            return true;
        }
        if (goal == null) {
            mineTarget = findTarget(grid, feet);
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
        return false;
    }

    private Pos findTarget(WorldGrid grid, Pos feet) {
        Pos best = null;
        double bestDist = Double.MAX_VALUE;
        for (int x = -SCAN_RADIUS; x <= SCAN_RADIUS; x++) {
            for (int y = -SCAN_HEIGHT; y <= SCAN_HEIGHT; y++) {
                for (int z = -SCAN_RADIUS; z <= SCAN_RADIUS; z++) {
                    Pos p = feet.add(x, y, z);
                    double d = p.distance(feet);
                    if (d < bestDist && !skipped.contains(p) && grid.state(p).getBlock() == mineBlock
                            && grid.safeToBreak(p)) {
                        best = p;
                        bestDist = d;
                    }
                }
            }
        }
        return best;
    }

    /** Aim at a block and hold attack, using the best hotbar tool. */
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

        double dx = p.x() + 0.5 - player.getX(), dy = p.y() + 0.5 - player.getEyeY(), dz = p.z() + 0.5 - player.getZ();
        player.setYRot((float) (Math.toDegrees(Math.atan2(dz, dx)) - 90));
        player.setXRot((float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))));
        holdingKeys = true;
        mc.options.keyAttack.setDown(true);
    }

    /** Only releases keys this mod pressed, so manual play is never affected. */
    private void release() {
        if (!holdingKeys) return;
        mc.options.keyUp.setDown(false);
        mc.options.keyJump.setDown(false);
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
