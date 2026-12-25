package dev.pathpilot.core;

/** What the pathfinder needs to know about the world. */
public interface Grid {
    enum Cell {
        OPEN,    // can be walked through
        SOLID,   // can be stood on, maybe broken
        WATER,   // can be swum through
        BLOCKED, // never enter, break or stand on (lava, fire, fences, unloaded chunks)
    }

    Cell cell(Pos p);

    /** Height of the top of a SOLID cell, from 0 to 1. Slabs are 0.5. */
    default double surface(Pos p) { return 1; }

    /** False for blocks that stop the player jumping, such as honey. */
    default boolean canJumpFrom(Pos p) { return true; }

    /** False where placing a block has already failed. */
    default boolean canPlace(Pos p) { return true; }

    /** True for places best not walked through, such as where junk was thrown. */
    default boolean avoid(Pos p) { return false; }

    /** True for blocks that hurt: lava, fire, cactus and the like. */
    default boolean hazard(Pos p) { return false; }

    /** Cost of taking back a block we placed ourselves, to climb down off it; infinity for anything else. */
    default double ownCost(Pos p) { return Double.POSITIVE_INFINITY; }

    /** Extra cost of breaking a SOLID cell, or infinity if it must not be broken. */
    double breakCost(Pos p);
}
