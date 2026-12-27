package dev.pathpilot.client;

import dev.pathpilot.core.Grid;
import dev.pathpilot.core.Pos;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Reads the live client world. Make one on the client thread; it may then be read from the route search
 * thread too, as Baritone does, so that searching never holds up the game.
 */
final class WorldGrid implements Grid {
    /** Blocks we placed; never broken again, which stops place-then-mine loops. */
    static final Set<Pos> PLACED = ConcurrentHashMap.newKeySet();
    static final Set<Pos> JUNK = ConcurrentHashMap.newKeySet();
    /** Where placing a block timed out, so routes stop asking for it. */
    static final Set<Pos> UNPLACEABLE = ConcurrentHashMap.newKeySet();
    /** Working out a block's shape is the slow part, and the answer is the same for every block like it. */
    private static final Map<BlockState, Cell> SHAPES = new ConcurrentHashMap<>();

    private final ClientLevel level;

    /** The inventory as it was, for judging how long digging takes. */
    private final List<ItemStack> tools = new ArrayList<>(36);
    private final Map<BlockState, Double> digCosts = new ConcurrentHashMap<>();

    WorldGrid(ClientLevel level) {
        this.level = level;
        var player = Minecraft.getInstance().player;
        for (int i = 0; player != null && i < 36; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty()) tools.add(stack.copy());
        }
    }

    @Override
    public boolean canPlace(Pos p) { return !UNPLACEABLE.contains(p); }

    @Override
    public boolean avoid(Pos p) { return JUNK.contains(p); }

    static BlockPos toBlock(Pos p) { return new BlockPos(p.x(), p.y(), p.z()); }

    BlockState state(Pos p) { return level.getBlockState(toBlock(p)); }

    private boolean loaded(Pos p) {
        return p.y() >= level.getMinY() && p.y() <= level.getMaxY() && level.getChunkSource().hasChunk(p.x() >> 4, p.z() >> 4);
    }

    private static boolean harmful(Block b) {
        return b == Blocks.LAVA || b == Blocks.FIRE || b == Blocks.SOUL_FIRE || b == Blocks.CACTUS
                || b == Blocks.MAGMA_BLOCK || b == Blocks.SWEET_BERRY_BUSH || b == Blocks.POWDER_SNOW
                || b == Blocks.CAMPFIRE || b == Blocks.SOUL_CAMPFIRE;
    }

    @Override
    public double surface(Pos p) {
        VoxelShape shape = state(p).getCollisionShape(level, toBlock(p));
        return shape.isEmpty() ? 1 : Math.min(1, shape.max(Direction.Axis.Y));
    }

    @Override
    public boolean canJumpFrom(Pos p) { return state(p).getBlock() != Blocks.HONEY_BLOCK; }

    @Override
    public boolean hazard(Pos p) { return loaded(p) && harmful(state(p).getBlock()); }

    @Override
    public Cell cell(Pos p) {
        if (!loaded(p)) return Cell.BLOCKED;
        BlockState s = state(p);
        Cell known = SHAPES.get(s);
        if (known == null) SHAPES.put(s, known = classify(s, p));
        return known;
    }

    private Cell classify(BlockState s, Pos p) {
        Block b = s.getBlock();
        if (harmful(b) || b == Blocks.COBWEB) return Cell.BLOCKED;
        VoxelShape shape = s.getCollisionShape(level, toBlock(p));
        if (shape.isEmpty()) return s.getFluidState().isEmpty() ? Cell.OPEN : Cell.WATER;
        double height = shape.max(Direction.Axis.Y);
        if (height <= 0.2) return s.getFluidState().isEmpty() ? Cell.OPEN : Cell.WATER; // carpet, snow
        if (height > 1.0 || b instanceof DoorBlock) return Cell.BLOCKED;   // fences, walls, doors
        // Too narrow to stand or jump on: dripstone, rods, chains, panes.
        if (b == Blocks.POINTED_DRIPSTONE
                || shape.max(Direction.Axis.X) - shape.min(Direction.Axis.X) < 0.7
                || shape.max(Direction.Axis.Z) - shape.min(Direction.Axis.Z) < 0.7) {
            return Cell.BLOCKED;
        }
        return Cell.SOLID;
    }

    /** Never break containers, unbreakable blocks, or blocks holding back liquid or gravel. */
    boolean safeToBreak(Pos p) {
        return !PLACED.contains(p) && breakable(p);
    }

    boolean placedByUs(Pos p) { return PLACED.contains(p) && breakable(p); }

    @Override
    public double ownCost(Pos p) { return placedByUs(p) ? miningCost(p) : Double.POSITIVE_INFINITY; }

    private boolean breakable(Pos p) {
        if (!loaded(p)) return false;
        BlockState s = state(p);
        if (s.hasBlockEntity() || s.getDestroySpeed(level, toBlock(p)) < 0) return false;
        if (state(p.up()).getBlock() instanceof FallingBlock) return false;
        Pos[] around = {p.up(), p.down(), p.add(1, 0, 0), p.add(-1, 0, 0), p.add(0, 0, 1), p.add(0, 0, -1)};
        for (Pos n : around) {
            if (!state(n).getFluidState().isEmpty()) return false;
        }
        return true;
    }

    /** Looser rule for a block being mined on purpose: water is acceptable, lava is not. */
    boolean safeToMine(Pos p) {
        if (!loaded(p)) return false;
        BlockState s = state(p);
        if (s.hasBlockEntity() || s.getDestroySpeed(level, toBlock(p)) < 0) return false;
        if (state(p.up()).getBlock() instanceof FallingBlock) return false;
        Pos[] around = {p.up(), p.down(), p.add(1, 0, 0), p.add(-1, 0, 0), p.add(0, 0, 1), p.add(0, 0, -1)};
        for (Pos n : around) {
            if (state(n).getFluidState().is(FluidTags.LAVA)) return false;
        }
        return true;
    }

    @Override
    public double breakCost(Pos p) {
        return safeToBreak(p) ? miningCost(p) : Double.POSITIVE_INFINITY;
    }

    private double miningCost(Pos p) {
        return digCosts.computeIfAbsent(state(p), s -> {
            float speed = 1;
            boolean drops = !s.requiresCorrectToolForDrops();
            for (ItemStack stack : tools) {
                speed = Math.max(speed, stack.getDestroySpeed(s));
                drops |= stack.isCorrectToolForDrops(s);
            }
            // Mining time in ticks, converted to blocks walked (4.6 ticks each), plus a small tiebreaker.
            float ticks = s.getDestroySpeed(level, toBlock(p)) * (drops ? 30 : 100) / speed;
            return 1 + Math.min(60, (ticks + 2) / 4.6);
        });
    }
}
