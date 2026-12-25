package dev.pathpilot.client;

import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import java.util.function.Predicate;

/** Picks food and building blocks out of the player's inventory. */
final class Supplies {
    /** Harmful, teleporting or too precious to eat automatically. */
    private static final Set<String> NOT_FOOD = Set.of("rotten_flesh", "spider_eye", "poisonous_potato",
            "pufferfish", "chicken", "chorus_fruit", "suspicious_stew", "golden_apple",
            "enchanted_golden_apple");
    /** Cheap, solid blocks that don't fall. */
    private static final Set<String> BUILDING = Set.of("dirt", "cobblestone", "cobbled_deepslate", "stone",
            "deepslate", "netherrack", "andesite", "diorite", "granite", "tuff", "blackstone", "basalt",
            "end_stone", "sandstone", "red_sandstone", "mossy_cobblestone", "grass_block", "terracotta",
            "nether_bricks");

    static boolean food(ItemStack stack) {
        return !stack.isEmpty() && stack.has(DataComponents.FOOD)
                && !NOT_FOOD.contains(BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath());
    }

    /** Items a build needs, which must not be spent on scaffolding. */
    static final Set<String> RESERVED = new java.util.HashSet<>();

    /** Set when the only blocks left to climb with are ones the build also uses. */
    private static boolean useReserved;

    static boolean building(ItemStack stack) {
        if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem)) return false;
        String name = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
        return (useReserved || !RESERVED.contains(name)) && (BUILDING.contains(name) || name.endsWith("_planks"));
    }

    static int countBlocks(LocalPlayer player) {
        useReserved = false;
        int spare = count(player);
        if (spare > 0) return spare;
        useReserved = true;
        return count(player);
    }

    private static int count(LocalPlayer player) {
        int count = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (building(stack)) count += stack.getCount();
        }
        return count;
    }

    private static long lastSwitch;

    /**
     * Brings the item in this inventory slot (0-35) to hand. Changes are limited to a few per second
     * so competing needs can't make the hand flicker; callers check the main hand before using it.
     */
    static void select(Minecraft mc, int slot) {
        long now = mc.level.getGameTime();
        if (now >= lastSwitch && now - lastSwitch < 6) return;
        LocalPlayer player = mc.player;
        if (slot < 9) {
            if (player.getInventory().getSelectedSlot() == slot) return;
            player.getInventory().setSelectedSlot(slot);
        } else {
            // Swap into a hotbar slot that doesn't hold a tool, weapon or food.
            int hotbar = spareHotbarSlot(player);
            player.getInventory().setSelectedSlot(hotbar);
            mc.gameMode.handleInventoryMouseClick(player.inventoryMenu.containerId, slot, hotbar,
                    ClickType.SWAP, player);
        }
        lastSwitch = now;
    }

    private static int spareHotbarSlot(LocalPlayer player) {
        for (int i = 0; i < 9; i++) {
            if (player.getInventory().getItem(i).isEmpty()) return i;
        }
        for (int i = 8; i >= 0; i--) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isDamageableItem() && !food(stack)) return i;
        }
        return 8;
    }

    static boolean has(LocalPlayer player, Predicate<ItemStack> wanted) {
        for (int i = 0; i < 36; i++) {
            if (wanted.test(player.getInventory().getItem(i))) return true;
        }
        return false;
    }

    /** Asks for a matching item in hand. False if the player has none at all. */
    static boolean hold(Minecraft mc, Predicate<ItemStack> wanted) {
        if (wanted.test(mc.player.getMainHandItem())) return true;
        for (int i = 0; i < 36; i++) {
            if (wanted.test(mc.player.getInventory().getItem(i))) {
                select(mc, i);
                return true;
            }
        }
        return false;
    }
}
