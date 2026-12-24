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

    /** Extra cost of breaking a SOLID cell, or infinity if it must not be broken. */
    double breakCost(Pos p);
}
