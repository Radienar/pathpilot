package dev.pathpilot.client;

import dev.pathpilot.core.Grid.Cell;
import dev.pathpilot.core.Pos;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** The housekeeping a player does without thinking: wearing armour, holding a shield, lighting up. */
final class Kit {
    private final Minecraft mc = Minecraft.getInstance();
    private final Navigator nav;
    private int ticks, placing, nextTorch;
    private Pos spot;

    Kit(Navigator nav) { this.nav = nav; }

    void reset() {
        ticks = placing = nextTorch = 0;
        spot = null;
    }

    /** What is missing before setting out, for the player to fix if they like. */
    List<String> missing() {
        LocalPlayer player = mc.player;
        List<String> missing = new ArrayList<>();
        if (!Supplies.has(player, s -> name(s).endsWith("_sword") || name(s).endsWith("_axe"))) missing.add("a weapon");
        if (!Supplies.has(player, Supplies::food)) missing.add("food");
        if (!player.getOffhandItem().is(Items.SHIELD) && !Supplies.has(player, s -> s.is(Items.SHIELD))) {
            missing.add("a shield");
        }
        if (!Supplies.has(player, s -> s.is(Items.TORCH))) missing.add("torches");
        if (Supplies.countBlocks(player) < 16) missing.add("spare building blocks");
        return missing;
    }

    private static String name(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
    }

    /** Puts on armour into empty slots and moves a shield to the off hand. */
    void equip() {
        if (++ticks % 20 != 0 || mc.screen != null) return;
        LocalPlayer player = mc.player;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (stack.isEmpty()) continue;
            String name = name(stack);
            EquipmentSlot slot = name.endsWith("_helmet") ? EquipmentSlot.HEAD
                    : name.endsWith("_chestplate") ? EquipmentSlot.CHEST
                    : name.endsWith("_leggings") ? EquipmentSlot.LEGS
                    : name.endsWith("_boots") ? EquipmentSlot.FEET : null;
            boolean armour = slot != null && player.getItemBySlot(slot).isEmpty();
            boolean shield = stack.is(Items.SHIELD) && player.getOffhandItem().isEmpty();
            if (!armour && !shield) continue;
            int menuSlot = i < 9 ? i + 36 : i;
            mc.gameMode.handleInventoryMouseClick(player.inventoryMenu.containerId, menuSlot, shield ? 40 : 0,
                    shield ? ClickType.SWAP : ClickType.QUICK_MOVE, player);
            return;
        }
    }

    /**
     * Monsters only appear in the dark, so leave torches where it is pitch black underground.
     * True while doing so.
     */
    boolean light(WorldGrid grid, Pos feet) {
        LocalPlayer player = mc.player;
        if (spot == null) {
            if (ticks < nextTorch || !player.onGround() || player.isInWater()) return false;
            BlockPos here = WorldGrid.toBlock(feet);
            if (mc.level.getBrightness(LightLayer.BLOCK, here) > 0
                    || mc.level.getBrightness(LightLayer.SKY, here) > 0
                    || !Supplies.has(player, s -> s.is(Items.TORCH))) {
                return false;
            }
            for (int[] side : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                Pos p = feet.add(side[0], 0, side[1]);
                if (grid.cell(p) == Cell.OPEN && grid.cell(p.down()) == Cell.SOLID && grid.state(p).isAir()) {
                    spot = p;
                    placing = 0;
                    break;
                }
            }
            if (spot == null) return false;
        }
        if (++placing > 30 || !grid.state(spot).isAir() || !Supplies.hold(mc, s -> s.is(Items.TORCH))) {
            spot = null;
            nextTorch = ticks + 40;
            return false;
        }
        BlockPos floor = WorldGrid.toBlock(spot.down());
        nav.lookAt(Vec3.atCenterOf(floor).add(0, 0.5, 0));
        if (player.getMainHandItem().is(Items.TORCH) && mc.hitResult instanceof BlockHitResult hit
                && hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(floor)
                && hit.getDirection() == Direction.UP) {
            mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
            player.swing(InteractionHand.MAIN_HAND);
            spot = null;
            nextTorch = ticks + 40;
        }
        return true;
    }
}
