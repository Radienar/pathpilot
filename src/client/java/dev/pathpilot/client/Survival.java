package dev.pathpilot.client;

import dev.pathpilot.core.Danger;
import dev.pathpilot.core.Goal;
import dev.pathpilot.core.Grid.Cell;
import dev.pathpilot.core.Pathfinder;
import dev.pathpilot.core.Pos;
import dev.pathpilot.core.Tactics;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.ArrowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/** Reacts to danger: gets out of hazards, fights or runs from mobs, then hands control back. */
final class Survival {
    private final Minecraft mc = Minecraft.getInstance();
    private final Navigator nav;
    private float lastHealth;
    private int alarm, ticks;
    private List<Pos> route = List.of();
    private int step;
    private Pos refuge, water;
    private boolean soughtWater;
    private LivingEntity current;
    private Pos choke;
    private int waited;
    private List<Danger> zones = List.of();

    void avoid(List<Danger> areas) { zones = areas; }

    Survival(Navigator nav) { this.nav = nav; }

    void reset() {
        alarm = 0;
        route = List.of();
        refuge = water = null;
        soughtWater = false;
        current = null;
        choke = null;
        waited = 0;
        if (mc.player != null) lastHealth = mc.player.getHealth();
    }

    /** Returns true while survival is in control this tick. */
    boolean tick(WorldGrid grid, Pos feet) {
        LocalPlayer player = mc.player;
        ticks++;
        boolean hurt = player.getHealth() < lastHealth;
        lastHealth = player.getHealth();
        boolean touching = player.isInLava() || grid.hazard(feet) || grid.hazard(feet.down());
        boolean drowning = player.isUnderWater() && player.getAirSupply() < 160;
        if (hurt) alarm = 60;
        else if (alarm > 0) alarm--;

        if (player.isInWall()) {
            Vec3 eye = player.getEyePosition();
            Pos head = new Pos((int) Math.floor(eye.x), (int) Math.floor(eye.y), (int) Math.floor(eye.z));
            if (grid.safeToMine(head)) {
                nav.dig(grid, head);
                return true;
            }
        }
        if (drowning && !touching) return breathe(grid, feet);
        // Lava or fire, or hurt while beside a cactus or the like: get out, calmly.
        if (touching || (alarm > 40 && nearHazard(grid, feet))) return escape(grid, feet);
        refuge = null;
        // Only damage that came from a creature counts as being attacked.
        var source = player.getLastDamageSource();
        boolean attacked = alarm > 0 && source != null && source.getEntity() != null;
        current = threat(attacked);
        if (current != null) {
            boolean hitUs = attacked && source.getEntity() == current;
            Tactics.Action action = decide(current, hitUs);
            if (action != Tactics.Action.IGNORE) return confront(grid, feet, current, action);
            current = null;
        }
        choke = null;
        if (player.isOnFire()) return douse(grid, feet);
        soughtWater = false;
        water = null;
        route = List.of();
        return false;
    }

    /** The creature most worth reacting to, or null. */
    private LivingEntity threat(boolean attacked) {
        LivingEntity best = null;
        double bestDistance = Double.MAX_VALUE;
        var source = mc.player.getLastDamageSource();
        Entity attacker = attacked && source != null ? source.getEntity() : null;
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof LivingEntity living) || e == mc.player || !living.isAlive()) continue;
            String type = kind(e);
            if (e != attacker && (!(e instanceof Enemy) || Tactics.neutral(type))) continue;
            double d = mc.player.distanceTo(e);
            // Once engaged, don't forget a creature the moment it steps just out of range.
            double notice = e == attacker ? 20 : Tactics.noticeRange(type) + (e == current ? 5 : 0);
            // A creeper is always the most urgent thing nearby.
            double urgency = type.equals("creeper") ? d - 6 : d;
            if (d <= notice && urgency < bestDistance && mc.player.hasLineOfSight(e)) {
                best = living;
                bestDistance = urgency;
            }
        }
        return best;
    }

    private static String kind(Entity e) {
        return BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath();
    }

    /** Distance from our eyes to the nearest point of a creature's body, which is what reach is measured to. */
    private double reachTo(LivingEntity mob) {
        return Math.sqrt(mob.getBoundingBox().distanceToSqr(mc.player.getEyePosition()));
    }

    private int crowd() {
        int near = 0;
        for (Entity e : mc.level.entitiesForRendering()) {
            if (e instanceof Enemy && e.isAlive() && mc.player.distanceTo(e) < 5 && !Tactics.neutral(kind(e))) near++;
        }
        return near;
    }

    private Tactics.Action decide(LivingEntity mob, boolean attacked) {
        LocalPlayer player = mc.player;
        boolean swelling = mob instanceof Creeper creeper && (creeper.getSwellDir() > 0 || creeper.isIgnited());
        boolean aiming = mob.isUsingItem() || (mob instanceof Mob m && m.isAggressive() && Tactics.shooter(kind(mob)));
        boolean bow = Supplies.has(player, stack -> stack.is(Items.BOW))
                && Supplies.has(player, stack -> stack.getItem() instanceof ArrowItem);
        return Tactics.decide(new Tactics.Situation(kind(mob), player.distanceTo(mob), player.getHealth(),
                player.getArmorValue(), Supplies.has(player, Survival::weapon), bow,
                player.getOffhandItem().is(Items.SHIELD), crowd(), swelling, aiming, attacked));
    }

    private boolean confront(WorldGrid grid, Pos feet, LivingEntity mob, Tactics.Action action) {
        LocalPlayer player = mc.player;
        Pos there = new Pos(mob.blockPosition().getX(), mob.blockPosition().getY(), mob.blockPosition().getZ());
        // Emergencies are what golden apples are saved for.
        if (player.getHealth() <= 7 && player.distanceTo(mob) > 5
                && Supplies.hold(mc, stack -> stack.is(Items.GOLDEN_APPLE))) {
            if (player.getMainHandItem().is(Items.GOLDEN_APPLE)) nav.press(mc.options.keyUse);
            return true;
        }
        switch (action) {
            case RETREAT -> {
                return retreat(grid, feet, mob, there);
            }
            case CHOKE -> {
                if (choke == null) choke = narrowSpot(grid, feet);
                if (choke != null && !feet.equals(choke) && follow(grid, feet, Goal.block(choke))) return true;
                // With no narrow spot about, keep backing away and hitting so they can't surround us.
                return strike(grid, feet, mob, there, choke == null);
            }
            case BRACE -> {
                face(mob);
                nav.press(mc.options.keyUse);
                return true;
            }
            case SHOOT -> {
                return shoot(mob);
            }
            case BLOCK -> {
                arm();
                face(mob);
                nav.press(mc.options.keyUse);
                if (ahead(grid, feet, mob, 1)) nav.press(mc.options.keyUp);
                return true;
            }
            default -> {
                return strike(grid, feet, mob, there, action == Tactics.Action.HIT_AND_BACK);
            }
        }
    }

    /** Run, shield up if something is shooting; with nowhere to run, stand and fight. */
    private boolean retreat(WorldGrid grid, Pos feet, LivingEntity mob, Pos there) {
        if (follow(grid, feet, Goal.flee(List.of(there), kind(mob).equals("warden") ? 40 : 18))) return true;
        face(mob);
        if (mc.player.getOffhandItem().is(Items.SHIELD)) {
            nav.press(mc.options.keyUse);
            return true;
        }
        return arm() && strike(grid, feet, mob, there, false);
    }

    private void face(LivingEntity mob) {
        nav.lookAt(mob.position().add(0, mob.getBbHeight() * 0.6, 0));
    }

    /** Whether a step toward (1) or away from (-1) the creature lands somewhere safe. */
    private boolean ahead(WorldGrid grid, Pos feet, LivingEntity mob, int way) {
        double dx = mob.getX() - mc.player.getX(), dz = mob.getZ() - mc.player.getZ();
        double length = Math.max(0.01, Math.hypot(dx, dz));
        Pos next = new Pos((int) Math.floor(mc.player.getX() + way * dx / length * 0.8), feet.y(),
                (int) Math.floor(mc.player.getZ() + way * dz / length * 0.8));
        if (next.equals(feet)) return true;
        return grid.cell(next) != Cell.SOLID && grid.cell(next.up()) != Cell.SOLID
                && grid.cell(next) != Cell.BLOCKED && Goal.safeBelow(grid, next);
    }

    /**
     * Hand-to-hand: wait for the attack to recharge, jump so the hit lands falling, and between hits
     * either hold the edge of reach or, against things that must not touch us, step back.
     */
    private boolean strike(WorldGrid grid, Pos feet, LivingEntity mob, Pos there, boolean giveGround) {
        LocalPlayer player = mc.player;
        if (!arm()) return retreat(grid, feet, mob, there);
        double reach = player.entityInteractionRange(), distance = reachTo(mob);
        if (distance > reach + 0.5) return follow(grid, feet, Goal.near(there, 2)) || retreat(grid, feet, mob, there);
        face(mob);
        float charge = player.getAttackStrengthScale(0.5F);
        if (charge < 0.9F) {
            if ((giveGround || distance < 1.6) && ahead(grid, feet, mob, -1)) nav.press(mc.options.keyDown);
            if (player.getOffhandItem().is(Items.SHIELD) && charge < 0.6F) nav.press(mc.options.keyUse);
        } else {
            if (distance > reach - 0.4 && ahead(grid, feet, mob, 1)) nav.press(mc.options.keyUp);
            boolean headroom = grid.cell(feet.add(0, 2, 0)) == Cell.OPEN;
            if (player.onGround() && headroom && !giveGround && distance <= reach) {
                nav.press(mc.options.keyJump);
                waited++;
            }
            boolean falling = !player.onGround() && player.getDeltaMovement().y < 0;
            if (distance <= reach - 0.1 && nav.camera.facing(30) && player.hasLineOfSight(mob)
                    && (falling || giveGround || !headroom || ++waited > 16)) {
                mc.gameMode.attack(player, mob);
                player.swing(InteractionHand.MAIN_HAND);
                waited = 0;
            }
        }
        return true;
    }

    /** Draw fully, aim above the target to allow for the arrow dropping, and let go. */
    private boolean shoot(LivingEntity mob) {
        LocalPlayer player = mc.player;
        if (!Supplies.hold(mc, stack -> stack.is(Items.BOW)) || !player.getMainHandItem().is(Items.BOW)) return true;
        double d = player.distanceTo(mob);
        // A fully drawn arrow flies 3 blocks a tick and falls by 0.05 each tick.
        nav.lookAt(mob.position().add(0, mob.getBbHeight() * 0.6 + d * d / 360, 0));
        if (player.getTicksUsingItem() < 22 || !nav.camera.facing(4)) nav.press(mc.options.keyUse);
        return true;
    }

    /** A nearby cell walled on three sides, so that creatures can only come from one direction. */
    private Pos narrowSpot(WorldGrid grid, Pos feet) {
        Pos best = null;
        double bestDistance = 9;
        for (int x = -6; x <= 6; x++) {
            for (int y = -2; y <= 2; y++) {
                for (int z = -6; z <= 6; z++) {
                    Pos p = feet.add(x, y, z);
                    if (!safe(grid, p)) continue;
                    int walls = 0;
                    for (int[] side : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                        if (grid.cell(p.add(side[0], 1, side[1])) == Cell.SOLID) walls++;
                    }
                    if (walls >= 3 && p.distance(feet) < bestDistance) {
                        best = p;
                        bestDistance = p.distance(feet);
                    }
                }
            }
        }
        return best;
    }

    private static final List<String> TIERS = List.of("wooden", "golden", "stone", "copper", "iron", "diamond",
            "netherite");

    /** Takes the best sword or axe in hand. False if there is none. */
    private boolean arm() {
        ItemStack best = null;
        int bestRank = -1;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = mc.player.getInventory().getItem(i);
            if (!weapon(stack)) continue;
            String name = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
            // Better material first; a sword over an axe of the same, as it recharges faster.
            int rank = TIERS.indexOf(name.substring(0, name.indexOf('_'))) * 2 + (name.endsWith("_sword") ? 1 : 0);
            if (rank > bestRank) {
                best = stack;
                bestRank = rank;
            }
        }
        if (best == null) return false;
        ItemStack chosen = best;
        return Supplies.hold(mc, stack -> ItemStack.isSameItemSameComponents(stack, chosen));
    }

    private static boolean weapon(ItemStack stack) {
        String name = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
        return name.endsWith("_sword") || name.endsWith("_axe");
    }

    private boolean follow(WorldGrid grid, Pos feet, Goal goal) {
        if (route.isEmpty() || step >= route.size() || ticks % 10 == 0) {
            route = new Pathfinder(grid, false, 0, false).threats(hostiles()).avoiding(zones).find(feet, goal, 6000, 15).path();
            step = 1;
        }
        if (step < route.size() && feet.equals(route.get(step))) step++;
        if (step >= route.size()) return false;
        steer(route.get(step), feet);
        return true;
    }

    /** Out of breath: swim straight up, or along to the nearest spot with air above. */
    private boolean breathe(WorldGrid grid, Pos feet) {
        nav.press(mc.options.keyJump);
        boolean roofed = false;
        Pos p = feet.up();
        for (int i = 0; i < 6 && grid.cell(p) == Cell.WATER; i++) p = p.up();
        roofed = grid.cell(p) == Cell.SOLID;
        if (roofed) {
            Goal air = new Goal() {
                public boolean reached(Pos at) { return grid.cell(at.up()) == Cell.OPEN; }
                public double estimate(Pos at) { return 0; }
            };
            follow(grid, feet, air);
        }
        return true;
    }

    /** Hostile creatures close by, for routes to keep clear of. */
    List<Pos> hostiles() {
        List<Pos> found = new ArrayList<>();
        for (Entity e : mc.level.entitiesForRendering()) {
            if (e instanceof Enemy && e.isAlive() && mc.player.distanceTo(e) < 24) {
                String type = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath();
                if (type.equals("enderman") || type.equals("zombified_piglin") || type.equals("piglin")) continue;
                found.add(new Pos(e.blockPosition().getX(), e.blockPosition().getY(), e.blockPosition().getZ()));
            }
        }
        return found;
    }

    /** Still burning but clear of the fire: walk to water if there is some, otherwise carry on. */
    private boolean douse(WorldGrid grid, Pos feet) {
        if (!soughtWater) {
            soughtWater = true;
            water = nearest(grid, feet, true);
            route = List.of();
        }
        return water != null && !mc.player.isInWater() && follow(grid, feet, Goal.block(water));
    }

    /** Pick one safe spot and stick with it until there, so the player doesn't dart about. */
    private boolean escape(WorldGrid grid, Pos feet) {
        if (refuge == null || feet.equals(refuge) || !safe(grid, refuge)) refuge = nearest(grid, feet, false);
        if (refuge != null) steer(refuge, feet);
        if (mc.player.isInLava() || mc.player.isUnderWater()) nav.press(mc.options.keyJump);
        return true;
    }

    private boolean safe(WorldGrid grid, Pos p) {
        return grid.cell(p) == Cell.OPEN && grid.cell(p.up()) == Cell.OPEN && grid.cell(p.down()) == Cell.SOLID
                && !nearHazard(grid, p);
    }

    private Pos nearest(WorldGrid grid, Pos feet, boolean wantWater) {
        Pos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int x = -8; x <= 8; x++) {
            for (int y = -3; y <= 8; y++) {
                for (int z = -8; z <= 8; z++) {
                    Pos p = feet.add(x, y, z);
                    boolean good = wantWater ? grid.cell(p) == Cell.WATER && grid.cell(p.up()) == Cell.OPEN
                            : safe(grid, p);
                    if (good && p.distance(feet) < bestDistance) {
                        best = p;
                        bestDistance = p.distance(feet);
                    }
                }
            }
        }
        return best;
    }

    private void steer(Pos to, Pos feet) {
        LocalPlayer player = mc.player;
        Options keys = mc.options;
        double dx = to.x() + 0.5 - player.getX(), dz = to.z() + 0.5 - player.getZ();
        nav.camera.look(Navigator.yawTo(dx, dz), 10);
        if (nav.camera.facing(60)) {
            nav.press(keys.keyUp);
            nav.press(keys.keySprint);
        }
        if (to.y() > feet.y() || player.isUnderWater() || player.horizontalCollision) nav.press(keys.keyJump);
    }

    private static boolean nearHazard(WorldGrid grid, Pos p) {
        for (int x = -1; x <= 1; x++) {
            for (int y = -1; y <= 1; y++) {
                for (int z = -1; z <= 1; z++) {
                    if (grid.hazard(p.add(x, y, z))) return true;
                }
            }
        }
        return false;
    }
}
