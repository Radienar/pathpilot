package dev.pathpilot.client;

import dev.pathpilot.core.Goal;
import dev.pathpilot.core.Pos;
import java.util.Comparator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Errands that interrupt mining: unloading into a chest at home, taking back a crafting table we put down,
 * and collecting our things after a death. Each tick returns true if it needs no walking right now.
 */
final class Chores {
    enum Job { NONE, DEPOSIT, TABLE, RECOVER }

    private final Minecraft mc = Minecraft.getInstance();
    private final Navigator nav;
    private Job job = Job.NONE;
    private Pos target, chest;
    private int age, wait, slot;
    private boolean opened;
    /** How many times we have unloaded this run. */
    int deposits;

    Chores(Navigator nav) {
        this.nav = nav;
    }

    Job job() { return job; }

    /** True while we have a chest open, so its screen doesn't count as the player taking over. */
    boolean usingScreen() { return opened; }

    void reset() {
        if (opened && mc.player != null) mc.player.closeContainer();
        job = Job.NONE;
        opened = false;
        target = chest = null;
    }

    private void start(Job next, Pos at) {
        reset();
        job = next;
        target = at;
        age = wait = slot = 0;
        nav.errand(null);
    }

    void deposit(Pos home) { start(Job.DEPOSIT, home); }

    void takeTable(Pos table) { start(Job.TABLE, table); }

    void recover(Pos died) { start(Job.RECOVER, died); }

    private void finish() {
        reset();
        nav.errand(null);
    }

    boolean tick(WorldGrid grid, Pos feet) {
        age++;
        return switch (job) {
            case NONE -> false;
            case TABLE -> table(grid, feet);
            case RECOVER -> recovering(feet);
            case DEPOSIT -> depositing(grid, feet);
        };
    }

    private boolean table(WorldGrid grid, Pos feet) {
        if (age > 400) {
            finish();
            return true;
        }
        if (grid.state(target).getBlock() == Blocks.CRAFTING_TABLE) {
            if (nav.blocking(target) == null) {
                nav.dig(grid, target);
                return true;
            }
            nav.errand(Goal.mine(grid, target, p -> true));
            return false;
        }
        // Broken: now pick it up.
        ItemEntity item = itemNear(target, 5, "crafting_table");
        if (item != null && age % 20 == 0 && mc.player.getInventory().getFreeSlot() < 0) nav.makeRoom(1);
        if (item == null) {
            // Counted from the break: chopping the table out can itself take several seconds.
            if (++wait > 40) finish();
            return true;
        }
        return collect(item, feet);
    }

    private boolean recovering(Pos feet) {
        if (age > 2400) {
            finish();
            return true;
        }
        ItemEntity item = itemNear(target, 12, null);
        if (item != null) return collect(item, feet);
        if (feet.distance(target) > 4) {
            nav.errand(Goal.near(target, 3));
            return false;
        }
        if (++wait > 40) finish();
        return true;
    }

    private boolean collect(ItemEntity item, Pos feet) {
        BlockPos at = item.blockPosition();
        Pos p = new Pos(at.getX(), at.getY(), at.getZ());
        Goal goal = Goal.pickup(p);
        if (goal.reached(feet)) {
            nav.nudge(p);
            return true;
        }
        nav.errand(goal, p);
        return false;
    }

    private ItemEntity itemNear(Pos centre, double radius, String name) {
        Vec3 middle = Vec3.atCenterOf(WorldGrid.toBlock(centre));
        ItemEntity best = null;
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof ItemEntity item) || item.position().distanceTo(middle) > radius) continue;
            if (name != null && !Crafter.id(item.getItem()).equals(name)) continue;
            if (best == null || mc.player.distanceToSqr(item) < mc.player.distanceToSqr(best)) best = item;
        }
        return best;
    }

    private Pos findChest(Pos home) {
        return BlockPos.betweenClosedStream(WorldGrid.toBlock(home).offset(-5, -2, -5),
                        WorldGrid.toBlock(home).offset(5, 3, 5))
                .filter(p -> mc.level.getBlockEntity(p) instanceof ChestBlockEntity
                        || mc.level.getBlockEntity(p) instanceof BarrelBlockEntity)
                .map(p -> new Pos(p.getX(), p.getY(), p.getZ()))
                .min(Comparator.comparingDouble(p -> p.distance(home))).orElse(null);
    }

    private boolean depositing(WorldGrid grid, Pos feet) {
        if (chest == null) {
            if (feet.distance(target) > 8) {
                nav.errand(Goal.near(target, 3));
                return false;
            }
            chest = findChest(target);
            if (chest == null) {
                nav.stop("No chest or barrel within 5 blocks of home.");
                return true;
            }
            age = 0;
        }
        LocalPlayer player = mc.player;
        if (!opened) {
            if (nav.blocking(chest) != null) {
                nav.errand(Goal.mine(grid, chest, p -> true));
                return false;
            }
            nav.errand(null);
            nav.lookAt(Vec3.atCenterOf(WorldGrid.toBlock(chest)));
            if (++wait < 8) return true;
            BlockPos block = WorldGrid.toBlock(chest);
            mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(block).add(0, 0.5, 0), Direction.UP, block, false));
            opened = true;
            wait = slot = 0;
            return true;
        }
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == player.inventoryMenu) {
            if (++wait > 60) nav.stop("Couldn't open the chest at home.");
            return true;
        }
        if (age % 3 != 0) return true;
        int stored = menu.slots.size() - 36;
        // First everything we don't need goes in, then what we are short of comes out.
        while (slot < menu.slots.size()) {
            int s = slot++;
            ItemStack stack = menu.getSlot(s).getItem();
            if (stack.isEmpty()) continue;
            boolean move = s < stored ? nav.needs(stack) : !keep(menu, stored, s);
            if (move) {
                mc.gameMode.handleInventoryMouseClick(menu.containerId, s, 0, ClickType.QUICK_MOVE, player);
                return true;
            }
        }
        if (slot < menu.slots.size() + 12) {
            // Second pass over the chest only, now that there is room: a few stacks at most.
            slot++;
            for (int s = 0; s < stored; s++) {
                if (!menu.getSlot(s).getItem().isEmpty() && nav.needs(menu.getSlot(s).getItem())) {
                    mc.gameMode.handleInventoryMouseClick(menu.containerId, s, 0, ClickType.QUICK_MOVE, player);
                    return true;
                }
            }
        }
        player.closeContainer();
        opened = false;
        deposits++;
        finish();
        nav.resumeAfterDeposit();
        return true;
    }

    /** Whether the stack in this player slot of an open chest stays with us. */
    private boolean keep(AbstractContainerMenu menu, int stored, int s) {
        ItemStack stack = menu.getSlot(s).getItem();
        String name = Crafter.id(stack);
        if (stack.isDamageableItem() || Supplies.food(stack) || name.endsWith("_apple")
                || name.equals("torch") || name.equals("crafting_table") || name.equals("totem_of_undying")
                || name.equals("arrow") || name.endsWith("bucket")) {
            return true;
        }
        // A working stock of building blocks and of what a pickaxe is made from: earlier slots count first.
        int before = 0;
        boolean building = Supplies.building(stack);
        for (int i = stored; i < s; i++) {
            ItemStack other = menu.getSlot(i).getItem();
            if (building ? Supplies.building(other) : Crafter.id(other).equals(name)) before += other.getCount();
        }
        if (building) return before < 128;
        if (name.equals("diamond") || name.equals("iron_ingot")) return stack.getCount() <= 8 && before < 3;
        if (name.equals("stick") || name.endsWith("_log") || name.endsWith("_planks")) return before < 16;
        return false;
    }
}
