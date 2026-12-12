package com.starlightarmada.entity;

import com.starlightarmada.physics.BlockPhysicsProperties;
import com.starlightarmada.physics.BodyData;
import com.starlightarmada.physics.Mat3;
import com.starlightarmada.physics.PhysicsWorlds;
import com.starlightarmada.physics.Quat;
import com.starlightarmada.physics.RapierWorld;
import com.starlightarmada.block.PhysicsAssemblerBlock;
import com.starlightarmada.registry.ModEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * A physics body: an assembled cluster of blocks that falls, floats, slides,
 * tumbles and can be pushed around as a single rigid object.
 *
 * <p>Rigid-body dynamics are delegated to the bundled Rapier engine (Apache-
 * 2.0), the same open-source physics engine the official Create Aeronautics
 * physics layer is built on. The glue code is an independent clean-room JNI
 * binding ({@code native/starlight_rapier}); no code from any other mod is
 * used. Minecraft-side logic here owns gameplay semantics: the punch combo,
 * fluid feel, terrain bookkeeping, rescue safety nets and sync/persistence.</p>
 */
public class PhysicsBodyEntity extends Entity {

    private static final EntityDataAccessor<CompoundTag> DATA_BODY =
            SynchedEntityData.defineId(PhysicsBodyEntity.class, EntityDataSerializers.COMPOUND_TAG);
    private static final EntityDataAccessor<CompoundTag> DATA_ROT =
            SynchedEntityData.defineId(PhysicsBodyEntity.class, EntityDataSerializers.COMPOUND_TAG);

    // --- tuning constants (per tick, blocks and ticks as units) ---
    private static final double AIR_DRAG = 0.995D;
    private static final double WATER_DRAG = 0.86D;
    private static final double WATER_BUOYANCY = 0.095D;
    private static final double AIR_ANGULAR_DRAG = 0.975D;
    private static final double WATER_ANGULAR_DRAG = 0.85D;
    private static final double MAX_SPEED = 3.0D;
    private static final double MAX_ANGULAR_SPEED = 0.3D;

    /** Game time of the last punch — combo hits roll, isolated hits shove. */
    private long lastPunchGameTime = Long.MIN_VALUE;

    /** Server-side body description; clients parse the synced tag instead. */
    private BodyData body = BodyData.load(new CompoundTag());

    // Orientation + angular velocity (world-space), both sides.
    private Quat orientation = Quat.IDENTITY;
    private Quat prevOrientation = Quat.IDENTITY;
    private Vec3 angularVelocity = Vec3.ZERO;

    // --- Rapier engine bridge (server) ---
    /** Engine body id, 0 = not created yet. */
    private long rapierBody;
    /** Rebuild the engine body when the block body changes. */
    private boolean rapierDirty = true;

    // Client-side render caches, keyed by tag identity.
    private CompoundTag cachedTag;
    private CompoundTag cachedRotTag;
    private List<BodyData.Entry> renderCache = List.of();

    // Server: last position free of terrain embedding (anti-sink fallback).
    private Vec3 lastSafePos;

    /** Mining progress while the attack key is held on this body (tap = punch). */
    private static final class Mining {
        final int index;
        float progress;
        long lastGameTime;

        Mining(int index) {
            this.index = index;
        }
    }

    private final java.util.Map<java.util.UUID, Mining> mining = new java.util.HashMap<>();

    public PhysicsBodyEntity(EntityType<?> type, Level level) {
        super(type, level);
    }

    // ------------------------------------------------------------------
    // Body data
    // ------------------------------------------------------------------

    public void setBody(BodyData data) {
        wake();
        this.body = data;
        this.entityData.set(DATA_BODY, data.save());
        this.rapierDirty = true;
        refreshBodyBox();
    }

    public BodyData getBody() {
        return body;
    }

    /** Convert a world position into this body's rotation-aware integer offsets. */
    private int[] worldToLocal(BlockPos worldPos) {
        Vec3 rel = Vec3.atCenterOf(worldPos).subtract(position());
        Vec3 local = orientation.rotateInv(rel);
        return new int[]{Mth.floor(local.x + 0.5D), Mth.floor(local.y + 0.5D), Mth.floor(local.z + 0.5D)};
    }

    /** True when this body already contains the given world position. */
    public boolean containsBlock(BlockPos worldPos) {
        int[] local = worldToLocal(worldPos);
        return body.contains(local[0], local[1], local[2]);
    }

    /** True when any block of the body is face-adjacent to the given world position. */
    public boolean isAdjacentTo(BlockPos worldPos) {
        int[] local = worldToLocal(worldPos);
        return body.touches(local[0], local[1], local[2]);
    }

    /**
     * Absorb one block (and optionally other bodies) so that everything acts
     * as a single object afterwards. Offsets are mapped into this body's
     * rotated local frame.
     */
    public void absorb(BlockPos worldPos, BlockState state, List<PhysicsBodyEntity> absorbed) {
        int[] local = worldToLocal(worldPos);
        BodyData merged = body.withBlock(local[0], local[1], local[2], state, level(), worldPos);
        for (PhysicsBodyEntity other : absorbed) {
            if (other == this || other.isRemoved()) {
                continue;
            }
            merged = merged.union(
                    other.getBody().remapped(other.orientation, other.position(), this.orientation, this.position()),
                    BlockPos.ZERO);
            other.discard();
        }
        setBody(merged);
    }

    /** Disassembly results (Create Aeronautics rules). */
    public static final int DIS_OK = 0;
    public static final int DIS_BLOCKED = 1;
    public static final int DIS_TOO_FAR = 2;

    /**
     * Turn the body back into static blocks and remove the entity. The body
     * first "attempts to align to the block grid" (snaps to the nearest
     * axis-aligned orientation, Create Aeronautics behaviour). Disassembly
     * fails — and the body stays physical — when the target cells are
     * blocked or the construction is too far from the ground.
     *
     * @return true when the body was disassembled
     */
    public boolean tryDisassemble() {
        return disassembleInternal(false) == DIS_OK;
    }

    /** Debug/fix command: disassemble even when the target space is blocked. */
    public boolean forceDisassemble() {
        return disassembleInternal(true) == DIS_OK;
    }

    /** Disassemble with player-facing feedback (lever GUI). */
    public boolean disassembleWithFeedback(Player player) {
        int result = disassembleInternal(false);
        if (result == DIS_TOO_FAR) {
            message(player, "starlightarmada.too_far");
        } else if (result != DIS_OK) {
            message(player, "starlightarmada.cannot_align");
        }
        return result == DIS_OK;
    }

    private int disassembleInternal(boolean force) {
        if (level().isClientSide) {
            return DIS_OK;
        }
        Quat snapped = orientation.snappedToGrid();
        List<BlockPos> targets = new ArrayList<>(body.size());
        double minY = Double.MAX_VALUE;
        for (BodyData.Entry e : body.entries()) {
            Vec3 world = snapped.rotate(new Vec3(e.x(), e.y(), e.z())).add(position());
            BlockPos target = new BlockPos(Mth.floor(world.x), Mth.floor(world.y), Mth.floor(world.z));
            if (targets.contains(target)) {
                return DIS_BLOCKED;
            }
            targets.add(target);
            double[] b = BodyData.shapeExtents(e.state());
            minY = Math.min(minY, world.y + b[1]);
        }
        if (!force) {
            // Create Aeronautics: disassembly fails "when the construction
            // is too far from the ground" (it stays a physics object).
            double ground = level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING,
                    blockPosition().getX(), blockPosition().getZ());
            if (minY - ground > 8.0D) {
                return DIS_TOO_FAR;
            }
            for (BlockPos target : targets) {
                BlockState at = level().getBlockState(target);
                if (!at.isAir() && !at.canBeReplaced()) {
                    return DIS_BLOCKED;
                }
            }
        }
        int i = 0;
        for (BodyData.Entry e : body.entries()) {
            level().setBlockAndUpdate(targets.get(i++), e.state());
        }
        level().playSound(null, blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS, 0.8F, 0.6F);
        discard();
        return DIS_OK;
    }

    /** Debug helper: zero both linear and angular motion. */
    public void clearMotion() {
        setDeltaMovement(Vec3.ZERO);
        angularVelocity = Vec3.ZERO;
        if (rapierBody != 0) {
            RapierWorld world = PhysicsWorlds.get(level());
            world.setVel(rapierBody, new double[]{0.0D, 0.0D, 0.0D}, new double[]{0.0D, 0.0D, 0.0D}, true);
        }
        syncMotion();
    }

    /** Wake back into simulation (hurt, data change, lost support). */
    public void wake() {
        if (rapierBody != 0 && !level().isClientSide) {
            PhysicsWorlds.get(level()).wake(rapierBody);
        }
    }

    /** Debug helper: stand the body upright, stop all motion. */
    public void resetOrientation() {
        wake();
        orientation = Quat.IDENTITY;
        prevOrientation = Quat.IDENTITY;
        angularVelocity = Vec3.ZERO;
        setDeltaMovement(Vec3.ZERO);
        if (rapierBody != 0) {
            RapierWorld world = PhysicsWorlds.get(level());
            world.setVel(rapierBody, new double[]{0.0D, 0.0D, 0.0D}, new double[]{0.0D, 0.0D, 0.0D}, true);
            world.setPose(rapierBody, new double[]{getX(), getY(), getZ(), 0.0D, 0.0D, 0.0D, 1.0D}, true);
        }
        refreshBodyBox();
        syncMotion();
    }

    public Vec3 getAngularVelocity() {
        return angularVelocity;
    }

    // ------------------------------------------------------------------
    // Physics (Rapier-delegated)
    // ------------------------------------------------------------------

    @Override
    public void tick() {
        super.tick();

        sanitizeState();
        prevOrientation = orientation;

        // Client: follow the synced motion and integrate omega for smoothness.
        if (level().isClientSide) {
            CompoundTag rot = this.entityData.get(DATA_ROT);
            if (rot != cachedRotTag) {
                boolean first = cachedRotTag == null;
                cachedRotTag = rot;
                orientation = new Quat(rot.getDouble("qx"), rot.getDouble("qy"),
                        rot.getDouble("qz"), rot.getDouble("qw")).normalized();
                angularVelocity = new Vec3(rot.getDouble("avx"), rot.getDouble("avy"), rot.getDouble("avz"));
                if (first) {
                    prevOrientation = orientation;
                }
                // Otherwise keep the tick-start prevOrientation so the renderer
                // blends the previous pose into this one across the frame -
                // stepping rotation at 20 Hz is the fine shudder.
            } else if (angularVelocity.lengthSqr() > 1.0E-8D) {
                orientation = orientation.integrate(angularVelocity);
            }
            supportRiders();
            return;
        }

        // ---- Server ----
        RapierWorld world = PhysicsWorlds.get(level());

        // Keep the engine body and the terrain colliders around it current.
        ensureRapier(world);
        ensureTerrainNear(world);

        // Pathological burial (leftover from a punch/tumble)? Rescue first.
        rescueIfBuried(world);

        // Sleeping is owned by the engine (official island sleep): a settled
        // body is not simulated at all and its pose is frozen exactly. Only
        // Minecraft-side world changes (blocks edited under the body) need a
        // bridge, because the engine cannot see them.
        if (rapierBody != 0 && world.isSleeping(rapierBody)) {
            if ((tickCount & 3) == 0 && (!massSupported() || overlapsSolid())) {
                wake();
            }
            syncMotion();
            supportRiders();
            return;
        }

        // Fluid feel: per-tick damping + buoyancy, applied before the engine
        // integrates (the step itself runs at level-tick start).
        applyFluidForces(world);

        // Read back the pose the engine produced and sync.
        readback(world);

        refreshBodyBox();
        syncMotion();
        supportRiders();
    }

    /** Create or rebuild this body's rigid body + block colliders in the engine. */
    private void ensureRapier(RapierWorld world) {
        if (rapierBody != 0 && !rapierDirty) {
            return;
        }
        if (rapierBody != 0) {
            world.removeBody(rapierBody);
            rapierBody = 0;
        }
        double[] pose = {getX(), getY(), getZ(),
                orientation.x(), orientation.y(), orientation.z(), orientation.w()};
        Vec3 v = getDeltaMovement();
        double[] lin = {v.x, v.y, v.z};
        double[] ang = {angularVelocity.x, angularVelocity.y, angularVelocity.z};
        Vec3 com = body.centerOfMass();
        double[] com3 = {com.x, com.y, com.z};
        Mat3 t = body.inertiaTensor();
        double[] inertia9 = {t.m00(), t.m01(), t.m02(), t.m10(), t.m11(), t.m12(), t.m20(), t.m21(), t.m22()};
        rapierBody = world.addBody(pose, lin, ang, body.totalMass(), com3, inertia9, AIR_DRAG, AIR_ANGULAR_DRAG);
        for (BodyData.Entry e : body.entries()) {
            double[] b = BodyData.shapeExtents(e.state());
            double[] half = {
                    Math.max(0.01D, (b[3] - b[0]) * 0.5D),
                    Math.max(0.01D, (b[4] - b[1]) * 0.5D),
                    Math.max(0.01D, (b[5] - b[2]) * 0.5D)};
            double[] off = {
                    e.x() + (b[0] + b[3]) * 0.5D,
                    e.y() + (b[1] + b[4]) * 0.5D,
                    e.z() + (b[2] + b[5]) * 0.5D};
            world.addBodyBox(rapierBody, half, off,
                    Mth.clamp(e.friction(), 0.0D, 2.0D),
                    Mth.clamp(e.restitution(), 0.0D, 1.0D));
        }
        rapierDirty = false;
    }

    /**
     * Static terrain colliders near this body: one cached box per solid block,
     * with that block's friction and restitution. The engine sees Minecraft
     * terrain only through these boxes.
     */
    private void ensureTerrainNear(RapierWorld world) {
        AABB box = getBoundingBox().inflate(1.0D);
        int minX = (int) Math.floor(box.minX), minY = (int) Math.floor(box.minY), minZ = (int) Math.floor(box.minZ);
        int maxX = (int) Math.floor(box.maxX), maxY = (int) Math.floor(box.maxY), maxZ = (int) Math.floor(box.maxZ);
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos p = new BlockPos(x, y, z);
                    BlockState state = level().getBlockState(p);
                    if (state.isAir()) {
                        continue;
                    }
                    net.minecraft.world.phys.shapes.VoxelShape shape = state.getCollisionShape(level(), p);
                    if (shape.isEmpty()) {
                        continue;
                    }
                    double fr = Mth.clamp(BlockPhysicsProperties.frictionOf(state, level(), p), 0.0D, 2.0D);
                    double re = Mth.clamp(BlockPhysicsProperties.restitutionOf(state, level(), p), 0.0D, 1.0D);
                    AABB wb = shape.bounds().move(p);
                    double[] half = {
                            Math.max(0.01D, (wb.maxX - wb.minX) * 0.5D),
                            Math.max(0.01D, (wb.maxY - wb.minY) * 0.5D),
                            Math.max(0.01D, (wb.maxZ - wb.minZ) * 0.5D)};
                    double[] center = {
                            (wb.minX + wb.maxX) * 0.5D,
                            (wb.minY + wb.maxY) * 0.5D,
                            (wb.minZ + wb.maxZ) * 0.5D};
                    world.ensureTerrainBox(x, y, z, half, center, fr, re);
                }
            }
        }
    }

    /**
     * Per-tick damping choice plus buoyancy, fed into the engine state.
     *
     * <p>Buoyancy is applied as Archimedes forces at submerged sample points
     * of each block box (3x3x3 grid), summed into one force + one torque
     * impulse. The force acts at the submerged centroid, not at the centre
     * of mass, so a tilted floater gets the restoring torque that swings it
     * back to a natural flat float - never frozen at a random angle.</p>
     *
     * <p>IMPORTANT: the engine owns velocities — never write them back here.
     * The step's contact impulses (ground friction, wall response) are what
     * make bodies stop and climb nothing.</p>
     */
    private void applyFluidForces(RapierWorld world) {
        if (rapierBody == 0) {
            return;
        }
        if (isInWater()) {
            world.setDampingPerTick(rapierBody, WATER_DRAG, WATER_ANGULAR_DRAG);
        } else {
            world.setDampingPerTick(rapierBody, AIR_DRAG, AIR_ANGULAR_DRAG);
        }
        // Calibrated Archimedes: fully submerged, the summed force equals the
        // old bulk buoyancy M * (rhoW - rhoAvg) * W exactly (rhoW = 1).
        double rhoAvg = Math.max(0.05D, body.averageDensity());
        double k = (BlockPhysicsProperties.WATER_DENSITY - rhoAvg) * rhoAvg
                * WATER_BUOYANCY / BlockPhysicsProperties.WATER_DENSITY;
        if (Math.abs(k) < 1.0E-6D) {
            return; // neutrally buoyant: gravity and drag already own it
        }
        Vec3 comWorld = position().add(orientation.rotate(body.centerOfMass()));
        double forceY = 0.0D;
        double torqueX = 0.0D, torqueZ = 0.0D;
        for (BodyData.Entry e : body.entries()) {
            double[] b = BodyData.shapeExtents(e.state());
            double ex = Math.max(1.0E-3D, b[3] - b[0]);
            double ey = Math.max(1.0E-3D, b[4] - b[1]);
            double ez = Math.max(1.0E-3D, b[5] - b[2]);
            double j = BlockPhysicsProperties.WATER_DENSITY * (ex * ey * ez) / 27.0D * k;
            if (Math.abs(j) < 1.0E-9D) {
                continue;
            }
            double cx = e.x() + (b[0] + b[3]) * 0.5D;
            double cy = e.y() + (b[1] + b[4]) * 0.5D;
            double cz = e.z() + (b[2] + b[5]) * 0.5D;
            for (int i = -1; i <= 1; i++) {
                for (int jy = -1; jy <= 1; jy++) {
                    for (int k3 = -1; k3 <= 1; k3++) {
                        Vec3 local = new Vec3(
                                cx + i * ex * 0.5D,
                                cy + jy * ey * 0.5D,
                                cz + k3 * ez * 0.5D);
                        Vec3 p = position().add(orientation.rotate(local));
                        BlockPos bp = new BlockPos(Mth.floor(p.x), Mth.floor(p.y), Mth.floor(p.z));
                        if (!level().getBlockState(bp).getFluidState().is(net.minecraft.world.level.material.Fluids.WATER)) {
                            continue;
                        }
                        forceY += j;
                        // r x F with F = (0, j, 0): only x/z torque components.
                        torqueX -= (p.z - comWorld.z) * j;
                        torqueZ += (p.x - comWorld.x) * j;
                    }
                }
            }
        }
        if (Math.abs(forceY) > 1.0E-9D || Math.abs(torqueX) > 1.0E-9D || Math.abs(torqueZ) > 1.0E-9D) {
            world.applyImpulse(rapierBody, new double[]{0.0D, forceY, 0.0D});
            world.applyTorqueImpulse(rapierBody, new double[]{torqueX, 0.0D, torqueZ});
        }
    }

    /** Pull the simulated pose/velocities back onto the entity (tick units). */
    private void readback(RapierWorld world) {
        if (rapierBody == 0) {
            return;
        }
        double[] pose = new double[7];
        world.getPose(rapierBody, pose);
        setPos(pose[0], pose[1], pose[2]);
        orientation = new Quat(pose[3], pose[4], pose[5], pose[6]).normalized();
        double[] lin = new double[3];
        double[] ang = new double[3];
        world.getVel(rapierBody, lin, ang);
        Vec3 v = new Vec3(lin[0], lin[1], lin[2]);
        Vec3 w = new Vec3(ang[0], ang[1], ang[2]);
        boolean clamped = false;
        if (v.length() > MAX_SPEED) {
            v = v.normalize().scale(MAX_SPEED);
            clamped = true;
        }
        if (w.length() > MAX_ANGULAR_SPEED) {
            w = w.normalize().scale(MAX_ANGULAR_SPEED);
            clamped = true;
        }
        if (clamped) {
            world.setVel(rapierBody, new double[]{v.x, v.y, v.z}, new double[]{w.x, w.y, w.z}, true);
        }
        setDeltaMovement(v);
        angularVelocity = w;
    }

    /** Reset any NaN/infinite state that would freeze or hide the body. */
    private void sanitizeState() {
        Vec3 v = getDeltaMovement();
        boolean bad = !orientation.isFinite()
                || !Double.isFinite(angularVelocity.x) || !Double.isFinite(angularVelocity.y) || !Double.isFinite(angularVelocity.z)
                || !Double.isFinite(v.x) || !Double.isFinite(v.y) || !Double.isFinite(v.z);
        if (bad) {
            orientation = Quat.IDENTITY;
            prevOrientation = Quat.IDENTITY;
            angularVelocity = Vec3.ZERO;
            setDeltaMovement(Vec3.ZERO);
        }
    }

    /** True when the collision box overlaps solid world blocks (small margin). */
    private boolean overlapsSolid() {
        for (net.minecraft.world.phys.shapes.VoxelShape ignored
                : level().getBlockCollisions(this, getBoundingBox().inflate(-0.02D))) {
            return true;
        }
        return false;
    }

    /** True when the mass rests over the supporting blocks (small margin).
     *  Used only by the sleep bridge: a body that lost its support must wake. */
    private boolean massSupported() {
        AABB box = getBoundingBox();
        // Where the body's total mass presses down: the centre-of-mass column.
        Vec3 com = position().add(orientation.rotate(body.centerOfMass()));
        boolean any = false;
        double minX = Double.MAX_VALUE, maxX = -Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
        for (int bx = (int) Math.floor(box.minX); bx <= (int) Math.floor(box.maxX); bx++) {
            for (int bz = (int) Math.floor(box.minZ); bz <= (int) Math.floor(box.maxZ); bz++) {
                for (int by = (int) Math.floor(box.minY) + 1; by >= (int) Math.floor(box.minY) - 1; by--) {
                    BlockPos p = new BlockPos(bx, by, bz);
                    net.minecraft.world.phys.shapes.VoxelShape shape =
                            level().getBlockState(p).getCollisionShape(level(), p);
                    if (shape.isEmpty()) {
                        continue;
                    }
                    double top = p.getY() + shape.bounds().maxY;
                    if (Math.abs(top - box.minY) > 0.12D) {
                        continue; // not a supporting surface at the body's base
                    }
                    any = true;
                    minX = Math.min(minX, bx);
                    maxX = Math.max(maxX, bx + 1.0D);
                    minZ = Math.min(minZ, bz);
                    maxZ = Math.max(maxZ, bz + 1.0D);
                    break;
                }
            }
        }
        if (!any) {
            return false;
        }
        final double margin = 0.03D;
        return com.x >= minX - margin && com.x <= maxX + margin
                && com.z >= minZ - margin && com.z <= maxZ + margin;
    }

    /**
     * True only when the body's core is buried inside solid blocks —
     * grazing a wall or a slight clip does not count. This is the trigger
     * for the anti-sink rescue, so normal wall contact never launches the
     * body up onto ledges it could not climb.
     */
    private boolean isEmbedded() {
        Vec3 pos = position();
        AABB core = new AABB(pos.x - 0.15D, pos.y - 0.15D, pos.z - 0.15D,
                pos.x + 0.15D, pos.y + 0.15D, pos.z + 0.15D);
        for (net.minecraft.world.phys.shapes.VoxelShape ignored : level().getBlockCollisions(this, core)) {
            return true;
        }
        return false;
    }

    /**
     * Safety net only: the engine resolves normal overlaps, so this fires just
     * for pathological burials (a body left deep inside terrain after a
     * punch/tumble) — roll back, lift out, or surface drop.
     */
    private void rescueIfBuried(RapierWorld world) {
        if (!overlapsSolid()) {
            lastSafePos = position();
            return;
        }
        if (!isEmbedded()) {
            return; // shallow overlap: the engine pushes it out
        }
        wake();
        if (lastSafePos != null) {
            setPos(lastSafePos.x, lastSafePos.y, lastSafePos.z);
            if (!overlapsSolid()) {
                clearMotion();
                pushEnginePose(world);
                return;
            }
        }
        double startY = getY();
        for (double lift = 0.125D; lift <= 3.2D; lift += 0.125D) {
            setPos(getX(), startY + lift, getZ());
            if (!overlapsSolid()) {
                setDeltaMovement(getDeltaMovement().multiply(1.0D, 0.0D, 1.0D));
                lastSafePos = position();
                pushEnginePose(world);
                return;
            }
        }
        // Last resort: place on the nearest motion-blocking surface.
        int surface = level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING,
                blockPosition().getX(), blockPosition().getZ());
        setPos(getX(), surface + 0.5D, getZ());
        clearMotion();
        lastSafePos = position();
        pushEnginePose(world);
    }

    /** Write the entity pose back into the engine after a rescue teleport. */
    private void pushEnginePose(RapierWorld world) {
        if (rapierBody == 0) {
            return;
        }
        world.setPose(rapierBody, new double[]{getX(), getY(), getZ(),
                orientation.x(), orientation.y(), orientation.z(), orientation.w()}, true);
    }

    /** Keep the bounding box in sync with the rotated block cluster extents. */
    private void refreshBodyBox() {
        if (this.body == null) {
            return;
        }
        AABB local = body.localBounds();
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
        for (int i = 0; i < 8; i++) {
            Vec3 corner = orientation.rotate(new Vec3(
                    (i & 1) == 0 ? local.minX : local.maxX,
                    (i & 2) == 0 ? local.minY : local.maxY,
                    (i & 4) == 0 ? local.minZ : local.maxZ));
            minX = Math.min(minX, corner.x);
            minY = Math.min(minY, corner.y);
            minZ = Math.min(minZ, corner.z);
            maxX = Math.max(maxX, corner.x);
            maxY = Math.max(maxY, corner.y);
            maxZ = Math.max(maxZ, corner.z);
        }
        Vec3 pos = position();
        setBoundingBox(new AABB(
                pos.x + minX, pos.y + minY, pos.z + minZ,
                pos.x + maxX, pos.y + maxY, pos.z + maxZ));
    }

    @Override
    public void setPos(double x, double y, double z) {
        super.setPos(x, y, z);
        refreshBodyBox();
    }

    // ------------------------------------------------------------------
    // Interaction
    // ------------------------------------------------------------------

    /** Punting the body rolls it along the ground instead of launching it. */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (level().isClientSide) {
            return true;
        }
        Entity attacker = source.getEntity();
        if (attacker instanceof Player player) {
            punchFrom(player);
            return true;
        }
        return false;
    }

    /**
     * The validated punch: a single hit only shoves, rapid hits (combo,
     * within 20gt) build up the rolling tumble. Sounds like the block that
     * was hit (hit sound of the targeted entry).
     */
    public void punchFrom(Player player) {
        {
            if (body.entries().isEmpty()) {
                return;
            }
            wake();
            // Rolling shove (Create Aeronautics video behaviour): an
            // isolated hit only shoves the body; RAPID REPEATED hits
            // (within 1s) build up the forward roll and tumble it along
            // the ground instead of launching it away.
            Vec3 toBody = position().subtract(player.position());
            Vec3 dir = new Vec3(toBody.x, 0.0D, toBody.z);
            if (dir.lengthSqr() < 1.0E-4D) {
                Vec3 look = player.getLookAngle();
                dir = new Vec3(look.x, 0.0D, look.z);
            }
            if (dir.lengthSqr() < 1.0E-4D) {
                dir = new Vec3(0.0D, 0.0D, 1.0D);
            }
            dir = dir.normalize();

            // Small linear nudge; heavy bodies barely move.
            double mass = Math.max(0.9D, body.totalMass());
            setDeltaMovement(getDeltaMovement().add(dir.scale(0.14D / mass)));

            // Roll only builds up from combos: a single hit must not spin.
            long now = level().getGameTime();
            boolean combo = now - lastPunchGameTime < 20L;
            lastPunchGameTime = now;
            if (combo) {
                // Roll forward (omega = up x direction), heavier bodies less.
                double roll = 0.28D * Math.sqrt(0.25D / body.gyrationSquared());
                Vec3 rollAxis = new Vec3(0.0D, 1.0D, 0.0D).cross(dir);
                angularVelocity = angularVelocity.add(rollAxis.scale(roll));
                if (angularVelocity.length() > MAX_ANGULAR_SPEED) {
                    angularVelocity = angularVelocity.normalize().scale(MAX_ANGULAR_SPEED);
                }
            }

            // Hand the punch velocities to the engine immediately.
            if (rapierBody != 0) {
                RapierWorld world = PhysicsWorlds.get(level());
                world.setVel(rapierBody,
                        new double[]{getDeltaMovement().x, getDeltaMovement().y, getDeltaMovement().z},
                        new double[]{angularVelocity.x, angularVelocity.y, angularVelocity.z}, true);
                world.wake(rapierBody);
            }

            // Punch sounds like the block under the crosshair.
            int hitIndex = pickEntry(player.getEyePosition(1.0F), player.getLookAngle());
            BodyData.Entry hit = body.entries().get(hitIndex >= 0 ? hitIndex : 0);
            SoundType sound = hit.state().getSoundType(level(), blockPosition(), player);
            level().playSound(null, blockPosition(), sound.getHitSound(), SoundSource.BLOCKS, 1.0F, 0.9F);
        }
    }

    /** Right-clicking the body opens the lever GUI (drag up = add blocks, down = disassemble). */
    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        if (hand != InteractionHand.MAIN_HAND) {
            return InteractionResult.PASS;
        }
        if (level().isClientSide) {
            com.starlightarmada.client.ClientHooks.openBodyLever(getId());
        }
        return InteractionResult.sidedSuccess(level().isClientSide);
    }

    @Override
    public boolean isPickable() {
        return true;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public boolean causeFallDamage(float fallDistance, float multiplier, DamageSource source) {
        return false;
    }

    // ------------------------------------------------------------------
    // Mining (hold attack), splitting, absorbing, rider support
    // ------------------------------------------------------------------

    /** Ray-pick the block entry nearest a ray from the eye, or -1. */
    public int pickEntry(Vec3 eye, Vec3 look) {
        List<BodyData.Entry> entries = body.entries();
        if (entries.isEmpty() || look.lengthSqr() < 1.0E-8D) {
            return -1;
        }
        Vec3 localFrom = orientation.rotateInv(eye.subtract(position()));
        Vec3 localTo = localFrom.add(orientation.rotateInv(look.normalize()).scale(32.0D));
        int best = -1;
        double bestT = Double.MAX_VALUE;
        for (int i = 0; i < entries.size(); i++) {
            BodyData.Entry e = entries.get(i);
            double[] b = BodyData.shapeExtents(e.state());
            AABB box = new AABB(e.x() + b[0], e.y() + b[1], e.z() + b[2],
                    e.x() + b[3], e.y() + b[4], e.z() + b[5]);
            java.util.Optional<Vec3> hit = box.clip(localFrom, localTo);
            if (hit.isPresent()) {
                double t = hit.get().distanceToSqr(localFrom);
                if (t < bestT) {
                    bestT = t;
                    best = i;
                }
            }
        }
        return best;
    }

    /**
     * Progress (and complete) mining one block entry of the body. Mining
     * follows vanilla hardness/tool rules; the break is announced with the
     * block's own break sound and drops its items.
     */
    public void handleMining(Player player, int index, ItemStack tool) {
        if (level().isClientSide || index < 0 || index >= body.entries().size()) {
            return;
        }
        wake();
        if (player.getAbilities().instabuild) {
            // Creative: one mining packet breaks the block outright.
            breakEntry(index, player, tool);
            return;
        }
        long now = level().getGameTime();
        Mining m = mining.get(player.getUUID());
        if (m == null || m.index != index || now - m.lastGameTime > 2L) {
            m = new Mining(index);
            mining.put(player.getUUID(), m);
        }
        m.lastGameTime = now;
        BodyData.Entry e = body.entries().get(index);
        BlockPos worldPos = worldBlocks().get(index);
        float hardness = Math.max(0.05F, e.state().getDestroySpeed(level(), worldPos));
        // Tool speed only: harvest gating (drops) is owned by loot tables.
        float speed = tool.isEmpty() ? 1.0F : Math.max(1.0F, tool.getDestroySpeed(e.state()));
        m.progress += speed / hardness / 30.0F;
        if ((tickCount & 3) == 0) {
            SoundType sound = e.state().getSoundType(level(), worldPos, player);
            level().playSound(null, worldPos, sound.getHitSound(), SoundSource.BLOCKS, 0.7F, 0.9F);
        }
        if (m.progress >= 1.0F) {
            mining.remove(player.getUUID());
            breakEntry(index, player, tool);
        }
    }

    /** Break one block of the body: drops, its break sound, mass update, split. */
    private void breakEntry(int index, Player player, ItemStack tool) {
        if (index < 0 || index >= body.entries().size()) {
            return;
        }
        List<BodyData.Entry> entries = new ArrayList<>(body.entries());
        BodyData.Entry e = entries.remove(index);
        BlockPos worldPos = worldBlocks().get(index);
        if (level() instanceof net.minecraft.server.level.ServerLevel serverLevel) {
            for (ItemStack drop : net.minecraft.world.level.block.Block.getDrops(
                    e.state(), serverLevel, worldPos, null, player, tool)) {
                if (!drop.isEmpty()) {
                    spawnAtLocation(drop);
                }
            }
        }
        // 2001 = block break particles + that block's break sound.
        level().levelEvent(null, 2001, worldPos, net.minecraft.world.level.block.Block.getId(e.state()));
        mining.clear();

        // "If you split it into two, each is recognized as a separate
        // physics block." — mining a connector splits the body.
        List<List<BodyData.Entry>> components = connectedComponents(entries);
        if (components.size() > 1) {
            int keep = 0;
            for (int c = 0; c < components.size(); c++) {
                for (BodyData.Entry ce : components.get(c)) {
                    if (ce.x() == 0 && ce.y() == 0 && ce.z() == 0) {
                        keep = c;
                        break;
                    }
                }
            }
            setBody(BodyData.of(components.get(keep)));
            for (int c = 0; c < components.size(); c++) {
                if (c != keep) {
                    spawnSplitBody(components.get(c));
                }
            }
        } else if (entries.isEmpty()) {
            discard();
        } else {
            setBody(BodyData.of(entries));
        }
    }

    /** One disconnected half becomes an independent physics body. */
    private void spawnSplitBody(List<BodyData.Entry> component) {
        BodyData.Entry anchorEntry = component.get(0);
        List<BodyData.Entry> shifted = new ArrayList<>(component.size());
        for (BodyData.Entry e : component) {
            shifted.add(new BodyData.Entry(
                    e.x() - anchorEntry.x(), e.y() - anchorEntry.y(), e.z() - anchorEntry.z(),
                    e.state(), e.mass(), e.restitution(), e.friction()));
        }
        PhysicsBodyEntity child = new PhysicsBodyEntity(ModEntities.PHYSICS_BODY.get(), level());
        Vec3 anchorWorld = position().add(orientation.rotate(
                new Vec3(anchorEntry.x(), anchorEntry.y(), anchorEntry.z())));
        child.orientation = this.orientation;
        child.prevOrientation = this.orientation;
        child.setPos(anchorWorld.x, anchorWorld.y, anchorWorld.z);
        child.setBody(BodyData.of(shifted));
        child.setDeltaMovement(getDeltaMovement());
        child.angularVelocity = this.angularVelocity;
        child.lastSafePos = child.position();
        level().addFreshEntity(child);
    }

    /** 6-connected components over anchor-relative block offsets. */
    private static List<List<BodyData.Entry>> connectedComponents(List<BodyData.Entry> entries) {
        List<List<BodyData.Entry>> out = new ArrayList<>();
        boolean[] used = new boolean[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            if (used[i]) {
                continue;
            }
            List<BodyData.Entry> comp = new ArrayList<>();
            java.util.ArrayDeque<Integer> queue = new java.util.ArrayDeque<>();
            queue.add(i);
            used[i] = true;
            while (!queue.isEmpty()) {
                BodyData.Entry e = entries.get(queue.poll());
                comp.add(e);
                for (int j = 0; j < entries.size(); j++) {
                    if (used[j]) {
                        continue;
                    }
                    BodyData.Entry o = entries.get(j);
                    int d = Math.abs(e.x() - o.x()) + Math.abs(e.y() - o.y()) + Math.abs(e.z() - o.z());
                    if (d <= 1) {
                        used[j] = true;
                        queue.add(j);
                    }
                }
            }
            out.add(comp);
        }
        return out;
    }

    /**
     * Add every normal block touching this body to it ("add blocks to a
     * physics block → they act as a single object"). Limited to
     * {@link PhysicsAssemblerBlock#MAX_BLOCKS} blocks per assembly.
     */
    public void absorbAdjacent(Player player) {
        if (level().isClientSide) {
            return;
        }
        java.util.LinkedHashSet<BlockPos> add = new java.util.LinkedHashSet<>();
        int minY = Integer.MAX_VALUE;
        for (BlockPos p : worldBlocks()) {
            minY = Math.min(minY, p.getY());
        }
        for (BlockPos p : worldBlocks()) {
            for (Direction dir : Direction.values()) {
                BlockPos n = p.relative(dir);
                // Never eat the terrain the body is resting on.
                if (n.getY() < minY) {
                    continue;
                }
                if (!containsBlock(n) && PhysicsAssemblerBlock.isMovable(level().getBlockState(n), level(), n)) {
                    add.add(n);
                }
            }
        }
        if (add.isEmpty()) {
            message(player, "starlightarmada.no_target");
            return;
        }
        if (body.size() + add.size() > PhysicsAssemblerBlock.MAX_BLOCKS) {
            message(player, "starlightarmada.limit");
            return;
        }
        wake();
        BodyData merged = body;
        for (BlockPos n : add) {
            BlockState state = level().getBlockState(n);
            int[] local = worldToLocal(n);
            if (merged.contains(local[0], local[1], local[2])) {
                continue;
            }
            merged = merged.withBlock(local[0], local[1], local[2], state, level(), n);
        }
        for (BlockPos n : add) {
            level().removeBlock(n, false);
        }
        mining.clear();
        setBody(merged);
        level().playSound(null, blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS, 1.0F, 1.4F);
    }

    /** World-space conservative AABBs of every block entry (oriented). */
    public List<AABB> worldEntryBoxes() {
        List<AABB> out = new ArrayList<>(body.entries().size());
        for (BodyData.Entry e : body.entries()) {
            double[] b = BodyData.shapeExtents(e.state());
            double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, minZ = Double.MAX_VALUE;
            double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
            for (int corner = 0; corner < 8; corner++) {
                Vec3 local = new Vec3(
                        e.x() + ((corner & 1) == 0 ? b[0] : b[3]),
                        e.y() + ((corner & 2) == 0 ? b[1] : b[4]),
                        e.z() + ((corner & 4) == 0 ? b[2] : b[5]));
                Vec3 w = position().add(orientation.rotate(local));
                minX = Math.min(minX, w.x);
                minY = Math.min(minY, w.y);
                minZ = Math.min(minZ, w.z);
                maxX = Math.max(maxX, w.x);
                maxY = Math.max(maxY, w.y);
                maxZ = Math.max(maxZ, w.z);
            }
            out.add(new AABB(minX, minY, minZ, maxX, maxY, maxZ));
        }
        return out;
    }

    /**
     * One-way rider support: a player/mob can stand on the body (and is kept
     * on top while it moves), but the body NEVER pushes anyone sideways —
     * the engine's physics stay untouched and there is no feedback loop.
     */
    public void supportRider(LivingEntity rider) {
        if (rider.isSpectator() || rider.getVehicle() != null) {
            return;
        }
        AABB riderBox = rider.getBoundingBox();
        double bestTop = Double.NEGATIVE_INFINITY;
        for (AABB box : worldEntryBoxes()) {
            boolean xz = riderBox.maxX > box.minX + 0.02D && riderBox.minX < box.maxX - 0.02D
                    && riderBox.maxZ > box.minZ + 0.02D && riderBox.minZ < box.maxZ - 0.02D;
            if (!xz) {
                continue;
            }
            double top = box.maxY;
            double feet = rider.getY();
            if (feet >= top - 0.55D && feet <= top + 0.35D && riderBox.maxY > top + 0.01D) {
                bestTop = Math.max(bestTop, top);
            }
        }
        if (bestTop > Double.NEGATIVE_INFINITY) {
            if (rider.getY() < bestTop + 0.005D) {
                rider.setPos(rider.getX(), bestTop + 0.005D, rider.getZ());
            }
            rider.setOnGround(true);
            Vec3 v = rider.getDeltaMovement();
            if (v.y < 0.0D) {
                rider.setDeltaMovement(v.x, 0.0D, v.z);
            }
        }
    }

    /**
     * Client: snap only the local player (their movement is client-owned).
     * Server: snap mobs — players are corrected by their own clients.
     */
    private void supportRiders() {
        if (body.entries().isEmpty()) {
            return;
        }
        if (level().isClientSide) {
            com.starlightarmada.client.ClientHooks.supportLocalRider(this);
            return;
        }
        List<LivingEntity> candidates = level().getEntitiesOfClass(LivingEntity.class,
                getBoundingBox().inflate(0.35D),
                e -> !(e instanceof Player) && !e.isSpectator());
        for (LivingEntity e : candidates) {
            supportRider(e);
        }
    }

    private static void message(Player player, String key) {
        if (player != null) {
            player.displayClientMessage(Component.translatable(key), true);
        }
    }

    // ------------------------------------------------------------------
    // Rendering data (client)
    // ------------------------------------------------------------------

    /** Parsed block entries for rendering, cached by sync-tag identity. */
    public List<BodyData.Entry> getRenderEntries() {
        CompoundTag tag = this.entityData.get(DATA_BODY);
        if (tag != cachedTag) {
            cachedTag = tag;
            renderCache = BodyData.load(tag).entries();
        }
        return renderCache;
    }

    /** Smoothed orientation for rendering. */
    public Quat getInterpolatedOrientation(float partialTick) {
        return Quat.nlerp(prevOrientation, orientation, partialTick);
    }

    // ------------------------------------------------------------------
    // Sync + persistence
    // ------------------------------------------------------------------

    @Override
    public void defineSynchedData() {
        this.entityData.define(DATA_BODY, new CompoundTag());
        this.entityData.define(DATA_ROT, new CompoundTag());
    }

    private double lastSyncQx = Double.NaN;
    private double lastSyncQy;
    private double lastSyncQz;
    private double lastSyncQw;
    private double lastSyncAvx;
    private double lastSyncAvy;
    private double lastSyncAvz;

    private void syncMotion() {
        if (orientation.x() == lastSyncQx && orientation.y() == lastSyncQy
                && orientation.z() == lastSyncQz && orientation.w() == lastSyncQw
                && angularVelocity.x == lastSyncAvx && angularVelocity.y == lastSyncAvy
                && angularVelocity.z == lastSyncAvz) {
            return; // pose unchanged: no sync traffic, no client churn
        }
        lastSyncQx = orientation.x();
        lastSyncQy = orientation.y();
        lastSyncQz = orientation.z();
        lastSyncQw = orientation.w();
        lastSyncAvx = angularVelocity.x;
        lastSyncAvy = angularVelocity.y;
        lastSyncAvz = angularVelocity.z;
        CompoundTag rot = new CompoundTag();
        rot.putDouble("qx", orientation.x());
        rot.putDouble("qy", orientation.y());
        rot.putDouble("qz", orientation.z());
        rot.putDouble("qw", orientation.w());
        rot.putDouble("avx", angularVelocity.x);
        rot.putDouble("avy", angularVelocity.y);
        rot.putDouble("avz", angularVelocity.z);
        this.entityData.set(DATA_ROT, rot);
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        tag.put("body", body.save());
        tag.putDouble("qx", orientation.x());
        tag.putDouble("qy", orientation.y());
        tag.putDouble("qz", orientation.z());
        tag.putDouble("qw", orientation.w());
        tag.putDouble("avx", angularVelocity.x);
        tag.putDouble("avy", angularVelocity.y);
        tag.putDouble("avz", angularVelocity.z);
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        this.body = BodyData.load(tag.getCompound("body"));
        this.orientation = new Quat(tag.getDouble("qx"), tag.getDouble("qy"),
                tag.getDouble("qz"), tag.getDouble("qw")).normalized();
        this.prevOrientation = this.orientation;
        this.angularVelocity = new Vec3(tag.getDouble("avx"), tag.getDouble("avy"), tag.getDouble("avz"));
        this.entityData.set(DATA_BODY, this.body.save());
        this.rapierDirty = true;
        refreshBodyBox();
        this.lastSafePos = this.position();
    }

    /** Convenience used by the assembler item. */
    public void placeAt(BlockPos pos, BodyData data) {
        setPos(pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D);
        setBody(data);
        this.lastSafePos = position();
    }

    /** All body block positions in the world (rotation-aware), as block positions. */
    public List<BlockPos> worldBlocks() {
        List<BlockPos> list = new ArrayList<>(body.size());
        for (BodyData.Entry e : body.entries()) {
            Vec3 world = orientation.rotate(new Vec3(e.x(), e.y(), e.z())).add(position());
            list.add(new BlockPos(Mth.floor(world.x), Mth.floor(world.y), Mth.floor(world.z)));
        }
        return list;
    }
}
