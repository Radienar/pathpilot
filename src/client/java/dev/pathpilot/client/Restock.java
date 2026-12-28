package dev.pathpilot.client;

import dev.pathpilot.core.Goal;
import dev.pathpilot.core.Pos;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Walks to the chests the player marked and takes what the build is short of, plus food and a pickaxe
 * if there are none left. It only ever takes; nothing is put in, bought or thrown away.
 */
final class Restock {
    private static final int FOOD = 16;

    private final Minecraft mc = Minecraft.getInstance();
    private final Navigator nav;
    private final List<Pos> queue = new ArrayList<>();
    private final Map<Item, Integer> want = new HashMap<>();
    private Runnable nothing;
    private boolean busy, opened, headed;
    private int wait, stalled, gained, food;
    private boolean pickaxe;

    Restock(Navigator nav) { this.nav = nav; }

    boolean busy() { return busy; }

    boolean usingScreen() { return opened; }

    void start(Map<Item, Integer> needed, Runnable ifNothing) {
        cancel();
        want.clear();
        want.putAll(needed);
        nothing = ifNothing;
        Pos from = new Pos(mc.player.getBlockX(), mc.player.getBlockY(), mc.player.getBlockZ());
        queue.addAll(nav.supplyChests);
        queue.sort(Comparator.comparingDouble(p -> p.distance(from)));
        LocalPlayer player = mc.player;
        food = Supplies.has(player, Supplies::food) ? 0 : FOOD;
        pickaxe = !Supplies.has(player, s -> isPickaxe(s));
        gained = 0;
        busy = true;
        nav.head(null);
    }

    void cancel() {
        if (opened && mc.player != null) mc.player.closeContainer();
        busy = opened = headed = false;
        queue.clear();
        wait = stalled = 0;
    }

    /** No way to the chest being walked to. */
    void unreachable() {
        nav.tell("Can't get to the supply chest at " + describe(queue.isEmpty() ? null : queue.get(0)) + ".");
        next();
    }

    private static String describe(Pos p) {
        return p == null ? "?" : p.x() + " " + p.y() + " " + p.z();
    }

    private static boolean isPickaxe(ItemStack s) {
        return !s.isEmpty() && BuiltInRegistries.ITEM.getKey(s.getItem()).getPath().endsWith("_pickaxe");
    }

    private void next() {
        if (opened) mc.player.closeContainer();
        opened = headed = false;
        wait = stalled = 0;
        nav.head(null);
        if (!queue.isEmpty()) queue.remove(0);
    }

    /** Returns true while working at the chest; false to let the navigator walk. */
    boolean tick(WorldGrid grid, Pos feet) {
        if (queue.isEmpty() || (want.isEmpty() && food <= 0 && !pickaxe)) {
            boolean got = gained > 0;
            cancel();
            nav.head(null);
            if (!got) nothing.run();
            return true;
        }
        Pos chest = queue.get(0);
        BlockPos block = WorldGrid.toBlock(chest);
        LocalPlayer player = mc.player;
        if (!opened) {
            boolean loaded = mc.level.getChunkSource().hasChunk(chest.x() >> 4, chest.z() >> 4);
            if (loaded && !(mc.level.getBlockEntity(block) instanceof Container)) {
                nav.tell("There is no chest at " + describe(chest) + " any more.");
                next();
                return true;
            }
            if (!loaded || nav.blocking(chest) != null) {
                wait = 0;
                if (headed && nav.arrived(feet) && ++stalled > 60) {
                    unreachable();
                    return true;
                }
                if (!headed || nav.needsGoal()) {
                    nav.head(loaded ? Goal.mine(grid, chest, p -> true) : Goal.near(chest, 3));
                    headed = true;
                }
                return false;
            }
            nav.head(null);
            nav.lookAt(Vec3.atCenterOf(block));
            if (++wait < 8) return true;
            mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(block).add(0, 0.5, 0), Direction.UP, block, false));
            opened = true;
            wait = 0;
            return true;
        }
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == player.inventoryMenu) {
            if (++wait > 60) {
                nav.tell("Couldn't open the chest at " + describe(chest) + ".");
                opened = false;
                next();
            }
            return true;
        }
        // The contents arrive a moment after the window, and a click every few ticks is plenty.
        if (++wait < 6 || wait % 3 != 0) return true;
        int stored = menu.slots.size() - 36;
        for (int s = 0; s < stored; s++) {
            ItemStack stack = menu.getSlot(s).getItem();
            if (stack.isEmpty() || !roomFor(menu, stored, stack)) continue;
            int count = stack.getCount();
            if (want.containsKey(stack.getItem())) {
                want.computeIfPresent(stack.getItem(), (item, n) -> n > count ? n - count : null);
            } else if (food > 0 && Supplies.food(stack)) {
                food -= count;
            } else if (pickaxe && isPickaxe(stack)) {
                pickaxe = false;
            } else {
                continue;
            }
            gained += count;
            mc.gameMode.handleInventoryMouseClick(menu.containerId, s, 0, ClickType.QUICK_MOVE, player);
            return true;
        }
        next();
        return true;
    }

    /** Keeps two slots free for what digging turns up. */
    private static boolean roomFor(AbstractContainerMenu menu, int stored, ItemStack incoming) {
        int empty = 0;
        for (int i = stored; i < menu.slots.size(); i++) {
            ItemStack stack = menu.getSlot(i).getItem();
            if (stack.isEmpty()) empty++;
            else if (ItemStack.isSameItemSameComponents(stack, incoming)
                    && stack.getCount() < stack.getMaxStackSize()) return true;
        }
        return empty > 2;
    }
}
