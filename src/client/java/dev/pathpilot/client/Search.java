package dev.pathpilot.client;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Route searches run here, off the game thread, as Baritone's do: however long one takes, the game keeps
 * drawing and the player keeps moving.
 */
final class Search {
    // Two, so a long look-ahead search doesn't make the player wait for a short one.
    private static final ExecutorService THREAD = Executors.newFixedThreadPool(2, work -> {
        Thread thread = new Thread(work, "PathPilot search");
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    });

    private Search() {}

    static <T> Future<T> run(Callable<T> work) {
        return THREAD.submit(work);
    }

    /** The answer of a finished search, or null if it failed (the world can change while it reads). */
    static <T> T take(Future<T> done) {
        try {
            return done.get();
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger("pathpilot").warn("Route search failed; trying again", e);
            return null;
        }
    }
}
