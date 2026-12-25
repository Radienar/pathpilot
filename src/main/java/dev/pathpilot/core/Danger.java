package dev.pathpilot.core;

/** A place to stay out of, such as around a monster spawner. */
public record Danger(Pos centre, double radius) {
    public boolean contains(Pos p) {
        return centre.distance(p) < radius;
    }

    /** True for a step that goes further into the zone. Steps leading out are always allowed. */
    public boolean entering(Pos from, Pos to) {
        double after = centre.distance(to);
        return after < radius && after < centre.distance(from);
    }
}
