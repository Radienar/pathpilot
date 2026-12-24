package dev.pathpilot.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;

/** Turns the view smoothly, a little every frame, instead of snapping once per tick. */
final class Camera {
    private static final double EASE = 10, MAX_SPEED = 320; // per second, degrees per second

    private float yaw, pitch;
    private boolean active;
    private double ease = EASE;
    private final java.util.Random random = new java.util.Random();
    private long last = System.nanoTime();

    void look(float yaw, float pitch) {
        // Each new movement of the view has its own speed.
        if (Math.abs(Mth.wrapDegrees(yaw - this.yaw)) > 15) ease = EASE * (0.7 + random.nextDouble() * 0.6);
        this.yaw = yaw;
        this.pitch = pitch;
        active = true;
    }

    void rest() { active = false; }

    /** True once the view is within this many degrees of where it is heading, sideways. */
    boolean facing(float degrees) {
        LocalPlayer player = Minecraft.getInstance().player;
        return Math.abs(Mth.wrapDegrees(yaw - player.getYRot())) <= degrees;
    }

    void frame() {
        long now = System.nanoTime();
        double seconds = Math.min(0.05, (now - last) / 1e9);
        last = now;
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (!active || player == null || mc.screen != null) return;
        double blend = 1 - Math.exp(-ease * seconds), limit = MAX_SPEED * seconds;
        double drift = now / 1e9;
        double turn = Mth.wrapDegrees(yaw + (float) (Math.sin(drift * 1.7) * 0.6) - player.getYRot()) * blend;
        double tilt = (pitch + Math.sin(drift * 2.3) * 0.4 - player.getXRot()) * blend;
        player.setYRot(player.getYRot() + (float) Math.max(-limit, Math.min(limit, turn)));
        player.setXRot(Mth.clamp(player.getXRot() + (float) Math.max(-limit, Math.min(limit, tilt)), -90, 90));
    }
}
