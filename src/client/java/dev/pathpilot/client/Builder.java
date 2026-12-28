package dev.pathpilot.client;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.pathpilot.core.Goal;
import dev.pathpilot.core.Pos;
import dev.pathpilot.core.Schematic;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Makes a box of the world match a schematic, one layer at a time: break what is wrong, place what is
 * missing, and walk to wherever the rest can be reached. Modelled on the behaviour of Baritone's builder.
 */
final class Builder {
    /** Properties that are decided by how a block is placed; others follow from the neighbours. */
    private static final Set<String> PLACEMENT = Set.of("facing", "axis", "half", "type", "face", "hinge",
            "rotation", "attachment");

    private record Work(Pos pos, BlockState want, boolean dig) {}

    /** Where to click and which way to look so the block comes out right. */
    private record Click(BlockPos against, Direction face, Vec3 point, boolean sneak) {}

    /** The placement being worked on; kept until done so the view doesn't flit between blocks. */
    private Work placing;
    private Click click;
    private int onTarget, waited, idle;
    private final Map<Pos, Integer> failures = new HashMap<>();
    private final List<Pos> goalWork = new ArrayList<>();
    private Set<Pos> spots = Set.of();
    private final java.util.Random random = new java.util.Random();

    /** Cheap blocks that stay put, for plugging water and lava. */
    static final List<Item> FILLER = List.of(Items.COBBLESTONE, Items.COBBLED_DEEPSLATE, Items.DIRT,
            Items.STONE, Items.NETHERRACK, Items.ANDESITE, Items.DIORITE, Items.GRANITE, Items.TUFF);

    private final Minecraft mc = Minecraft.getInstance();
    private final Navigator nav;
    private final Restock restock;
    private int turns;
    private boolean mirror;

    private BlockState[] wanted;
    private boolean[] ignored;
    private int width, height, length;
    private Pos origin;
    private boolean clearAir, clearing;
    private int layer, finalPass;
    private final Set<Pos> deferred = new HashSet<>();
    private final Map<Item, Integer> missing = new HashMap<>();
    private List<Work> work = List.of();
    private int retries, unfinished, nextScan, nextPlace;

    Builder(Navigator nav) {
        this.nav = nav;
        this.restock = new Restock(nav);
    }

    /** A schematic as block states, turned and mirrored like the positions already were. */
    record Blueprint(BlockState[] wanted, boolean[] ignored, int unknown) {
        static Blueprint read(Schematic schematic, int turns, boolean mirror) {
            BlockState[] wanted = new BlockState[schematic.volume()];
            boolean[] ignored = new boolean[schematic.volume()];
            Map<String, BlockState> parsed = new HashMap<>();
            Rotation rotation = Rotation.values()[Math.floorMod(turns, 4)];
            int unknown = 0;
            for (int y = 0, i = 0; y < schematic.height; y++) {
                for (int z = 0; z < schematic.length; z++) {
                    for (int x = 0; x < schematic.width; x++, i++) {
                        String text = schematic.get(x, y, z);
                        if (text == null) continue;
                        if (text.equals(Schematic.IGNORE)) {
                            ignored[i] = true;
                            continue;
                        }
                        BlockState state = parsed.computeIfAbsent(text, t -> {
                            BlockState read = parse(t);
                            if (read == null) return null;
                            if (mirror) read = read.mirror(Mirror.FRONT_BACK);
                            return read.rotate(rotation);
                        });
                        // Fluids can't be placed by hand, and the other half of a door or bed places itself.
                        if (state == null || state.getBlock().asItem() == Items.AIR || secondHalf(state)) {
                            ignored[i] = true;
                            if (state == null) unknown++;
                            continue;
                        }
                        wanted[i] = state;
                    }
                }
            }
            return new Blueprint(wanted, ignored, unknown);
        }
    }

    boolean usingScreen() { return restock.usingScreen(); }

    /** Stop any trip to the supply chests. */
    void cancel() { restock.cancel(); }

    /** Returns null on success, or why the schematic can't be used. */
    String start(Schematic schematic, Pos origin, boolean clearAir, boolean clearing, int turns, boolean mirror) {
        Blueprint print = Blueprint.read(schematic, turns, mirror);
        wanted = print.wanted();
        ignored = print.ignored();
        width = schematic.width;
        height = schematic.height;
        length = schematic.length;
        this.origin = origin;
        this.clearAir = clearAir;
        this.clearing = clearing;
        int unknown = print.unknown();
        Set<String> items = new HashSet<>();
        for (BlockState state : wanted) {
            if (state != null) items.add(BuiltInRegistries.ITEM.getKey(state.getBlock().asItem()).getPath());
        }
        // Don't use the schematic's own materials up as scaffolding.
        Supplies.RESERVED.clear();
        Supplies.RESERVED.addAll(items);
        layer = clearing ? height - 1 : 0;
        finalPass = 0;
        deferred.clear();
        missing.clear();
        work = List.of();
        retries = unfinished = nextScan = nextPlace = 0;
        failures.clear();
        forget();
        // Everything already correct, on every layer, is off limits to route digging.
        WorldGrid world = new WorldGrid(mc.level);
        for (int i = 0; i < wanted.length; i++) {
            if (wanted[i] == null) continue;
            Pos p = origin.add(i % width, i / (width * length), (i / width) % length);
            if (matches(world.state(p), wanted[i])) WorldGrid.PLACED.add(p);
        }
        return unknown > 0 ? unknown + " blocks use unknown types and will be skipped." : null;
    }

    static BlockState parse(String text) {
        try {
            return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, text, false).blockState();
        } catch (CommandSyntaxException e) {
            return null;
        }
    }

    private static boolean secondHalf(BlockState state) {
        for (Property<?> p : state.getProperties()) {
            String value = state.getValue(p).toString();
            if (p.getName().equals("part") && value.equals("head")) return true;
            // Doors and tall plants use half=upper; stairs and trapdoors use half=top.
            if (p.getName().equals("half") && value.equals("upper")) return true;
        }
        return false;
    }

    String status() {
        if (width == 0) return "No build";
        if (restock.busy()) return "Restocking from your supply chest";
        int done = clearing ? height - layer : layer + 1;
        return (clearing ? "Clearing" : "Building") + " layer " + Math.max(1, Math.min(done, height)) + "/" + height
                + (work.isEmpty() ? "" : ", " + work.size() + " to do");
    }

    private void forget() {
        placing = null;
        click = null;
        onTarget = waited = idle = 0;
        goalWork.clear();
        spots = Set.of();
    }

    /** Returns true while working from where we stand; false to let the navigator walk. */
    boolean tick(WorldGrid grid, Pos feet) {
        if (restock.busy()) {
            boolean here = restock.tick(grid, feet);
            if (!restock.busy()) {
                forget();
                work = List.of();
            }
            return here;
        }
        if (work.isEmpty() || nextScan-- <= 0) {
            work = scan(grid);
            nextScan = 10;
        }
        if (work.isEmpty()) {
            advance();
            return true;
        }
        if (placing != null) {
            if (stillNeeded(grid, placing) && placeTick(grid)) return true;
            placing = null;
            click = null;
        }

        List<Work> near = new ArrayList<>(work);
        near.sort(Comparator.comparingDouble(w -> w.pos().distance(feet)));
        // While clearing, liquids are plugged before anything next to them is opened up.
        if (clearing ? placeSome(grid, near) || digSome(grid, feet, near)
                : digSome(grid, feet, near) || placeSome(grid, near)) return true;
        return travel(grid, feet, near);
    }

    private boolean digSome(WorldGrid grid, Pos feet, List<Work> near) {
        for (Work w : near) {
            if (!w.dig() || deferred.contains(w.pos()) || !stillNeeded(grid, w)) continue;
            // Don't open a drop under our own feet.
            if (w.pos().x() == feet.x() && w.pos().z() == feet.z() && w.pos().y() < feet.y()
                    && !Goal.safeBelow(grid, w.pos())) continue;
            if (nav.blocking(w.pos()) == null) {
                nav.dig(grid, w.pos());
                nav.progressed();
                idle = 0;
                return true;
            }
        }
        return false;
    }

    private boolean placeSome(WorldGrid grid, List<Work> near) {
        // Farthest first, as a person would, so new blocks don't hide the ones behind them.
        for (int i = near.size() - 1; i >= 0; i--) {
            Work w = near.get(i);
            if (w.dig() || deferred.contains(w.pos()) || !canStartPlacing(grid, w)) continue;
            placing = w;
            click = findClick(mc.player.getEyePosition(), grid, w);
            if (click == null) {
                placing = null;
                continue;
            }
            onTarget = waited = 0;
            goalWork.clear();
            placeTick(grid);
            return true;
        }
        return false;
    }

    /** Nothing can be done from here: go to a spot from which something really can be. */
    private boolean travel(WorldGrid grid, Pos feet, List<Work> near) {
        boolean stale = nav.needsGoal() || goalWork.isEmpty() || work.stream()
                .noneMatch(w -> goalWork.contains(w.pos()) && !deferred.contains(w.pos()));
        if (stale) {
            goalWork.clear();
            Set<Pos> found = new HashSet<>();
            int searched = 0;
            for (Work w : near) {
                if (deferred.contains(w.pos()) || !stillNeeded(grid, w)) continue;
                if (!w.dig() && missing.containsKey(w.want().getBlock().asItem())) continue;
                List<Pos> usable = standingSpots(grid, w);
                if (usable.isEmpty()) {
                    deferred.add(w.pos()); // nowhere to do it from yet; neighbours may change that
                } else {
                    goalWork.add(w.pos());
                    found.addAll(usable);
                }
                if (goalWork.size() >= 4 || ++searched >= 12) break;
            }
            if (found.isEmpty()) {
                if (searched == 0) giveUpOnRest();
                return true;
            }
            spots = found.stream().sorted(Comparator.comparingDouble(p -> p.distance(feet))).limit(48)
                    .collect(java.util.stream.Collectors.toSet());
            idle = 0;
            nav.head(Goal.spots(spots));
        }
        if (spots.contains(feet)) {
            // Settle into the middle of the spot, where it was judged from.
            nav.nudge(feet);
            if (++idle > 20) unreachable();
            return true;
        }
        return false;
    }

    /** Cells to stand in (possibly after pillaring there) from which this work can be done. */
    private List<Pos> standingSpots(WorldGrid grid, Work w) {
        List<Pos> usable = new ArrayList<>();
        Pos t = w.pos();
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                for (int dy = -3; dy <= 2; dy++) {
                    Pos p = t.add(dx, dy, dz);
                    // Never a spot where our own body would fill the target.
                    if (p.equals(t) || p.up().equals(t)) continue;
                    if (grid.cell(p) != dev.pathpilot.core.Grid.Cell.OPEN
                            || grid.cell(p.up()) != dev.pathpilot.core.Grid.Cell.OPEN) continue;
                    Vec3 eye = new Vec3(p.x() + 0.5, p.y() + 1.62, p.z() + 0.5);
                    if (w.dig() ? Goal.canSee(grid, p, t) : findClick(eye, grid, w) != null) usable.add(p);
                }
            }
        }
        return usable;
    }

    private boolean canStartPlacing(WorldGrid grid, Work w) {
        LocalPlayer player = mc.player;
        Item item = w.want().getBlock().asItem();
        return stillNeeded(grid, w)
                && !player.getBoundingBox().intersects(new AABB(WorldGrid.toBlock(w.pos())))
                && (player.onGround() || player.isInWater())
                && (has(item) || player.hasInfiniteMaterials())
                && player.getEyePosition().distanceTo(Vec3.atCenterOf(WorldGrid.toBlock(w.pos()))) < 5.5;
    }

    private void advance() {
        deferred.clear();
        failures.clear();
        retries = 0;
        forget();
        if (clearing ? --layer >= 0 : ++layer < height) return;
        // One more sweep from the start, to tidy scaffolding and catch anything knocked off.
        if (finalPass++ == 0) {
            layer = clearing ? height - 1 : 0;
            unfinished = 0;
            return;
        }
        String left = unfinished > 0 ? " " + unfinished + " blocks couldn't be done." : "";
        nav.stop((clearing ? "Area cleared." : "Build finished.") + left);
    }

    /** The navigator couldn't get to the chosen work: set it aside for now. */
    void unreachable() {
        if (restock.busy()) {
            restock.unreachable();
            return;
        }
        deferred.addAll(goalWork);
        goalWork.clear();
        spots = Set.of();
        idle = 0;
    }

    private void giveUpOnRest() {
        if (!missing.isEmpty()) {
            if (!nav.supplyChests.isEmpty()) {
                Map<Item, Integer> want = stillToGet();
                missing.forEach((item, n) -> want.merge(item, n, Math::max));
                restock.start(want, this::shortage);
                return;
            }
            StringBuilder list = new StringBuilder();
            missing.forEach((item, n) -> list.append(' ').append(n).append(' ')
                    .append(BuiltInRegistries.ITEM.getKey(item).getPath()).append(','));
            nav.stop("Paused for materials:" + list.substring(0, list.length() - 1)
                    + ". Restock and press Start again; finished blocks are kept.");
            return;
        }
        if (retries++ < 1) {
            deferred.clear();
            return;
        }
        if (!deferred.isEmpty()) {
            nav.tell("Skipping " + deferred.size() + " blocks on this layer that I can't place from anywhere."
                    + " Scaffolding needs dirt or cobblestone.");
        }
        unfinished += deferred.size();
        work = List.of();
        advance();
    }

    /** What the rest of the build needs beyond what is carried. */
    private Map<Item, Integer> stillToGet() {
        Map<Item, Integer> need = new HashMap<>();
        WorldGrid world = new WorldGrid(mc.level);
        for (int i = 0; i < wanted.length; i++) {
            if (wanted[i] == null) continue;
            Pos p = origin.add(i % width, i / (width * length), (i / width) % length);
            if (!matches(world.state(p), wanted[i])) need.merge(wanted[i].getBlock().asItem(), 1, Integer::sum);
        }
        for (ItemStack stack : mc.player.getInventory().getNonEquipmentItems()) {
            need.computeIfPresent(stack.getItem(), (item, n) -> n > stack.getCount() ? n - stack.getCount() : null);
        }
        return need;
    }

    /** The supply chests had nothing we could use. */
    private void shortage() {
        StringBuilder list = new StringBuilder();
        missing.forEach((item, n) -> list.append(' ').append(n).append(' ')
                .append(BuiltInRegistries.ITEM.getKey(item).getPath()).append(','));
        nav.stop("Paused: your supply chests don't have" + list.substring(0, Math.max(0, list.length() - 1))
                + ". Fill them and press Resume.");
    }

    /** Water or lava in or around this layer would flood the hole: put a block in each such cell. */
    private void seal(WorldGrid grid, List<Work> found) {
        Item filler = Items.COBBLESTONE;
        for (Item item : FILLER) {
            if (has(item)) {
                filler = item;
                break;
            }
        }
        BlockState plug = net.minecraft.world.level.block.Block.byItem(filler).defaultBlockState();
        for (int y = layer == 0 ? -1 : layer; y <= (layer == height - 1 ? height : layer); y++) {
            boolean inside = y >= 0 && y < height;
            for (int z = -1; z <= length; z++) {
                for (int x = -1; x <= width; x++) {
                    boolean overX = x >= 0 && x < width, overZ = z >= 0 && z < length;
                    // The ring beside this layer; above and below the box, the whole face.
                    if (inside ? !overX && !overZ : !overX || !overZ) continue;
                    Pos p = origin.add(x, y, z);
                    BlockState have = grid.state(p);
                    if (have.getFluidState().isEmpty() || !have.canBeReplaced()) continue;
                    found.add(new Work(p, plug, false));
                    if (!mc.player.hasInfiniteMaterials() && !has(filler)) missing.merge(filler, 1, Integer::sum);
                }
            }
        }
    }

    private List<Work> scan(WorldGrid grid) {
        List<Work> found = new ArrayList<>();
        missing.clear();
        if (clearing) seal(grid, found);
        for (int z = 0; z < length; z++) {
            for (int x = 0; x < width; x++) {
                int i = (layer * length + z) * width + x;
                if (ignored[i]) continue;
                Pos p = origin.add(x, layer, z);
                BlockState want = wanted[i], have = grid.state(p);
                if (want == null) {
                    if (!clearAir || have.isAir() || !have.getFluidState().isEmpty()) continue;
                    if (grid.safeToMine(p)) found.add(new Work(p, null, true));
                } else if (matches(have, want)) {
                    WorldGrid.PLACED.add(p); // routes must not tunnel through finished work
                } else if (have.canBeReplaced() || addsSecondSlab(have, want)) {
                    found.add(new Work(p, want, false));
                    Item item = want.getBlock().asItem();
                    if (!mc.player.hasInfiniteMaterials() && !has(item)) missing.merge(item, 1, Integer::sum);
                } else if (grid.safeToMine(p)) {
                    found.add(new Work(p, want, true));
                }
            }
        }
        return found;
    }

    private boolean stillNeeded(WorldGrid grid, Work w) {
        BlockState have = grid.state(w.pos());
        if (w.dig()) return w.want() == null ? !have.isAir() && have.getFluidState().isEmpty()
                : !have.canBeReplaced() && !matches(have, w.want());
        return !matches(have, w.want()) && (have.canBeReplaced() || addsSecondSlab(have, w.want()));
    }

    static boolean matches(BlockState have, BlockState want) {
        if (have.getBlock() != want.getBlock()) return false;
        for (Property<?> p : want.getProperties()) {
            if (PLACEMENT.contains(p.getName()) && !have.getValue(p).equals(want.getValue(p))) return false;
        }
        return true;
    }

    private static String value(BlockState state, String property) {
        for (Property<?> p : state.getProperties()) {
            if (p.getName().equals(property)) return state.getValue(p).toString().toLowerCase(java.util.Locale.ROOT);
        }
        return "";
    }

    private static boolean addsSecondSlab(BlockState have, BlockState want) {
        return have.getBlock() == want.getBlock() && value(want, "type").equals("double")
                && !value(have, "type").equals("double");
    }

    private boolean has(Item item) {
        for (int i = 0; i < 36; i++) {
            if (mc.player.getInventory().getItem(i).is(item)) return true;
        }
        return false;
    }

    private void failed(Pos p) {
        if (failures.merge(p, 1, Integer::sum) >= 3) deferred.add(p);
        placing = null;
        click = null;
    }

    /** Turn to the chosen face and click it once the crosshair is genuinely on it. */
    private boolean placeTick(WorldGrid grid) {
        LocalPlayer player = mc.player;
        Work w = placing;
        Item item = w.want().getBlock().asItem();
        if (player.getBoundingBox().intersects(new AABB(WorldGrid.toBlock(w.pos())))
                || (!has(item) && !player.hasInfiniteMaterials())) {
            return false;
        }
        if (!player.getMainHandItem().is(item)) {
            if (!Supplies.hold(mc, s -> s.is(item))) {
                int slot = player.getInventory().getSelectedSlot();
                mc.gameMode.handleCreativeModeItemAdd(new ItemStack(item, 64), 36 + slot);
                player.getInventory().setItem(slot, new ItemStack(item, 64));
            }
            return true;
        }
        nav.progressed();
        idle = 0;
        nav.lookAt(click.point());
        if (click.sneak()) nav.press(mc.options.keyShift);
        if (++waited > 40) {
            failed(w.pos());
            return true;
        }
        if (!(mc.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK
                || !hit.getBlockPos().equals(click.against()) || hit.getDirection() != click.face()
                || (click.sneak() && !player.isShiftKeyDown())) {
            onTarget = 0;
            return true;
        }
        // The server knows our view from the previous tick, so hold still on the face briefly.
        if (++onTarget < 3 || ticks() < nextPlace) return true;
        BlockState have = grid.state(w.pos());
        BlockState result = predict(new ItemStack(item), hit, player.getYRot(), player.getXRot());
        if (result == null || !acceptable(result, have, w.want())) {
            failed(w.pos());
            return true;
        }
        mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
        player.swing(InteractionHand.MAIN_HAND);
        nextPlace = ticks() + 4 + random.nextInt(2);
        // If it comes out wrong anyway, the next scan removes it; don't try forever.
        if (failures.merge(w.pos(), 1, Integer::sum) > 4) deferred.add(w.pos());
        placing = null;
        click = null;
        nextScan = 2;
        return true;
    }

    private int ticks() { return (int) mc.level.getGameTime(); }

    private static boolean acceptable(BlockState result, BlockState have, BlockState want) {
        if (addsSecondSlab(have, want)) return result.getBlock() == want.getBlock();
        if (value(want, "type").equals("double")) {
            return result.getBlock() == want.getBlock(); // first of two slabs
        }
        return matches(result, want);
    }

    /** What the game says would appear if this click were made while looking this way. */
    private BlockState predict(ItemStack stack, BlockHitResult hit, float yaw, float pitch) {
        LocalPlayer player = mc.player;
        float oldYaw = player.getYRot(), oldPitch = player.getXRot();
        player.setYRot(yaw);
        player.setXRot(pitch);
        try {
            BlockPlaceContext context = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, stack, hit);
            if (!context.canPlace()) return null;
            BlockState state = stack.getItem() instanceof net.minecraft.world.item.BlockItem item
                    ? item.getBlock().getStateForPlacement(context) : null;
            return state != null && state.canSurvive(mc.level, context.getClickedPos()) ? state : null;
        } finally {
            player.setYRot(oldYaw);
            player.setXRot(oldPitch);
        }
    }

    /**
     * A face that can honestly be clicked from this eye position: turned toward the eye, within reach,
     * first thing the line of sight meets, and giving the wanted block for that viewing angle.
     */
    private Click findClick(Vec3 eye, WorldGrid grid, Work w) {
        LocalPlayer player = mc.player;
        BlockPos target = WorldGrid.toBlock(w.pos());
        BlockState have = grid.state(w.pos());
        ItemStack stack = new ItemStack(w.want().getBlock().asItem());
        boolean slab = addsSecondSlab(have, w.want());
        for (Direction side : Direction.values()) {
            BlockPos against = slab ? target : target.relative(side);
            Direction face = slab ? (value(have, "type").equals("bottom") ? Direction.UP : Direction.DOWN)
                    : side.getOpposite();
            BlockState support = mc.level.getBlockState(against);
            if (!slab && (support.canBeReplaced() || support.getShape(mc.level, against).isEmpty())) continue;
            boolean upright = face.getAxis().isHorizontal();
            for (double height : upright ? new double[] {0.3, 0.7} : new double[] {0.5}) {
                // Not the exact middle every time, but the same for the same block.
                int hash = (target.hashCode() * 31 + face.ordinal()) * 0x9E3779B1;
                double a = ((hash >>> 8 & 255) / 255.0 - 0.5) * 0.3, b = ((hash >>> 20 & 255) / 255.0 - 0.5) * 0.3;
                Vec3 point = new Vec3(
                        against.getX() + 0.5 + face.getStepX() * 0.5 + (face.getStepX() == 0 ? a : 0),
                        against.getY() + (upright ? height : 0.5 + face.getStepY() * 0.5),
                        against.getZ() + 0.5 + face.getStepZ() * 0.5 + (face.getStepZ() == 0 ? (upright ? a : b) : 0));
                if (slab) point = new Vec3(point.x, target.getY() + 0.5, point.z);
                Vec3 toEye = eye.subtract(point);
                double facing = toEye.x * face.getStepX() + toEye.y * face.getStepY() + toEye.z * face.getStepZ();
                if (facing <= 0.05 || eye.distanceTo(point) > player.blockInteractionRange() - 0.5) continue;
                BlockHitResult seen = mc.level.clip(new ClipContext(eye, point.add(-face.getStepX() * 0.02,
                        -face.getStepY() * 0.02, -face.getStepZ() * 0.02), ClipContext.Block.OUTLINE,
                        ClipContext.Fluid.NONE, player));
                if (seen.getType() != HitResult.Type.BLOCK || !seen.getBlockPos().equals(against)
                        || seen.getDirection() != face) continue;
                float yaw = Navigator.yawTo(point.x - eye.x, point.z - eye.z);
                float pitch = (float) -Math.toDegrees(Math.atan2(point.y - eye.y,
                        Math.hypot(point.x - eye.x, point.z - eye.z)));
                BlockState result = predict(stack, seen, yaw, pitch);
                if (result == null || !acceptable(result, have, w.want())) continue;
                boolean sneak = support.hasBlockEntity() || support.getBlock() == Blocks.CRAFTING_TABLE;
                return new Click(against, face, seen.getLocation(), sneak);
            }
        }
        return null;
    }

    /** Outline of the whole box, plus the blocks still to do in this layer. */
    void draw() {
        if (width == 0) return;
        Gizmos.cuboid(new AABB(origin.x(), origin.y(), origin.z(), origin.x() + width, origin.y() + height,
                origin.z() + length), GizmoStyle.stroke(0xFFFFFFFF)).setAlwaysOnTop();
        int shown = 0;
        for (Work w : work) {
            if (shown++ >= 200) break;
            Gizmos.cuboid(WorldGrid.toBlock(w.pos()), GizmoStyle.stroke(w.dig() ? 0xFFFF5030 : 0xFF30D0FF));
        }
    }
}
