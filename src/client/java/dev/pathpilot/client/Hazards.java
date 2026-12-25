package dev.pathpilot.client;

import dev.pathpilot.core.Danger;
import dev.pathpilot.core.Pos;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.SculkShriekerBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SculkShriekerBlockEntity;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity;

/**
 * Finds the things that make a structure dangerous: monster spawners (dungeons, mineshafts, fortresses,
 * strongholds, bastions, mansions), trial spawners (trial chambers) and shriekers that call the warden.
 */
final class Hazards {
    /** Spawners wake within 16 blocks; the margin covers the space their mobs appear in. */
    private static final double SPAWNER = 18, TRIAL = 18, SHRIEKER = 10;
    private static final int CHUNKS = 6;

    private Hazards() {}

    static List<Danger> scan() {
        Minecraft mc = Minecraft.getInstance();
        List<Danger> found = new ArrayList<>();
        int px = mc.player.blockPosition().getX() >> 4, pz = mc.player.blockPosition().getZ() >> 4;
        for (int cx = px - CHUNKS; cx <= px + CHUNKS; cx++) {
            for (int cz = pz - CHUNKS; cz <= pz + CHUNKS; cz++) {
                if (!mc.level.getChunkSource().hasChunk(cx, cz)) continue;
                for (BlockEntity entity : mc.level.getChunk(cx, cz).getBlockEntities().values()) {
                    double radius = entity instanceof SpawnerBlockEntity ? SPAWNER
                            : entity instanceof TrialSpawnerBlockEntity ? TRIAL
                            : entity instanceof SculkShriekerBlockEntity
                                    && entity.getBlockState().getValue(SculkShriekerBlock.CAN_SUMMON) ? SHRIEKER : 0;
                    if (radius == 0) continue;
                    BlockPos at = entity.getBlockPos();
                    found.add(new Danger(new Pos(at.getX(), at.getY(), at.getZ()), radius));
                }
            }
        }
        return found;
    }
}
