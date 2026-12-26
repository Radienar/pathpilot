package dev.pathpilot.client;

import dev.pathpilot.core.Pos;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.world.level.block.Block;

/** Keeps a long unattended mining session going through deaths, kicks and lost window focus. */
final class Afk {
    /** Seconds before the first attempt to rejoin; doubles each time, up to five minutes. */
    static int firstRetrySeconds = 15;
    private static final int MAX_RETRIES = 30, MAX_DEATHS = 3;

    private final Minecraft mc = Minecraft.getInstance();
    private final Navigator nav;
    boolean enabled;
    /** What to go back to mining; null once the player or a real problem stops us. */
    Block job;
    private ServerData server;
    private Pos died;
    private String diedIn;
    private int countdown, retries, deaths, deathClock, settle;
    private Boolean pauseWasOn;

    Afk(Navigator nav) {
        this.nav = nav;
    }

    void forget() {
        job = null;
        died = null;
        retries = countdown = settle = 0;
    }

    void died(Pos at) {
        died = at;
        diedIn = mc.level.dimension().toString();
        if (++deaths > MAX_DEATHS) {
            forget();
            nav.say("Died " + deaths + " times; staying stopped.");
        }
    }

    void tick() {
        keepRunningUnfocused(enabled && job != null);
        if (!enabled || job == null) return;
        if (++deathClock > 72000) deathClock = deaths = 0; // the death limit is per hour
        if (mc.level == null) {
            rejoin();
            return;
        }
        server = mc.getCurrentServer(); // null in single player: nothing to rejoin
        if (mc.player == null) return;
        if (mc.player.getHealth() <= 0 || mc.screen instanceof DeathScreen) {
            if (++settle > 40) {
                mc.player.respawn();
                mc.setScreen(null);
                settle = 0;
            }
            return;
        }
        if (nav.running()) {
            settle = retries = 0;
            return;
        }
        // Back in the world with a job unfinished: give the chunks a moment, then carry on.
        if (mc.screen != null || ++settle < 60) return;
        settle = 0;
        Pos back = died;
        died = null;
        nav.say("Resuming.");
        boolean near = back != null && mc.level.dimension().toString().equals(diedIn)
                && back.distance(new Pos(mc.player.getBlockX(), mc.player.getBlockY(), mc.player.getBlockZ())) < 300;
        nav.resume(job, near ? back : null);
    }

    private void rejoin() {
        // Back at a menu means the player left on purpose.
        if (mc.screen instanceof TitleScreen || mc.screen instanceof JoinMultiplayerScreen
                || mc.screen instanceof SelectWorldScreen) {
            forget();
            return;
        }
        if (server == null || !(mc.screen instanceof DisconnectedScreen)) {
            countdown = 0;
            return;
        }
        if (retries >= MAX_RETRIES) return;
        if (countdown == 0) countdown = Math.min(300, firstRetrySeconds << Math.min(retries, 5)) * 20;
        if (--countdown > 0) return;
        retries++;
        ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString(server.ip), server,
                false, null);
    }

    /** Otherwise single player pauses the moment you switch to another window. */
    private void keepRunningUnfocused(boolean wanted) {
        if (wanted && pauseWasOn == null) {
            pauseWasOn = mc.options.pauseOnLostFocus;
            mc.options.pauseOnLostFocus = false;
        } else if (!wanted && pauseWasOn != null) {
            mc.options.pauseOnLostFocus = pauseWasOn;
            pauseWasOn = null;
        }
    }
}
