package dev.pathpilot.core;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** What is known about each ore: the height it is most common at, and what it drops. */
public final class Ores {
    private Ores() {}

    /**
     * Java 1.21 peaks. Diamond and redstone peak at -59, but lava pools sit below about -55,
     * so tunnels are run a little higher.
     */
    private static final Map<String, Integer> BEST_Y = Map.ofEntries(
            Map.entry("coal_ore", 96), Map.entry("iron_ore", 16), Map.entry("copper_ore", 48),
            Map.entry("gold_ore", -16), Map.entry("lapis_ore", 0), Map.entry("redstone_ore", -54),
            Map.entry("diamond_ore", -54), Map.entry("emerald_ore", 128), Map.entry("ancient_debris", 15),
            Map.entry("nether_gold_ore", 16), Map.entry("nether_quartz_ore", 16));

    private static final Map<String, String> DROPS = Map.ofEntries(
            Map.entry("coal_ore", "coal"), Map.entry("iron_ore", "raw_iron"), Map.entry("copper_ore", "raw_copper"),
            Map.entry("gold_ore", "raw_gold"), Map.entry("lapis_ore", "lapis_lazuli"),
            Map.entry("redstone_ore", "redstone"), Map.entry("diamond_ore", "diamond"),
            Map.entry("emerald_ore", "emerald"), Map.entry("nether_gold_ore", "gold_nugget"),
            Map.entry("nether_quartz_ore", "quartz"), Map.entry("stone", "cobblestone"),
            Map.entry("deepslate", "cobbled_deepslate"), Map.entry("glowstone", "glowstone_dust"),
            Map.entry("gravel", "flint"), Map.entry("clay", "clay_ball"));

    /** "minecraft:deepslate_iron_ore" becomes "iron_ore". */
    private static String plain(String block) {
        String name = block.substring(block.indexOf(':') + 1);
        return name.endsWith("_ore") && name.startsWith("deepslate_") ? name.substring(10) : name;
    }

    /** The best height to search at, or null where height makes no difference worth acting on. */
    public static Integer bestY(String block) {
        return BEST_Y.get(plain(block));
    }

    /** Item names that count as what the player asked for when mining this block. */
    public static Set<String> drops(String block) {
        String name = plain(block);
        Set<String> items = new HashSet<>();
        items.add(name);
        if (name.endsWith("_ore")) items.add("deepslate_" + name);
        if (DROPS.containsKey(name)) items.add(DROPS.get(name));
        return items;
    }
}
