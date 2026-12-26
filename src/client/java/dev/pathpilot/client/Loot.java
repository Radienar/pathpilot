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

    private record Mined(Pos pos, int tick) {}

    private final Minecraft mc = Minecraft.getInstance();
    private final List<Mined> mined = new ArrayList<>();
    private final Map<Integer, Integer> chased = new HashMap<>();
    private int now, chasing;

    void reset() {
        mined.clear();
        chased.clear();
        now = 0;
    }

    void tick() {
        now++;
        mined.removeIf(m -> now - m.tick > 1200);
    }

    void mined(Pos p) {
        mined.add(new Mined(p, now));
        if (mined.size() > 48) mined.remove(0);
    }

    /** Stop trying for the item last returned: there is no way to it. */
    void giveUp() {
        chased.put(chasing, Integer.MAX_VALUE / 2);
    }

    /**
     * The next dropped item to fetch from where we recently mined, or null. Wanted items (what the
     * player is mining for) always come before anything else.
     */
    Pos next(Pos feet, Set<String> wanted, boolean wantedOnly) {
        Pos best = null;
        int bestId = 0;
        double bestScore = Double.MAX_VALUE;
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof ItemEntity item)) continue;
            String name = Crafter.id(item.getItem());
            boolean target = wanted.contains(name);
            if (!target && (wantedOnly || JUNK.contains(name))) continue;
            if (chased.getOrDefault(e.getId(), 0) > 300 || !room(item.getItem())) continue;
            // Wait for it to land, so we aren't chasing something in mid-air.
            if (!item.onGround() && !item.isInWater()) continue;
            BlockPos at = e.blockPosition();
            Pos p = new Pos(at.getX(), at.getY(), at.getZ());
            if (mined.stream().noneMatch(m -> fellFrom(m.pos, p))) continue;
            double d = p.distance(feet);
            if (d > (target ? 24 : 12)) continue;
            double score = target ? d : d + 1000;
            if (score < bestScore) {
                best = p;
                bestId = e.getId();
                bestScore = score;
            }
        }
        if (best != null) {
            chasing = bestId;
            chased.merge(bestId, 1, Integer::sum);
        }
        return best;
    }

    /** Drops scatter a little sideways and can fall a long way down. */
    private static boolean fellFrom(Pos block, Pos item) {
        int dy = item.y() - block.y();
        return dy >= -16 && dy <= 3 && Math.hypot(item.x() - block.x(), item.z() - block.z()) <= 5;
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

    /**
     * Something that can go when room is needed: junk first, then building blocks beyond two stacks.
     * Tools, food, ores and anything else of value are never thrown out.
     */
    int surplusSlot() {
        if (junkSlot() >= 0) return junkSlot();
        int blocks = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = mc.player.getInventory().getItem(i);
            if (Supplies.building(stack) && (blocks += stack.getCount()) > 128) return i;
        }
        return -1;
    }

    void throwAway(int slot) {
        int menuSlot = slot < 9 ? slot + 36 : slot;
        mc.gameMode.handleInventoryMouseClick(mc.player.inventoryMenu.containerId, menuSlot, 1,
                ClickType.THROW, mc.player);
    }
}
