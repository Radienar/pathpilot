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
    private record Click(BlockHitResult hit, float yaw, float pitch, boolean sneak) {}

    private final Minecraft mc = Minecraft.getInstance();
    private final Navigator nav;

    private BlockState[] wanted;
    private boolean[] ignored;
    private int width, height, length;
    private Pos origin;
    private boolean clearAir, clearing;
    private int layer, finalPass;
    private final Set<Pos> deferred = new HashSet<>();
    private final Map<Item, Integer> missing = new HashMap<>();
    private List<Work> work = List.of();
    private int retries, unfinished, nextScan, nextPlace, aiming;
    private Work current;

    Builder(Navigator nav) { this.nav = nav; }

    /** Returns null on success, or why the schematic can't be used. */
    String start(Schematic schematic, Pos origin, boolean clearAir, boolean clearing) {
        wanted = new BlockState[schematic.volume()];
        ignored = new boolean[schematic.volume()];
        width = schematic.width;
        height = schematic.height;
        length = schematic.length;
        this.origin = origin;
        this.clearAir = clearAir;
        this.clearing = clearing;
        Map<String, BlockState> parsed = new HashMap<>();
        Set<String> items = new HashSet<>();
        int unknown = 0;
        for (int y = 0; y < height; y++) {
            for (int z = 0; z < length; z++) {
                for (int x = 0; x < width; x++) {
                    String text = schematic.get(x, y, z);
                    if (text == null) continue;
                    int i = (y * length + z) * width + x;
                    if (text.equals(Schematic.IGNORE)) {
                        ignored[i] = true;
                        continue;
                    }
                    BlockState state = parsed.computeIfAbsent(text, Builder::parse);
                    // Fluids can't be placed by hand, and the other half of a door or bed places itself.
                    if (state == null || state.getBlock().asItem() == Items.AIR || secondHalf(state)) {
                        ignored[i] = true;
                        if (state == null) unknown++;
                        continue;
                    }
                    wanted[i] = state;
                    items.add(BuiltInRegistries.ITEM.getKey(state.getBlock().asItem()).getPath());
                }
            }
        }
        // Don't use the schematic's own materials up as scaffolding.
        Supplies.RESERVED.clear();
        Supplies.RESERVED.addAll(items);
        layer = clearing ? height - 1 : 0;
        finalPass = 0;
        deferred.clear();
        missing.clear();
        work = List.of();
        retries = unfinished = nextScan = nextPlace = aiming = 0;
        current = null;
        return unknown > 0 ? unknown + " blocks use unknown types and will be skipped." : null;
    }

    private static BlockState parse(String text) {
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
        int done = clearing ? height - layer : layer + 1;
        return (clearing ? "Clearing" : "Building") + " layer " + Math.min(done, height) + "/" + height;
    }

    /** Returns true while working from where we stand; false to let the navigator walk. */
    boolean tick(WorldGrid grid, Pos feet) {
        LocalPlayer player = mc.player;
        if (mc.level.getGameTime() % 10 == 0 || work.isEmpty() || nextScan-- <= 0) {
            work = scan(grid);
            nextScan = 10;
        }
        if (work.isEmpty()) {
            advance();
            return true;
        }
        List<Work> near = new ArrayList<>(work);
        near.sort(Comparator.comparingDouble(w -> w.pos().distance(feet)));

        for (Work w : near) {
            if (deferred.contains(w.pos()) || !stillNeeded(grid, w)) continue;
            if (w.dig()) {
                // Don't open a drop under our own feet.
                if (w.pos().x() == feet.x() && w.pos().z() == feet.z() && w.pos().y() < feet.y()
                        && !Goal.safeBelow(grid, w.pos())) continue;
                if (nav.blocking(w.pos()) == null) {
                    nav.dig(grid, w.pos());
                    nav.progressed();
                    return true;
                }
            } else if (place(grid, w)) {
                return true;
            }
        }

        // Nothing to do from here: walk to where some of the remaining work can be reached.
        if (nav.needsGoal() || current == null || !stillNeeded(grid, current) || deferred.contains(current.pos())) {
            List<Goal> goals = new ArrayList<>();
            current = null;
            for (Work w : near) {
                if (deferred.contains(w.pos())) continue;
                if (!w.dig() && missing.containsKey(w.want().getBlock().asItem())) continue;
                if (current == null) current = w;
                Pos t = w.pos();
                goals.add(w.dig() ? Goal.mine(grid, t, p -> true) : Goal.place(t));
                if (goals.size() >= 24) break;
            }
            if (goals.isEmpty()) {
                giveUpOnRest();
                return true;
            }
            nav.head(Goal.any(goals));
        }
        if (nav.arrived(feet)) {
            // In range, but it couldn't be done from here (no support, or no view).
            if (++aiming > 60) {
                unreachable();
                aiming = 0;
            }
            return true;
        }
        return false;
    }

    private void advance() {
        deferred.clear();
        retries = 0;
        current = null;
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

    /** The navigator couldn't get to the current work: set it and its neighbours aside. */
    void unreachable() {
        if (current == null) return;
        Pos at = current.pos();
        for (Work w : work) {
            if (w.pos().distance(at) <= 1.5) deferred.add(w.pos());
        }
        current = null;
    }

    private void giveUpOnRest() {
        if (!missing.isEmpty()) {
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
        unfinished += deferred.size();
        work = List.of();
        advance();
    }

    private List<Work> scan(WorldGrid grid) {
        List<Work> found = new ArrayList<>();
        missing.clear();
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

    private static boolean matches(BlockState have, BlockState want) {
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

    /** Try to place one block from where we stand. True if working on it. */
    private boolean place(WorldGrid grid, Work w) {
        LocalPlayer player = mc.player;
        Item item = w.want().getBlock().asItem();
        BlockPos target = WorldGrid.toBlock(w.pos());
        if (player.getBoundingBox().intersects(new AABB(target))) return false;
        if (!player.onGround() && !player.isInWater()) return false;
        if (w.pos().distance(new Pos(player.getBlockX(), player.getBlockY() + 1, player.getBlockZ())) > 5) return false;
        if (!has(item) && !player.hasInfiniteMaterials()) return false;
        if (ticks() < nextPlace) return true;

        Click click = findClick(grid, w, new ItemStack(item));
        if (click == null) return false;
        if (!player.getMainHandItem().is(item)) {
            if (!Supplies.hold(mc, s -> s.is(item))) {
                if (player.hasInfiniteMaterials()) {
                    int slot = player.getInventory().getSelectedSlot();
                    mc.gameMode.handleCreativeModeItemAdd(new ItemStack(item, 64), 36 + slot);
                    player.getInventory().setItem(slot, new ItemStack(item, 64));
                }
            }
            return true;
        }
        nav.progressed();
        nav.camera.look(click.yaw(), click.pitch());
        if (click.sneak()) nav.press(mc.options.keyShift);
        boolean aimed = Math.abs(net.minecraft.util.Mth.wrapDegrees(click.yaw() - player.getYRot())) < 3
                && Math.abs(click.pitch() - player.getXRot()) < 4 && (!click.sneak() || player.isShiftKeyDown());
        if (!aimed) {
            if (++aiming > 40) {
                deferred.add(w.pos());
                aiming = 0;
            }
            return true;
        }
        aiming = 0;
        // Check once more with the view we really have before committing.
        BlockState result = predict(new ItemStack(item), click.hit(), player.getYRot(), player.getXRot());
        if (result == null || !acceptable(result, grid.state(w.pos()), w.want())) {
            deferred.add(w.pos());
            return true;
        }
        mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, click.hit());
        player.swing(InteractionHand.MAIN_HAND);
        nextPlace = ticks() + 5;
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

    /** Search the faces around the target for a visible click that yields the wanted block. */
    private Click findClick(WorldGrid grid, Work w, ItemStack stack) {
        LocalPlayer player = mc.player;
        Vec3 eye = player.getEyePosition();
        BlockPos target = WorldGrid.toBlock(w.pos());
        BlockState have = grid.state(w.pos());
        List<BlockHitResult> hits = new ArrayList<>();
        if (addsSecondSlab(have, w.want())) {
            Direction face = value(have, "type").equals("bottom") ? Direction.UP : Direction.DOWN;
            hits.add(new BlockHitResult(new Vec3(target.getX() + 0.5, target.getY() + 0.5, target.getZ() + 0.5),
                    face, target, false));
        } else {
            for (Direction side : Direction.values()) {
                BlockPos against = target.relative(side);
                BlockState support = mc.level.getBlockState(against);
                if (support.canBeReplaced() || support.getShape(mc.level, against).isEmpty()) continue;
                Direction face = side.getOpposite();
                // Upper and lower halves of side faces matter for slabs and stairs.
                for (double up : face.getAxis().isHorizontal() ? new double[] {0.25, 0.75} : new double[] {0.5}) {
                    Vec3 point = new Vec3(against.getX() + 0.5 + face.getStepX() * 0.5,
                            against.getY() + (face.getAxis().isHorizontal() ? up : 0.5 + face.getStepY() * 0.5),
                            against.getZ() + 0.5 + face.getStepZ() * 0.5);
                    hits.add(new BlockHitResult(point, face, against, false));
                }
            }
        }
        for (BlockHitResult hit : hits) {
            Vec3 point = hit.getLocation();
            if (eye.distanceTo(point) > player.blockInteractionRange() - 0.3) continue;
            BlockHitResult seen = mc.level.clip(new ClipContext(eye, point.add(
                    -hit.getDirection().getStepX() * 0.02, -hit.getDirection().getStepY() * 0.02,
                    -hit.getDirection().getStepZ() * 0.02), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
            if (seen.getType() == HitResult.Type.BLOCK && !seen.getBlockPos().equals(hit.getBlockPos())) continue;
            float yaw = Navigator.yawTo(point.x - eye.x, point.z - eye.z);
            float pitch = (float) -Math.toDegrees(Math.atan2(point.y - eye.y,
                    Math.hypot(point.x - eye.x, point.z - eye.z)));
            boolean sneak = mc.level.getBlockState(hit.getBlockPos()).hasBlockEntity()
                    || mc.level.getBlockState(hit.getBlockPos()).getBlock() == Blocks.CRAFTING_TABLE;
            // Looking at the face first, then the four compass directions for blocks that turn with us.
            for (float turn : new float[] {yaw, 0, 90, 180, -90}) {
                BlockState result = predict(stack, hit, turn, pitch);
                if (result != null && acceptable(result, have, w.want())) return new Click(hit, turn, pitch, sneak);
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
