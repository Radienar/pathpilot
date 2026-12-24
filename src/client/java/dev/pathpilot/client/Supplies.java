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
            "end_stone", "sandstone");

    static boolean food(ItemStack stack) {
        return !stack.isEmpty() && stack.has(DataComponents.FOOD)
                && !NOT_FOOD.contains(BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath());
    }

    static boolean building(ItemStack stack) {
        if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem)) return false;
        String name = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
        return BUILDING.contains(name) || name.endsWith("_planks");
    }

    static int countBlocks(LocalPlayer player) {
        int count = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (building(stack)) count += stack.getCount();
        }
        return count;
    }

    /** Puts a matching item in hand, moving it into the hotbar if needed. False if there is none. */
    static boolean hold(Minecraft mc, Predicate<ItemStack> wanted) {
        LocalPlayer player = mc.player;
        if (wanted.test(player.getMainHandItem())) return true;
        for (int i = 0; i < 9; i++) {
            if (wanted.test(player.getInventory().getItem(i))) {
                player.getInventory().setSelectedSlot(i);
                return true;
            }
        }
        for (int i = 9; i < 36; i++) {
            if (wanted.test(player.getInventory().getItem(i))) {
                int hotbar = player.getInventory().getSelectedSlot();
                mc.gameMode.handleInventoryMouseClick(player.inventoryMenu.containerId, i, hotbar,
                        ClickType.SWAP, player);
                return true;
            }
        }
        return false;
    }
}
