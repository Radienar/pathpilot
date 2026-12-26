package dev.pathpilot.client;

import dev.pathpilot.core.Grid.Cell;
import dev.pathpilot.core.Pos;
import java.util.ArrayDeque;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Crafts a replacement pickaxe by clicking through the real crafting grids, one click at a time. */
final class Crafter {
    enum State { IDLE, WORKING, DONE, FAILED }

    private interface Step {
        /** True when finished; false to try again shortly. */
        boolean run();
    }

    private final Minecraft mc = Minecraft.getInstance();
    private final ArrayDeque<Step> steps = new ArrayDeque<>();
    private int wait, tries;
    private BlockPos table;
    private Pos placed;

    /** A table we put down for the last craft, to be taken back. */
    Pos takePlaced() {
        Pos p = placed;
        placed = null;
        return p;
    }

    boolean busy() { return !steps.isEmpty(); }

    void cancel() {
        if (busy() && mc.player != null) {
            mc.player.closeContainer();
        }
        steps.clear();
    }

    static String id(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
    }

    private static Predicate<ItemStack> named(String name) {
        return s -> !s.isEmpty() && id(s).equals(name);
    }

    private static final Predicate<ItemStack> PLANKS = s -> !s.isEmpty() && id(s).endsWith("_planks");
    private static final Predicate<ItemStack> LOG = s -> !s.isEmpty()
            && (id(s).endsWith("_log") || id(s).endsWith("_stem") && !id(s).contains("mushroom")
                    && !id(s).contains("melon") && !id(s).contains("pumpkin"));

    private static Predicate<ItemStack> material(String tier) {
        return switch (tier) {
            case "wooden" -> PLANKS;
            case "stone" -> s -> !s.isEmpty() && (id(s).equals("cobblestone")
                    || id(s).equals("cobbled_deepslate") || id(s).equals("blackstone"));
            case "copper" -> named("copper_ingot");
            case "iron" -> named("iron_ingot");
            case "golden" -> named("gold_ingot");
            default -> named("diamond");
        };
    }

    private int count(Predicate<ItemStack> wanted) {
        int total = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = mc.player.getInventory().getItem(i);
            if (wanted.test(stack)) total += stack.getCount();
        }
        return total;
    }

    /** Whether the materials for this pickaxe, sticks and a table are all to hand. */
    boolean canMake(String pickaxe) {
        String tier = pickaxe.substring(0, pickaxe.indexOf('_'));
        int planks = (count(named("stick")) < 2 ? 2 : 0) + (count(named("crafting_table")) == 0 ? 4 : 0)
                + (tier.equals("wooden") ? 3 : 0);
        return count(LOG) >= Math.max(0, (planks - count(PLANKS) + 3) / 4)
                && (tier.equals("wooden") || count(material(tier)) >= 3);
    }

    /** Plans the crafting of a pickaxe like the given one. False if materials are missing. */
    boolean start(String pickaxe, WorldGrid grid, Pos feet) {
        steps.clear();
        String tier = pickaxe.substring(0, pickaxe.indexOf('_'));
        if (tier.equals("netherite")) tier = "diamond"; // netherite can't be crafted from scratch
        Predicate<ItemStack> head = material(tier);

        table = findTable(grid, feet);
        boolean needTable = table == null && count(named("crafting_table")) == 0;
        boolean needSticks = count(named("stick")) < 2;
        int planks = (needSticks ? 2 : 0) + (needTable ? 4 : 0) + (tier.equals("wooden") ? 3 : 0);
        int logs = Math.max(0, (planks - count(PLANKS) + 3) / 4);
        if (count(LOG) < logs) return false;
        if (!tier.equals("wooden") && count(head) < 3) return false;

        for (int i = 0; i < logs; i++) craft(new Predicate[] {LOG}, new int[] {1});
        if (needSticks) craft(new Predicate[] {PLANKS, PLANKS}, new int[] {1, 3});
        if (needTable) craft(new Predicate[] {PLANKS, PLANKS, PLANKS, PLANKS}, new int[] {1, 2, 3, 4});
        if (table == null) steps.add(this::placeTable);
        steps.add(this::openTable);
        Predicate<ItemStack> stick = named("stick");
        craft(new Predicate[] {head, head, head, stick, stick}, new int[] {1, 2, 3, 5, 8});
        steps.add(() -> {
            mc.player.closeContainer();
            return true;
        });
        return true;
    }

    /** Fill the listed grid slots from the inventory, then shift-click the result out. */
    private void craft(Predicate<ItemStack>[] parts, int[] slots) {
        for (int i = 0; i < parts.length; i++) {
            Predicate<ItemStack> part = parts[i];
            int gridSlot = slots[i];
            int[] source = {-1};
            steps.add(() -> {
                AbstractContainerMenu menu = mc.player.containerMenu;
                int first = menu instanceof CraftingMenu ? 10 : 9;
                for (int s = first; s < first + 36; s++) {
                    if (part.test(menu.getSlot(s).getItem())) {
                        source[0] = s;
                        click(s, 0, ClickType.PICKUP);
                        return true;
                    }
                }
                return false;
            });
            steps.add(() -> click(gridSlot, 1, ClickType.PICKUP)); // place one
            steps.add(() -> click(source[0], 0, ClickType.PICKUP)); // put the rest back
        }
        steps.add(() -> mc.player.containerMenu.getSlot(0).hasItem() && click(0, 0, ClickType.QUICK_MOVE));
    }

    private boolean click(int slot, int button, ClickType type) {
        mc.gameMode.handleInventoryMouseClick(mc.player.containerMenu.containerId, slot, button, type, mc.player);
        return true;
    }

    private BlockPos findTable(WorldGrid grid, Pos feet) {
        for (int x = -3; x <= 3; x++) {
            for (int y = -2; y <= 2; y++) {
                for (int z = -3; z <= 3; z++) {
                    Pos p = feet.add(x, y, z);
                    if (grid.state(p).getBlock() == Blocks.CRAFTING_TABLE) return WorldGrid.toBlock(p);
                }
            }
        }
        return null;
    }

    private boolean placeTable() {
        LocalPlayer player = mc.player;
        if (!Supplies.hold(mc, named("crafting_table"))) return false;
        if (!named("crafting_table").test(player.getMainHandItem())) return false;
        WorldGrid grid = new WorldGrid(mc.level);
        BlockPos me = player.blockPosition();
        for (int[] d : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {-1, -1}, {1, -1}, {-1, 1}}) {
            Pos spot = new Pos(me.getX() + d[0], me.getY(), me.getZ() + d[1]);
            if (grid.cell(spot) != Cell.OPEN || grid.cell(spot.down()) != Cell.SOLID) continue;
            BlockPos below = WorldGrid.toBlock(spot.down());
            mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(
                    Vec3.atCenterOf(below).add(0, 0.5, 0), Direction.UP, below, false));
            table = WorldGrid.toBlock(spot);
            WorldGrid.PLACED.add(spot);
            placed = spot;
            return true;
        }
        return false;
    }

    private boolean openTable() {
        if (mc.player.containerMenu instanceof CraftingMenu) return true;
        if (table == null) return false;
        Vec3 point = Vec3.atCenterOf(table).add(0, 0.5, 0);
        mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND,
                new BlockHitResult(point, Direction.UP, table, false));
        return false;
    }

    State tick() {
        if (steps.isEmpty()) return State.IDLE;
        if (wait > 0) {
            wait--;
            return State.WORKING;
        }
        wait = 3 + (int) (Math.random() * 3);
        if (steps.peek().run()) {
            steps.poll();
            tries = 0;
        } else if (++tries > 12) {
            cancel();
            return State.FAILED;
        }
        return steps.isEmpty() ? State.DONE : State.WORKING;
    }
}
