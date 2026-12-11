package com.starlightarmada.entity;

import com.starlightarmada.physics.BlockPhysicsProperties;
import com.starlightarmada.physics.BodyData;
import com.starlightarmada.physics.Quat;
import com.starlightarmada.registry.ModItems;
import net.minecraft.core.BlockPos;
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
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * A physics body: an assembled cluster of blocks that falls, floats, slides,
 * tumbles and can be pushed around as a single rigid object.
 *
 * <p>Physics here is a compact independent implementation (gravity, drag,
 * buoyancy vs. water, per-axis collision response, contact and punch torque,
 * material friction) — the rigid-body concepts follow the Sable "sub-level"
 * model and Create Aeronautics contraptions, but none of their code is used
 * (Sable is PolyForm Shield licensed and relies on native physics engines).</p>
 */
public class PhysicsBodyEntity extends Entity {

    private static final EntityDataAccessor<CompoundTag> DATA_BODY =
            SynchedEntityData.defineId(PhysicsBodyEntity.class, EntityDataSerializers.COMPOUND_TAG);
    private static final EntityDataAccessor<CompoundTag> DATA_ROT =
            SynchedEntityData.defineId(PhysicsBodyEntity.class, EntityDataSerializers.COMPOUND_TAG);

    // --- tuning constants (per tick, blocks and ticks as units) ---
    private static final double GRAVITY = 0.045D;
    private static final double AIR_DRAG = 0.995D;
    private static final double WATER_DRAG = 0.86D;
    private static final double WATER_BUOYANCY = 0.095D;
    private static final double MIN_BOUNCE_SPEED = 0.03D;
    private static final double AIR_ANGULAR_DRAG = 0.975D;
    private static final double WATER_ANGULAR_DRAG = 0.85D;
    private static final double STATIC_LINEAR_THRESHOLD = 0.012D;
    private static final double STATIC_ANGULAR_THRESHOLD = 0.008D;
    private static final double MAX_SPEED = 3.0D;
    private static final double MAX_ANGULAR_SPEED = 0.3D;
    private static final double CONTACT_TORQUE_SCALE = 0.18D;

    /** Topple (tipping) torque toward a stable rest pose. */
    private static final double TIP_RATE = 0.06D;
    /** Tilt past this angle (radians) starts a topple (~8.6 degrees). */
    private static final double TOPPLE_START_ANGLE = 0.15D;
    /** A topple in progress finishes once within this angle (~1.7 degrees). */
    private static final double TOPPLE_STOP_ANGLE = 0.03D;
    /** While toppling, spin is damped this much per tick (anti-rocking). */
    private static final double TOPPLE_DAMPING = 0.55D;

    /** True while a topple is in progress — sustains the tip torque. */
    private boolean toppling;
    /** Committed topple pose (null during edge/overhang topples). */
    private Quat toppleTarget;
    /** Committed tip axis for edge (overhang) topples. */
    private Vec3 toppleAxis;
    /** Ticks the current topple has run — anti-stuck safety valve. */
    private int toppleTicks;
    /** Game time of the last punch — combo hits roll, isolated hits shove. */
    private long lastPunchGameTime = Long.MIN_VALUE;

    /** Server-side body description; clients parse the synced tag instead. */
    private BodyData body = BodyData.load(new CompoundTag());

    // Orientation + angular velocity (world-space), both sides.
    private Quat orientation = Quat.IDENTITY;
    private Quat prevOrientation = Quat.IDENTITY;
    private Vec3 angularVelocity = Vec3.ZERO;

    // Client-side render caches, keyed by tag identity.
    private CompoundTag cachedTag;
    private CompoundTag cachedRotTag;
    private List<BodyData.Entry> renderCache = List.of();

    // Server: last position free of terrain embedding (anti-sink fallback).
    private Vec3 lastSafePos;

    public PhysicsBodyEntity(EntityType<?> type, Level level) {
        super(type, level);
    }

    // ------------------------------------------------------------------
    // Body data
    // ------------------------------------------------------------------

    public void setBody(BodyData data) {
        this.body = data;
        this.entityData.set(DATA_BODY, data.save());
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

    /**
     * Turn the body back into static blocks and remove the entity. The body
     * first "attempts to align to the block grid" (snaps to the nearest
     * axis-aligned orientation, Create Aeronautics behaviour); if the target
     * cells are blocked the disassembly fails and the body stays physical.
     *
     * @return true when the body was disassembled
     */
    public boolean tryDisassemble() {
        return disassembleInternal(false);
    }

    /** Debug/fix command: disassemble even when the target space is blocked. */
    public boolean forceDisassemble() {
        return disassembleInternal(true);
    }

    private boolean disassembleInternal(boolean force) {
        if (level().isClientSide) {
            return true;
        }
        Quat snapped = orientation.snappedToGrid();
        List<BlockPos> targets = new ArrayList<>(body.size());
        for (BodyData.Entry e : body.entries()) {
            Vec3 world = snapped.rotate(new Vec3(e.x(), e.y(), e.z())).add(position());
            BlockPos target = new BlockPos(Mth.floor(world.x), Mth.floor(world.y), Mth.floor(world.z));
            if (targets.contains(target)) {
                return false;
            }
            targets.add(target);
        }
        if (!force) {
            for (BlockPos target : targets) {
                BlockState at = level().getBlockState(target);
                if (!at.isAir() && !at.canBeReplaced()) {
                    return false;
                }
            }
        }
        int i = 0;
        for (BodyData.Entry e : body.entries()) {
            level().setBlockAndUpdate(targets.get(i++), e.state());
        }
        level().playSound(null, blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS, 0.8F, 0.6F);
        discard();
        return true;
    }

    /** Debug helper: zero both linear and angular motion. */
    public void clearMotion() {
        setDeltaMovement(Vec3.ZERO);
        angularVelocity = Vec3.ZERO;
        syncMotion();
    }

    /** Debug helper: stand the body upright, stop all motion. */
    public void resetOrientation() {
        orientation = Quat.IDENTITY;
        prevOrientation = Quat.IDENTITY;
        angularVelocity = Vec3.ZERO;
        setDeltaMovement(Vec3.ZERO);
        refreshBodyBox();
        syncMotion();
    }

    public Vec3 getAngularVelocity() {
        return angularVelocity;
    }

    // ------------------------------------------------------------------
    // Physics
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
                cachedRotTag = rot;
                orientation = new Quat(rot.getDouble("qx"), rot.getDouble("qy"),
                        rot.getDouble("qz"), rot.getDouble("qw")).normalized();
                angularVelocity = new Vec3(rot.getDouble("avx"), rot.getDouble("avy"), rot.getDouble("avz"));
                prevOrientation = orientation;
            } else if (angularVelocity.lengthSqr() > 1.0E-8D) {
                orientation = orientation.integrate(angularVelocity);
            }
            return;
        }

        // Embedded in terrain (leftover from a punch/tumble)? Rescue first.
        unstick();

        Vec3 velocity = getDeltaMovement();
        double friction = Mth.clamp(body.averageFriction(), 0.05D, 1.0D);

        // gravity
        velocity = velocity.subtract(0.0D, GRAVITY, 0.0D);

        // buoyancy + drag in water
        if (isInWater()) {
            double density = Math.max(0.05D, body.averageDensity());
            double buoyancy = (BlockPhysicsProperties.WATER_DENSITY - density) * WATER_BUOYANCY;
            velocity = velocity.add(0.0D, buoyancy, 0.0D).scale(WATER_DRAG);
            angularVelocity = angularVelocity.scale(WATER_ANGULAR_DRAG);
        } else {
            velocity = velocity.scale(AIR_DRAG);
            angularVelocity = angularVelocity.scale(AIR_ANGULAR_DRAG);
        }

        setDeltaMovement(velocity);

        // collision-aware move, then per-axis response + contact torque
        Vec3 attempted = velocity;
        Vec3 before = position();
        move(MoverType.SELF, attempted);
        Vec3 actual = position().subtract(before);

        double restitution = Mth.clamp(body.averageRestitution(), 0.0D, 1.0D);
        double vx = velocity.x, vy = velocity.y, vz = velocity.z;
        if (Math.abs(actual.x) < Math.abs(attempted.x) - 1.0E-4D) {
            applyContactTorque(0, vx, velocity, restitution, friction);
            vx = bounce(vx, restitution);
        }
        if (Math.abs(actual.y) < Math.abs(attempted.y) - 1.0E-4D) {
            applyContactTorque(1, vy, velocity, restitution, friction);
            vy = bounce(vy, restitution);
        }
        if (Math.abs(actual.z) < Math.abs(attempted.z) - 1.0E-4D) {
            applyContactTorque(2, vz, velocity, restitution, friction);
            vz = bounce(vz, restitution);
        }

        // ground friction: slides decay by material, then static friction sticks
        if (onGround()) {
            double slide = 1.0D - Mth.clamp(friction * 0.45D, 0.0D, 0.55D);
            vx *= slide;
            vz *= slide;
            angularVelocity = angularVelocity.scale(1.0D - Mth.clamp(friction * 0.22D, 0.0D, 0.4D));
            if (vx * vx + vz * vz < STATIC_LINEAR_THRESHOLD * STATIC_LINEAR_THRESHOLD) {
                vx = 0.0D;
                vz = 0.0D;
            }
            if (angularVelocity.lengthSqr() < STATIC_ANGULAR_THRESHOLD * STATIC_ANGULAR_THRESHOLD) {
                angularVelocity = Vec3.ZERO;
            }
        }

        Vec3 v = new Vec3(vx, vy, vz);
        if (v.length() > MAX_SPEED) {
            v = v.normalize().scale(MAX_SPEED);
        }
        setDeltaMovement(v);
        if (angularVelocity.length() > MAX_ANGULAR_SPEED) {
            angularVelocity = angularVelocity.normalize().scale(MAX_ANGULAR_SPEED);
        }

        orientation = orientation.integrate(angularVelocity);

        refreshBodyBox();
        unstick();
        maybeTopple();
        syncMotion();
    }

    private static double bounce(double v, double restitution) {
        double bounced = -v * restitution;
        return Math.abs(bounced) < MIN_BOUNCE_SPEED ? 0.0D : bounced;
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

    /** True when every overlapped block lies below the body's center (floor
     *  contact) — a wall or step block at center height makes this false. */
    private boolean overlappedOnlyBelow() {
        AABB box = getBoundingBox().inflate(-0.02D);
        double centerY = getY();
        for (net.minecraft.world.phys.shapes.VoxelShape shape : level().getBlockCollisions(this, box)) {
            if (shape.bounds().maxY > centerY - 0.05D) {
                return false;
            }
        }
        return true;
    }

    /** The eight corners of the rotated hull in world space. */
    private Vec3[] worldCorners() {
        Vec3 pos = position();
        AABB local = body.localBounds();
        Vec3[] corners = new Vec3[8];
        for (int i = 0; i < 8; i++) {
            corners[i] = orientation.rotate(new Vec3(
                    (i & 1) == 0 ? local.minX : local.maxX,
                    (i & 2) == 0 ? local.minY : local.maxY,
                    (i & 4) == 0 ? local.minZ : local.maxZ)).add(pos);
        }
        return corners;
    }

    /** True when any hull corner sits strictly inside a solid block. */
    private boolean anyCornerPenetrates() {
        for (Vec3 c : worldCorners()) {
            AABB point = new AABB(c.x, c.y, c.z, c.x, c.y, c.z).inflate(0.005D);
            for (net.minecraft.world.phys.shapes.VoxelShape ignored : level().getBlockCollisions(this, point)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Gravity toppling: a body that comes to rest in an unstable pose must
     * TIP OVER naturally — balanced on an edge/corner it falls onto its
     * nearest face; hanging past its support it tips off the ledge and
     * falls. Sable's Rapier solver produces this from contact torques; here
     * the same effect is driven directly toward the lowest stable pose.
     *
     * A topple COMMITS to its target when it starts and keeps it until the
     * topple finishes. Re-deriving the direction every tick made the body
     * spin in place forever: at a two-edge corner the nearest support point
     * alternates, and past 45 degrees the nearest grid pose alternates.
     */
    private void maybeTopple() {
        if (!onGround() || getDeltaMovement().lengthSqr() >= 0.01D) {
            clearTopple();
            return;
        }
        // Do not disturb active rolls; a topple in progress keeps running.
        if (!toppling && angularVelocity.lengthSqr() > 0.0036D) {
            return;
        }

        Vec3 tip;
        if (toppling && toppleTarget != null) {
            tip = tipToward(toppleTarget, TOPPLE_STOP_ANGLE); // committed pose
        } else if (toppling && toppleAxis != null) {
            tip = overhangTip(true);                          // committed edge
        } else {
            // Start a new topple: hanging past the support tips off the
            // ledge first; otherwise fall onto the nearest face.
            tip = overhangTip(false);
            if (tip != null) {
                toppleAxis = tip.normalize();
                toppleTarget = null;
                toppling = true;
            } else {
                Quat target = orientation.snappedToGrid();
                tip = tipToward(target, TOPPLE_START_ANGLE);
                if (tip != null) {
                    toppleTarget = target;
                    toppleAxis = null;
                    toppling = true;
                }
            }
        }

        if (tip != null) {
            // Anti-stuck: a topple that cannot finish must not run forever.
            if (++toppleTicks > 50) {
                clearTopple();
                return;
            }
            // Damped, proportional settle: the tip speed scales with the
            // remaining tilt and the spin is damped each tick, so the body
            // eases INTO the stable pose instead of rocking past it.
            angularVelocity = angularVelocity.scale(TOPPLE_DAMPING).add(tip);
            if (angularVelocity.length() > MAX_ANGULAR_SPEED) {
                angularVelocity = angularVelocity.normalize().scale(MAX_ANGULAR_SPEED);
            }
        } else {
            clearTopple();
        }
    }

    private void clearTopple() {
        toppling = false;
        toppleTarget = null;
        toppleAxis = null;
        toppleTicks = 0;
    }

    /** Tip speed toward a fixed target pose; null once reached (within
     *  minAngle) or if the rotation is degenerate. */
    private Vec3 tipToward(Quat target, double minAngle) {
        Quat dq = target.mul(orientation.conjugate());
        double angle = 2.0D * Math.acos(Math.min(1.0D, Math.abs(dq.w())));
        if (angle < minAngle) {
            return null;
        }
        Vec3 axis = new Vec3(dq.x(), dq.y(), dq.z());
        if (dq.w() < 0.0D) {
            axis = axis.scale(-1.0D);
        }
        if (axis.lengthSqr() < 1.0E-9D) {
            return null;
        }
        return axis.normalize().scale(TIP_RATE * Math.min(1.0D, angle / 0.35D));
    }

    /** Tip torque over the support edge when the center of mass hangs past
     *  it (a body overhanging a ledge must tip off and fall). When locked,
     *  the direction committed at topple start is kept — a re-derived
     *  direction at a two-edge corner alternates and spins the body in
     *  place instead of letting it fall. */
    private Vec3 overhangTip(boolean locked) {
        AABB box = getBoundingBox();
        double comX = getX(), comZ = getZ();
        double bestDistSq = Double.MAX_VALUE;
        double nearX = 0.0D, nearZ = 0.0D;
        boolean anySupport = false;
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
                    anySupport = true;
                    double nx = Math.max(bx, Math.min(comX, bx + 1.0D));
                    double nz = Math.max(bz, Math.min(comZ, bz + 1.0D));
                    double d2 = (comX - nx) * (comX - nx) + (comZ - nz) * (comZ - nz);
                    if (d2 < bestDistSq) {
                        bestDistSq = d2;
                        nearX = nx;
                        nearZ = nz;
                    }
                    break;
                }
            }
        }
        if (!anySupport || bestDistSq < 0.0009D) {
            return null; // no support yet (airborne) or the mass is supported
        }
        double overhang = Math.sqrt(bestDistSq);
        Vec3 axis;
        if (locked && toppleAxis != null) {
            axis = toppleAxis;
        } else {
            Vec3 dir = new Vec3(comX - nearX, 0.0D, comZ - nearZ);
            if (dir.lengthSqr() < 1.0E-9D) {
                return null;
            }
            // Rotate so the overhanging side swings down: axis = overhang x down.
            axis = dir.normalize().cross(new Vec3(0.0D, -1.0D, 0.0D)).normalize();
        }
        // Speed scales with how far the mass hangs past the support edge.
        return axis.scale(TIP_RATE * Math.min(1.0D, overhang / 0.35D));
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
     * Terrain-contact repair (a compact stand-in for a rigid-body solver's
     * contact resolution — Sable resolves this with a native voxel collider).
     * Contacts are resolved on the HULL (its corners), never on the axis-aligned
     * box: a rolling/toppling body's box always dips into the floor, and
     * lifting the whole box clear would hover bodies at hole edges.
     * Floor contact rides the corners up (max 0.75 — a full step is 1.0, so it
     * can never climb one); wall-like contact is pushed out horizontally.
     * Only deep burial gets the hard rescue: lift out or surface drop.
     */
    private void unstick() {
        if (!overlapsSolid()) {
            lastSafePos = position();
            return;
        }
        if (!isEmbedded()) {
            // Partial overlap. Rolling and toppling bodies dip their rotated
            // hull into the floor every tick — that contact must RIDE ON THE
            // CORNERS, never flatten (flattening kills the roll) and never
            // lift the whole box (that hovers bodies at hole edges).
            if (overlappedOnlyBelow()) {
                double y0 = getY();
                for (double lift = 0.025D; lift <= 0.75D; lift += 0.025D) {
                    setPos(getX(), y0 + lift, getZ());
                    if (!anyCornerPenetrates()) {
                        lastSafePos = position();
                        return;
                    }
                }
                setPos(getX(), y0, getZ());
                return; // retry next tick
            } else {
                // Wall-like contact: push out HORIZONTALLY. Never lifts (so
                // it can never climb a wall or step) and never teleports the
                // body back (so it lands and rests where it falls, even
                // leaning at an angle against terrain).
                double x0 = getX(), y0 = getY(), z0 = getZ();
                double best = Double.MAX_VALUE;
                double bx = x0, bz = z0;
                int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
                for (int[] dir : dirs) {
                    for (double d = 0.05D; d <= 0.5D; d += 0.05D) {
                        setPos(x0 + dir[0] * d, y0, z0 + dir[1] * d);
                        if (!overlapsSolid()) {
                            if (d < best) {
                                best = d;
                                bx = x0 + dir[0] * d;
                                bz = z0 + dir[1] * d;
                            }
                            break;
                        }
                    }
                }
                setPos(bx, y0, bz);
                if (best < Double.MAX_VALUE) {
                    lastSafePos = position();
                    return;
                }
                // Truly wedged (rare): restore the last free position.
                if (lastSafePos != null) {
                    setPos(lastSafePos.x, lastSafePos.y, lastSafePos.z);
                    if (!overlapsSolid()) {
                        clearMotion();
                        return;
                    }
                }
            }
            return; // retry next tick
        }
        // Deep burial (core inside solids): hard rescue.
        if (lastSafePos != null) {
            setPos(lastSafePos.x, lastSafePos.y, lastSafePos.z);
            if (!overlapsSolid()) {
                clearMotion();
                return;
            }
        }
        double startY = getY();
        for (double lift = 0.125D; lift <= 3.2D; lift += 0.125D) {
            setPos(getX(), startY + lift, getZ());
            if (!overlapsSolid()) {
                setDeltaMovement(getDeltaMovement().multiply(1.0D, 0.0D, 1.0D));
                lastSafePos = position();
                return;
            }
        }
        // Last resort: place on the nearest motion-blocking surface.
        int surface = level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING,
                blockPosition().getX(), blockPosition().getZ());
        setPos(getX(), surface + 0.5D, getZ());
        clearMotion();
        lastSafePos = position();
    }

    /**
     * Angular impulse from a collision: the normal impulse acts at the contact
     * point (offset from the center of mass) and the tangential friction
     * impulse at the same point, so edge hits and slides tumble the body.
     */
    private void applyContactTorque(int axis, double vComp, Vec3 velocity, double restitution, double friction) {
        if (Math.abs(vComp) < 1.0E-4D) {
            return;
        }
        Vec3 axisVec = axis == 0 ? new Vec3(1.0D, 0.0D, 0.0D)
                : axis == 1 ? new Vec3(0.0D, 1.0D, 0.0D) : new Vec3(0.0D, 0.0D, 1.0D);
        Vec3 n = axisVec.scale(-Math.signum(vComp));
        AABB local = body.localBounds();
        double half = axis == 0 ? Math.max(-local.minX, local.maxX)
                : axis == 1 ? Math.max(-local.minY, local.maxY)
                : Math.max(-local.minZ, local.maxZ);
        Vec3 r = n.scale(half).subtract(body.centerOfMass());
        double jn = (1.0D + restitution) * Math.abs(vComp);
        Vec3 vTangential = velocity.subtract(n.scale(velocity.dot(n)));
        Vec3 jt = vTangential.scale(-Math.min(1.0D, friction * 0.55D));
        Vec3 torque = r.cross(n.scale(jn).add(jt)).scale(CONTACT_TORQUE_SCALE / body.gyrationSquared());
        angularVelocity = angularVelocity.add(torque);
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

            level().playSound(null, blockPosition(), SoundEvents.AMETHYST_BLOCK_PLACE, SoundSource.BLOCKS, 0.7F, 0.8F);
            return true;
        }
        return false;
    }

    /** Right-clicking with the Physics Assembler turns the body back into blocks. */
    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        if (player.getMainHandItem().is(ModItems.PHYSICS_ASSEMBLER.get())
                || player.getOffhandItem().is(ModItems.PHYSICS_ASSEMBLER.get())) {
            if (!level().isClientSide) {
                if (!tryDisassemble()) {
                    player.displayClientMessage(Component.translatable("starlightarmada.cannot_align"), true);
                }
            }
            return InteractionResult.sidedSuccess(level().isClientSide);
        }
        return InteractionResult.PASS;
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

    private void syncMotion() {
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
