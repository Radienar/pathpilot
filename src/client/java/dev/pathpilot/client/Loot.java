package dev.pathpilot.client;

import dev.pathpilot.core.Pos;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;

/** Picks up what was just mined, and throws away mining debris. */
final class Loot {
    /** Only these are ever thrown away, so nothing valuable can be lost. */
    static final Set<String> JUNK = Set.of("gravel", "sand", "red_sand", "flint", "calcite", "clay_ball",
            "mud", "soul_sand", "soul_soil", "rooted_dirt", "coarse_dirt", "podzol", "mycelium", "moss_block",
            "dripstone_block", "pointed_dripstone", "smooth_basalt", "amethyst_block", "sculk",
            "rotten_flesh", "poisonous_potato", "spider_eye", "wheat_seeds");

    private final Minecraft mc = Minecraft.getInstance();
    private final List<Pos> mined = new ArrayList<>();
    private final Map<Integer, Integer> chased = new HashMap<>();

    void reset() {
        mined.clear();
        chased.clear();
    }

    void mined(Pos p) {
        mined.add(p);
        if (mined.size() > 24) mined.remove(0);
    }

    /** The nearest dropped item around something we mined, or null. */
    Pos next(Pos feet) {
        Pos best = null;
        int bestId = 0;
        double bestDistance = 12;
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof ItemEntity item) || JUNK.contains(Crafter.id(item.getItem()))) continue;
            if (chased.getOrDefault(e.getId(), 0) > 100 || !room(item.getItem())) continue;
            BlockPos at = e.blockPosition();
            Pos p = new Pos(at.getX(), at.getY(), at.getZ());
            if (mined.stream().noneMatch(m -> m.distance(p) <= 5)) continue;
            double d = p.distance(feet);
            if (d < bestDistance) {
                best = p;
                bestId = e.getId();
                bestDistance = d;
            }
        }
        if (best != null) chased.merge(bestId, 1, Integer::sum);
        return best;
    }

    private boolean room(ItemStack incoming) {
        for (int i = 0; i < 36; i++) {
            ItemStack stack = mc.player.getInventory().getItem(i);
            if (stack.isEmpty() || (ItemStack.isSameItemSameComponents(stack, incoming)
                    && stack.getCount() < stack.getMaxStackSize())) {
                return true;
            }
        }
        return false;
    }

    /** Remember where junk is lying so that routes go round it. */
    void markJunk() {
        WorldGrid.JUNK.clear();
        for (Entity e : mc.level.entitiesForRendering()) {
            if (e instanceof ItemEntity item && JUNK.contains(Crafter.id(item.getItem()))) {
                BlockPos at = e.blockPosition();
                WorldGrid.JUNK.add(new Pos(at.getX(), at.getY(), at.getZ()));
            }
        }
    }

    int freeSlots() {
        int free = 0;
        for (int i = 0; i < 36; i++) {
            if (mc.player.getInventory().getItem(i).isEmpty()) free++;
        }
        return free;
    }

    /** Inventory slot holding junk, or -1. */
    int junkSlot() {
        for (int i = 0; i < 36; i++) {
            ItemStack stack = mc.player.getInventory().getItem(i);
            if (!stack.isEmpty() && JUNK.contains(Crafter.id(stack))) return i;
        }
        return -1;
    }

    void throwAway(int slot) {
        int menuSlot = slot < 9 ? slot + 36 : slot;
        mc.gameMode.handleInventoryMouseClick(mc.player.inventoryMenu.containerId, menuSlot, 1,
                ClickType.THROW, mc.player);
    }
}
