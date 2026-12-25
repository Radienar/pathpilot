package dev.pathpilot.core;

import java.util.Set;

/** How an experienced player deals with each hostile creature, given what they are carrying. */
public final class Tactics {
    private Tactics() {}

    public enum Action {
        IGNORE,     // not worth reacting to yet
        MELEE,      // close in and hit on cooldown, with jumping hits
        HIT_AND_BACK, // one hit for knockback, then step away until the next
        BLOCK,      // shield raised while closing on a shooter
        SHOOT,      // bow from a distance
        CHOKE,      // outnumbered: back into a narrow spot so they come one at a time
        BRACE,      // a creeper about to blow: face it behind a raised shield
        RETREAT     // get away and break line of sight
    }

    /** aiming means it is drawing a bow or has otherwise wound up an attack; swelling is for creepers. */
    public record Situation(String mob, double distance, float health, int armor, boolean weapon, boolean bow,
                            boolean shield, int crowd, boolean swelling, boolean aiming, boolean attackedUs) {}

    /** Never worth fighting on the way to some ore. */
    private static final Set<String> FLEE = Set.of("warden", "wither", "ender_dragon", "ghast", "elder_guardian",
            "guardian", "shulker", "evoker", "ravager");
    /** Hit hard enough that only a well-equipped, healthy player should stand up to them. */
    private static final Set<String> BRUTES = Set.of("vindicator", "piglin_brute", "hoglin", "zoglin",
            "wither_skeleton", "creaking");
    private static final Set<String> SHOOTERS = Set.of("skeleton", "stray", "bogged", "parched", "pillager",
            "blaze");
    /** Leave these alone unless they start it. */
    private static final Set<String> NEUTRAL = Set.of("enderman", "zombified_piglin", "piglin");

    public static boolean neutral(String mob) {
        return NEUTRAL.contains(mob);
    }

    public static boolean shooter(String mob) {
        return SHOOTERS.contains(mob) || mob.equals("witch");
    }

    /** How close an unprovoked creature may come before it is dealt with. */
    public static double noticeRange(String mob) {
        if (mob.equals("warden")) return 24;
        if (shooter(mob)) return 16;
        return mob.equals("creeper") ? 9 : 6;
    }

    public static Action decide(Situation s) {
        if (NEUTRAL.contains(s.mob) && !s.attackedUs) return Action.IGNORE;
        if (!s.attackedUs && s.distance > noticeRange(s.mob)) return Action.IGNORE;
        // Too close to outrun the blast, and a shield stops it completely.
        if (s.mob.equals("creeper") && s.swelling && s.shield && s.distance < 4.5) return Action.BRACE;
        if (FLEE.contains(s.mob) || s.health <= 8) return Action.RETREAT;
        if (BRUTES.contains(s.mob) && (s.health < 14 || s.armor < 10)) return Action.RETREAT;

        if (s.mob.equals("creeper")) {
            if (s.swelling) return Action.RETREAT;
            if (s.bow && s.distance >= 6) return Action.SHOOT;
            return s.weapon && s.crowd < 3 ? Action.HIT_AND_BACK : Action.RETREAT;
        }
        if (s.mob.equals("blaze") && !s.shield && !s.bow) return Action.RETREAT;
        if (shooter(s.mob)) {
            if (s.bow && s.distance >= 8) return Action.SHOOT;
            if (!s.weapon) return Action.RETREAT;
            // A raised shield stops arrows completely; lower it to strike once in reach.
            if (s.shield && s.aiming && s.distance > 2.5 && !s.mob.equals("witch")) return Action.BLOCK;
            return s.health > 12 || s.distance < 6 || s.shield ? Action.MELEE : Action.RETREAT;
        }
        if (!s.weapon) return Action.RETREAT;
        if (s.crowd >= 3) return Action.CHOKE;
        // Poison, and splitting bodies, are best kept at arm's length.
        if (s.mob.equals("cave_spider") || s.mob.equals("slime") || s.mob.equals("magma_cube")) {
            return Action.HIT_AND_BACK;
        }
        return Action.MELEE;
    }
}
