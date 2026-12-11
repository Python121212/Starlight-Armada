package com.starlightarmada.physics;

import com.starlightarmada.StarlightArmada;
import net.minecraft.world.level.Level;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Per-level registry of {@link RapierWorld}s plus the tick hook that advances
 * each simulation once per game tick.
 *
 * <p>Ordering: the world steps at level-tick START, so every physics body
 * reads back the freshly simulated pose during its own entity tick.</p>
 */
@Mod.EventBusSubscriber(modid = StarlightArmada.MOD_ID)
public final class PhysicsWorlds {

    private static final Map<Level, RapierWorld> WORLDS = new WeakHashMap<>();
    private static int pruneCountdown;

    private PhysicsWorlds() {
    }

    /** The level's physics world, created on first use. */
    public static synchronized RapierWorld get(Level level) {
        return WORLDS.computeIfAbsent(level, l -> new RapierWorld());
    }

    /** The level's physics world, or null when no body has ever needed one. */
    public static synchronized RapierWorld getExisting(Level level) {
        return WORLDS.get(level);
    }

    @SubscribeEvent
    public static synchronized void onLevelTick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.START || event.level.isClientSide()) {
            return;
        }
        RapierWorld world = WORLDS.get(event.level);
        if (world == null) {
            return;
        }
        world.stepOnce(event.level.getGameTime());
        if (--pruneCountdown <= 0) {
            pruneCountdown = 200;
            world.pruneTerrain(24.0D);
        }
    }

    @SubscribeEvent
    public static synchronized void onLevelUnload(LevelEvent.Unload event) {
        RapierWorld world = WORLDS.remove(event.getLevel());
        if (world != null) {
            world.destroy();
        }
    }
}
