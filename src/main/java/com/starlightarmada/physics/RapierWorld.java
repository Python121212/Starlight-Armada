package com.starlightarmada.physics;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * High-level wrapper around one Rapier physics world.
 *
 * <p>Public units are Minecraft tick units: velocities in blocks/tick and
 * radians/tick, impulses in mass·blocks/tick. The wrapper converts to the
 * engine's seconds-based units at the boundary (dt = 1/20 s per step), so
 * all existing gameplay tuning carries over unchanged.</p>
 *
 * <p>Terrain is represented as cached static box colliders, one per solid
 * block near a physics body, with per-block friction/restitution.</p>
 */
public final class RapierWorld {

    /** Ticks per second — the tick/seconds unit conversion factor. */
    public static final double TPS = 20.0D;

    private long handle;
    private long lastStepGameTime = Long.MIN_VALUE;

    /** Terrain statics: packed block pos -> collider id. */
    private final Map<Long, Long> terrain = new HashMap<>();

    /** Live body ids (for terrain pruning). */
    private final List<Long> bodyIds = new ArrayList<>();

    public RapierWorld() {
        RapierNative.load();
        handle = RapierNative.nativeCreateWorld();
        // Gravity 0.045 blocks/tick^2 = 18 blocks/s^2; one step per game tick.
        RapierNative.nativeSetGravity(handle, 0.0D, -18.0D, 0.0D);
        RapierNative.nativeConfigure(handle, 1.0D / TPS, 4);
    }

    public long handle() {
        return handle;
    }

    public void destroy() {
        if (handle != 0) {
            RapierNative.nativeDestroyWorld(handle);
            handle = 0;
        }
        terrain.clear();
        bodyIds.clear();
    }

    // ------------------------------------------------------------------
    // Stepping
    // ------------------------------------------------------------------

    /**
     * Advances the world by one game tick, at most once per game time.
     *
     * @return true when this call actually stepped the simulation
     */
    public boolean stepOnce(long gameTime) {
        if (handle == 0 || lastStepGameTime == gameTime) {
            return false;
        }
        lastStepGameTime = gameTime;
        RapierNative.nativeStep(handle);
        return true;
    }

    // ------------------------------------------------------------------
    // Bodies (tick-unit API; pose position is plain blocks)
    // ------------------------------------------------------------------

    /**
     * Creates a dynamic body with the given mass properties.
     *
     * @param pose7    {@code [x, y, z, qx, qy, qz, qw]}
     * @param linvel3  blocks/tick
     * @param angvel3  radians/tick
     * @param com3     body-frame center of mass (blocks)
     * @param inertia9 row-major body-frame inertia tensor (blocks²·mass)
     */
    public long addBody(double[] pose7, double[] linvel3, double[] angvel3,
                        double mass, double[] com3, double[] inertia9,
                        double linDampPerTick, double angDampPerTick) {
        long id = RapierNative.nativeAddBody(handle,
                pose7,
                toSeconds(linvel3),
                toSeconds(angvel3),
                mass, com3, inertia9,
                dampingFactor(linDampPerTick),
                dampingFactor(angDampPerTick),
                true);
        if (id != 0) {
            bodyIds.add(id);
        }
        return id;
    }

    public void removeBody(long id) {
        RapierNative.nativeRemoveBody(handle, id);
        bodyIds.remove(id);
    }

    public void setPose(long id, double[] pose7, boolean wake) {
        RapierNative.nativeSetPose(handle, id, pose7, wake);
    }

    public void getPose(long id, double[] out7) {
        RapierNative.nativeGetPose(handle, id, out7);
    }

    /** Velocities in tick units (blocks/tick, radians/tick). */
    public void setVel(long id, double[] lin3, double[] ang3, boolean wake) {
        RapierNative.nativeSetVel(handle, id, toSeconds(lin3), toSeconds(ang3), wake);
    }

    /** Velocities in tick units (blocks/tick, radians/tick). */
    public void getVel(long id, double[] outLin3, double[] outAng3) {
        RapierNative.nativeGetVel(handle, id, outLin3, outAng3);
        for (int i = 0; i < 3; i++) {
            outLin3[i] /= TPS;
            outAng3[i] /= TPS;
        }
    }

    /** Impulse in mass·blocks/tick. */
    public void applyImpulse(long id, double[] impulse3) {
        RapierNative.nativeApplyImpulse(handle, id, toSeconds(impulse3), true);
    }

    /** Point impulse in mass·blocks/tick at a world-space point. */
    public void applyImpulseAtPoint(long id, double[] impulse3, double[] point3) {
        RapierNative.nativeApplyImpulseAtPoint(handle, id, toSeconds(impulse3), point3, true);
    }

    /** Angular impulse in mass·blocks²/tick. */
    public void applyTorqueImpulse(long id, double[] torque3) {
        RapierNative.nativeApplyTorqueImpulse(handle, id, toSeconds(torque3), true);
    }

    public void wake(long id) {
        RapierNative.nativeWake(handle, id);
    }

    public boolean isSleeping(long id) {
        return RapierNative.nativeIsSleeping(handle, id);
    }

    public void setDampingPerTick(long id, double linPerTick, double angPerTick) {
        RapierNative.nativeSetDamping(handle, id, dampingFactor(linPerTick), dampingFactor(angPerTick));
    }

    public void setMassProps(long id, double mass, double[] com3, double[] inertia9, boolean wake) {
        RapierNative.nativeSetMassProps(handle, id, mass, com3, inertia9, wake);
    }

    // ------------------------------------------------------------------
    // Colliders
    // ------------------------------------------------------------------

    /** Adds a massless box to a body; offset is body-relative (blocks). */
    public long addBodyBox(long bodyId, double[] half3, double[] offset3, double friction, double restitution) {
        return RapierNative.nativeAddBox(handle, bodyId, half3, offset3, friction, restitution);
    }

    /**
     * Ensures a static terrain box exists for one solid block (axis-aligned),
     * creating it on first sight and reusing the cached collider afterwards.
     */
    public void ensureTerrainBox(int x, int y, int z, double[] half3, double[] center3,
                                 double friction, double restitution) {
        long key = pack(x, y, z);
        if (terrain.containsKey(key)) {
            return;
        }
        long id = RapierNative.nativeAddBox(handle, 0, half3, center3, friction, restitution);
        if (id != 0) {
            terrain.put(key, id);
        }
    }

    /**
     * Drops cached terrain statics far from every physics body. Cheap enough
     * to run occasionally (e.g. every few seconds). Body positions are read
     * back from the engine itself.
     */
    public void pruneTerrain(double cutoff) {
        if (terrain.isEmpty() || bodyIds.isEmpty()) {
            return;
        }
        double[] poses = new double[bodyIds.size() * 3];
        double[] scratch = new double[7];
        for (int i = 0; i < bodyIds.size(); i++) {
            RapierNative.nativeGetPose(handle, bodyIds.get(i), scratch);
            poses[i * 3] = scratch[0];
            poses[i * 3 + 1] = scratch[1];
            poses[i * 3 + 2] = scratch[2];
        }
        double c2 = cutoff * cutoff;
        Iterator<Map.Entry<Long, Long>> it = terrain.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Long> e = it.next();
            long key = e.getKey();
            double bx = (double) ((key >> 42) & 0x1FFFFF) - 1_000_000.0D + 0.5D;
            double by = (double) ((key >> 21) & 0x1FFFFF) - 1_000_000.0D + 0.5D;
            double bz = (double) (key & 0x1FFFFF) - 1_000_000.0D + 0.5D;
            boolean near = false;
            for (int i = 0; i + 2 < poses.length; i += 3) {
                double dx = poses[i] - bx;
                double dy = poses[i + 1] - by;
                double dz = poses[i + 2] - bz;
                if (dx * dx + dy * dy + dz * dz < c2) {
                    near = true;
                    break;
                }
            }
            if (!near) {
                RapierNative.nativeRemoveCollider(handle, e.getValue());
                it.remove();
            }
        }
    }

    /** Number of cached terrain statics (debug). */
    public int terrainCount() {
        return terrain.size();
    }

    // ------------------------------------------------------------------
    // Unit helpers
    // ------------------------------------------------------------------

    /** Per-tick multiplier k to Rapier's continuous damping factor. */
    private static double dampingFactor(double perTickMultiplier) {
        double k = Math.min(0.999999D, Math.max(0.0D, perTickMultiplier));
        return (1.0D / k - 1.0D) * TPS;
    }

    private static double[] toSeconds(double[] tickUnits) {
        double[] out = new double[tickUnits.length];
        for (int i = 0; i < tickUnits.length; i++) {
            out[i] = tickUnits[i] * TPS;
        }
        return out;
    }

    private static long pack(int x, int y, int z) {
        return ((long) (x + 1_000_000) << 42) | ((long) (y + 1_000_000) << 21) | (long) (z + 1_000_000);
    }
}
