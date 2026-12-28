package dev.pathpilot.client;

import dev.pathpilot.core.Pos;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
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

    /** What digging throws up along the way. Never fetched unless the player targeted it. */
    private static final Set<String> DEBRIS = Set.of("cobblestone", "cobbled_deepslate", "stone", "deepslate",
            "dirt", "grass_block", "andesite", "diorite", "granite", "tuff", "netherrack", "gravel", "flint",
            "sand", "red_sand", "sandstone", "blackstone", "basalt", "end_stone", "calcite", "pointed_dripstone",
            "dripstone_block", "clay_ball", "moss_block");

    private record Mined(Pos pos, int tick) {}

    private final Minecraft mc = Minecraft.getInstance();
    private final List<Mined> mined = new ArrayList<>();
    private final Map<Integer, Integer> chased = new HashMap<>();
    /** Items seen to appear where we had just broken a block, whatever they are called. */
    private final Set<Integer> ours = new HashSet<>();
    /** Items that couldn't be reached: how often, and when to try again. */
    private final Map<Integer, Integer> failures = new HashMap<>(), retryAt = new HashMap<>();
    private int now, chasing;

    void reset() {
        mined.clear();
        chased.clear();
        ours.clear();
        failures.clear();
        retryAt.clear();
        now = 0;
    }

    /** @param wanted the item names the player is mining for */
    void tick(Set<String> wanted) {
        now++;
        mined.removeIf(m -> now - m.tick > 1200);
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof ItemEntity item) || ours.contains(e.getId())) continue;
            Pos p = at(item);
            // Young enough to have come out of the block, and still beside it.
            if (mined.stream().anyMatch(m -> now - m.tick <= 20 && item.tickCount <= now - m.tick + 5
                    && Math.abs(p.x() - m.pos.x()) <= 2 && Math.abs(p.z() - m.pos.z()) <= 2
                    && p.y() - m.pos.y() >= -4 && p.y() - m.pos.y() <= 2)) {
                String name = Crafter.id(item.getItem());
                if (wanted.contains(name) || !DEBRIS.contains(name)) ours.add(e.getId());
            }
        }
    }

    private static Pos at(Entity e) {
        BlockPos at = e.blockPosition();
        return new Pos(at.getX(), at.getY(), at.getZ());
    }

    private static boolean airborne(ItemEntity item) {
        // Three seconds is plenty to land; after that, treat it as lying where it is.
        return !item.onGround() && !item.isInWater() && item.tickCount < 60;
    }

    /** True while something we just broke loose is still in the air: wait to see where it lands. */
    boolean falling() {
        for (Entity e : mc.level.entitiesForRendering()) {
            if (e instanceof ItemEntity item && ours.contains(e.getId()) && airborne(item)) return true;
        }
        return false;
    }

    /** True while something we broke loose is still lying about. */
    boolean waiting() {
        for (Entity e : mc.level.entitiesForRendering()) {
            if (e instanceof ItemEntity && ours.contains(e.getId())) return true;
        }
        return false;
    }

    void mined(Pos p) {
        mined.add(new Mined(p, now));
        if (mined.size() > 48) mined.remove(0);
    }

    /** Stop trying for the item last returned: there is no way to it. */
    void giveUp() {
        // The way may open up as we dig, so try twice more later.
        int times = failures.merge(chasing, 1, Integer::sum);
        retryAt.put(chasing, times >= 3 ? Integer.MAX_VALUE : now + 100);
        chased.remove(chasing);
    }

    /**
     * The next dropped item to fetch from where we recently mined, or null. Only what the player is
     * mining for, and what was seen coming out of those blocks: nothing else is worth a step.
     */
    Pos next(Pos feet, Set<String> wanted) {
        Pos best = null;
        int bestId = 0;
        double bestDistance = 24;
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof ItemEntity item)) continue;
            if (!ours.contains(e.getId()) && !wanted.contains(Crafter.id(item.getItem()))) continue;
            if (retryAt.getOrDefault(e.getId(), 0) > now || !room(item.getItem())) continue;
            // Wait for it to land, so we aren't chasing something in mid-air.
            if (airborne(item)) continue;
            Pos p = at(item);
            if (!ours.contains(e.getId()) && mined.stream().noneMatch(m -> fellFrom(m.pos, p))) continue;
            double d = p.distance(feet);
            if (d <= bestDistance) {
                best = p;
                bestId = e.getId();
                bestDistance = d;
            }
        }
        if (best != null) {
            chasing = bestId;
            if (chased.merge(bestId, 1, Integer::sum) > 300) giveUp();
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
     * Something that can go when room is needed: junk first, then building blocks beyond one stack.
     * Tools, food, ores and anything else of value are never thrown out.
     */
    int surplusSlot() {
        if (junkSlot() >= 0) return junkSlot();
        int blocks = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = mc.player.getInventory().getItem(i);
            if (Supplies.building(stack) && (blocks += stack.getCount()) > 64) return i;
        }
        return -1;
    }

    void throwAway(int slot) {
        int menuSlot = slot < 9 ? slot + 36 : slot;
        mc.gameMode.handleInventoryMouseClick(mc.player.inventoryMenu.containerId, menuSlot, 1,
                ClickType.THROW, mc.player);
    }
}
