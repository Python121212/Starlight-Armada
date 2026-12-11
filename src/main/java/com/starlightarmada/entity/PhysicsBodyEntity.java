package com.starlightarmada.entity;

import com.starlightarmada.physics.BlockPhysicsProperties;
import com.starlightarmada.physics.BodyData;
import com.starlightarmada.physics.Mat3;
import com.starlightarmada.physics.ObbContact;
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

    /** Rigid-body contact solve — the clean-room equivalent of Sable's
     *  substepped Rapier solver: hull-vs-voxel contacts (SAT), impulses at
     *  contact points, torque = r x J. Rolling, toppling, leaning and
     *  falling all emerge from this instead of behaviour rules. */
    private static final int SUBSTEPS = 4;
    /** Soft positional correction per substep (Sable: contact springs with
     *  frequency 40 / damping ratio 5 — this is the equivalent feel). */
    private static final double CONTACT_CORRECTION = 0.25D;
    /** Penetrations up to this depth are ignored (no push-back fight with
     *  gravity — without a slop the body bobs up and down every tick). */
    private static final double PENETRATION_SLOP = 0.006D;
    /** Restitution only applies to impacts faster than this. */
    private static final double RESTITUTION_THRESHOLD = 0.35D;
    /** Gentle wobble-back rate for supported tilts at rest. */
    private static final double BALANCE_TIP = 0.015D;
    private static final double BALANCE_START_ANGLE = 0.15D;

    /** Game time of the last punch — combo hits roll, isolated hits shove. */
    private long lastPunchGameTime = Long.MIN_VALUE;
    /** Consecutive still ticks; the settle nudge only fires after a real lull. */
    private int quietTicks;
    /**
     * Official-style activation state: a settled body is not simulated at all.
     * The official engine (Rapier islands) puts resting bodies to sleep and
     * skips their integration entirely; clamping after the fact every tick is
     * what caused the fine shudder.
     */
    private boolean asleep;
    private int settleTicks;

    /** Server-side body description; clients parse the synced tag instead. */
    private BodyData body = BodyData.load(new CompoundTag());

    // Orientation + angular velocity (world-space), both sides.
    private Quat orientation = Quat.IDENTITY;
    private Quat prevOrientation = Quat.IDENTITY;
    private Vec3 angularVelocity = Vec3.ZERO;
    /** World-frame inverse inertia tensor for the current substep (R·I⁻¹·Rᵀ). */
    private Mat3 invIWorld = Mat3.IDENTITY;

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
        wake();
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

    /** Freeze into the sleeping state: pose preserved exactly, zero motion. */
    private void sleepNow() {
        asleep = true;
        settleTicks = 0;
        setDeltaMovement(Vec3.ZERO);
        angularVelocity = Vec3.ZERO;
        refreshBodyBox();
        syncMotion();
    }

    /** Wake back into simulation (hurt, data change, lost support). */
    public void wake() {
        if (asleep) {
            asleep = false;
        }
        settleTicks = 0;
    }

    /** Debug helper: stand the body upright, stop all motion. */
    public void resetOrientation() {
        wake();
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
            return;
        }

        // ---- Activation (official-style sleep): a body that has settled is
        // not simulated at all. Its pose stays frozen exactly - no per-tick
        // solve-then-clamp dither, which is the fine shudder.
        if (asleep) {
            if ((tickCount & 3) == 0 && (!massSupported() || overlapsSolid())) {
                wake();
            }
            syncMotion();
            return;
        }

        // Pathological burial (leftover from a punch/tumble)? Rescue first.
        rescueIfBuried();

        // Settle gate (near-flat only): a quiet body essentially at its rest
        // pose is simply not simulated - the official engine sleeps such
        // bodies. TILTED bodies must NOT take this path: their settle nudge
        // needs full physics integration each tick, and zeroing their motion
        // here chopped every nudge into a stutter step. No sleeping while dug
        // into terrain either - that caused a sleep/wake pop cycle.
        boolean calm = getDeltaMovement().lengthSqr() < STATIC_LINEAR_THRESHOLD * STATIC_LINEAR_THRESHOLD
                && angularVelocity.lengthSqr() < STATIC_ANGULAR_THRESHOLD * STATIC_ANGULAR_THRESHOLD;
        Quat settleSnap = orientation.snappedToGrid();
        Quat settleDq = settleSnap.mul(orientation.conjugate());
        double settleTilt = 2.0D * Math.acos(Math.min(1.0D, Math.abs(settleDq.w())));
        if (settleTilt < BALANCE_START_ANGLE && calm && massSupported() && !overlapsSolid()) {
            setDeltaMovement(Vec3.ZERO);
            angularVelocity = Vec3.ZERO;
            if (++settleTicks >= 2) {
                sleepNow();
            }
            syncMotion();
            return;
        }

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

        // Rigid-body contact solve: integrate in substeps and resolve each
        // hull-vs-block contact with impulses at contact points. The r x J
        // torque makes bodies roll, topple over edges, lean on walls and
        // settle — the same emergent behaviour as Sable's voxel colliders.
        boolean grounded = false;
        for (int s = 0; s < SUBSTEPS; s++) {
            // World inverse inertia for this substep's orientation.
            invIWorld = body.inverseInertiaTensor().rotatedBy(orientation);
            // Velocity solve BEFORE the position step (semi-implicit order,
            // as real solvers do): the gravity impulse and its r x J torque
            // fire while the body is still supported, so an overhanging body
            // gets its tipping torque every tick — and the cancelled downward
            // velocity means the body never dips into the ground and bobs
            // back (the old jitter).
            refreshBodyBox();
            List<ObbContact.Contact> contacts = collectContacts();
            if (!contacts.isEmpty()) {
                grounded = true;
                for (int iter = 0; iter < 3; iter++) {
                    for (ObbContact.Contact c : contacts) {
                        resolveContact(c);
                    }
                }
                correctPenetration(contacts);
            }
            Vec3 step = getDeltaMovement().scale(1.0D / SUBSTEPS);
            setPos(getX() + step.x, getY() + step.y, getZ() + step.z);
            orientation = orientation.integrate(angularVelocity.scale(1.0D / SUBSTEPS));

            // Keep the pose clean after the step (position only).
            refreshBodyBox();
            List<ObbContact.Contact> post = collectContacts();
            if (!post.isEmpty()) {
                grounded = true;
                correctPenetration(post);
            }
        }

        Vec3 v = getDeltaMovement();

        // ground friction: slides decay by material, then static friction sticks
        if (grounded) {
            double slide = 1.0D - Mth.clamp(friction * 0.45D, 0.0D, 0.55D);
            v = v.multiply(slide, 1.0D, slide);
            angularVelocity = angularVelocity.scale(1.0D - Mth.clamp(friction * 0.22D, 0.0D, 0.4D));
            // Full rest: a settled body stops dead — no residual bob, wobble
            // or creep from imperfect manifold convergence. A tilted rest is
            // excluded so the balance-breaker can still topple it over.
            // Tilted bodies reach rest through here: the settle nudge must
            // keep integrating with contacts every tick (never zeroed), and
            // only a body nothing wants to move may sleep. Threshold 8 sits
            // past the nudge's 6-quiet-tick window so it always gets its shot.
            boolean pushed = balanceBreaker();
            if (!pushed && getDeltaMovement().lengthSqr() < STATIC_LINEAR_THRESHOLD * STATIC_LINEAR_THRESHOLD
                    && angularVelocity.lengthSqr() < STATIC_ANGULAR_THRESHOLD * STATIC_ANGULAR_THRESHOLD
                    && massSupported() && !overlapsSolid()) {
                if (++settleTicks >= 8) {
                    sleepNow();
                }
            } else {
                settleTicks = 0;
            }
        }

        if (v.length() > MAX_SPEED) {
            v = v.normalize().scale(MAX_SPEED);
        }
        setDeltaMovement(v);
        if (angularVelocity.length() > MAX_ANGULAR_SPEED) {
            angularVelocity = angularVelocity.normalize().scale(MAX_ANGULAR_SPEED);
        }

        refreshBodyBox();
        syncMotion();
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

    /** Collect hull-vs-block contacts near the body (SAT on each sub-AABB). */
    private List<ObbContact.Contact> collectContacts() {
        List<ObbContact.Contact> out = new ArrayList<>();
        Vec3 pos = position();
        AABB local = body.localBounds();
        Vec3 half = new Vec3((local.maxX - local.minX) * 0.5D, (local.maxY - local.minY) * 0.5D,
                (local.maxZ - local.minZ) * 0.5D);
        AABB box = getBoundingBox().inflate(0.05D);
        int minX = (int) Math.floor(box.minX) - 1, minY = (int) Math.floor(box.minY) - 1, minZ = (int) Math.floor(box.minZ) - 1;
        int maxX = (int) Math.floor(box.maxX) + 1, maxY = (int) Math.floor(box.maxY) + 1, maxZ = (int) Math.floor(box.maxZ) + 1;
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
                    for (AABB sub : shape.toAabbs()) {
                        AABB wb = sub.move(p);
                        if (!wb.intersects(box)) {
                            continue;
                        }
                        ObbContact.Contact c = ObbContact.collide(pos, orientation, half, wb, fr, re);
                        if (c != null) {
                            addContactManifold(out, c, wb, pos, half);
                        }
                    }
                }
            }
        }
        return out;
    }

    /**
     * Face contacts get a small manifold (the support face's corners that sit
     * over the block). A single point contact would spin a face-resting body
     * around that corner; the 4-point manifold is symmetric and stable — and
     * drops to 2 points over a ledge, whose r x J torque tips the body off.
     */
    private void addContactManifold(List<ObbContact.Contact> out, ObbContact.Contact c,
                                    AABB block, Vec3 pos, Vec3 half) {
        Vec3 n = c.normal();
        Vec3[] axes = {
                orientation.rotate(new Vec3(1.0D, 0.0D, 0.0D)),
                orientation.rotate(new Vec3(0.0D, 1.0D, 0.0D)),
                orientation.rotate(new Vec3(0.0D, 0.0D, 1.0D))};
        double[] h = {half.x, half.y, half.z};
        int best = 0;
        double bestDot = -1.0D;
        for (int i = 0; i < 3; i++) {
            double d = Math.abs(n.dot(axes[i]));
            if (d > bestDot) {
                bestDot = d;
                best = i;
            }
        }
        if (bestDot < 0.98D) {
            out.add(c); // edge or corner contact: a single point is correct
            return;
        }
        int i1 = (best + 1) % 3, i2 = (best + 2) % 3;
        double side = Math.signum(n.dot(axes[best]));
        Vec3 faceCenter = pos.subtract(axes[best].scale(side * h[best]));
        int added = 0;
        for (int s1 = -1; s1 <= 1; s1 += 2) {
            for (int s2 = -1; s2 <= 1; s2 += 2) {
                Vec3 point = faceCenter.add(axes[i1].scale(s1 * h[i1])).add(axes[i2].scale(s2 * h[i2]));
                if (block.inflate(0.05D).contains(point)) {
                    out.add(new ObbContact.Contact(n, c.depth(), point, c.friction(), c.restitution()));
                    added++;
                }
            }
        }
        if (added == 0) {
            out.add(c);
        }
    }

    /**
     * Impulse at one contact point: normal impulse (with restitution on fast
     * impacts) plus Coulomb friction, both applied at the point — the r x J
     * torque is what makes bodies roll, topple and settle like rigid bodies.
     */
    private void resolveContact(ObbContact.Contact c) {
        Vec3 pos = position();
        double invMass = 1.0D / Math.max(0.01D, body.totalMass());
        Vec3 r = c.point().subtract(pos);
        Vec3 v = getDeltaMovement();

        Vec3 relV = v.add(angularVelocity.cross(r));
        double vn = relV.dot(c.normal());
        if (vn >= 0.0D) {
            return; // separating
        }
        // Effective mass along the normal at this point, through the full
        // inverse inertia tensor: k = 1/m + (r x n) . I^-1 . (r x n).
        Vec3 rnCross = r.cross(c.normal());
        double kNormal = invMass + rnCross.dot(invIWorld.transform(rnCross));
        double e = (-vn > RESTITUTION_THRESHOLD) ? c.restitution() : 0.0D;
        double jn = -(1.0D + e) * vn / kNormal;
        Vec3 impulse = c.normal().scale(jn);
        v = v.add(impulse.scale(invMass));
        angularVelocity = angularVelocity.add(invIWorld.transform(r.cross(impulse)));

        relV = v.add(angularVelocity.cross(r));
        Vec3 vt = relV.subtract(c.normal().scale(relV.dot(c.normal())));
        double vtLen = vt.length();
        if (vtLen > 1.0E-5D) {
            Vec3 tangent = vt.scale(-1.0D / vtLen);
            Vec3 rtCross = r.cross(tangent);
            double kTangent = invMass + rtCross.dot(invIWorld.transform(rtCross));
            double jt = Math.min(vtLen / kTangent, c.friction() * Math.abs(jn));
            Vec3 fImp = tangent.scale(jt);
            v = v.add(fImp.scale(invMass));
            angularVelocity = angularVelocity.add(invIWorld.transform(r.cross(fImp)));
        }
        setDeltaMovement(v);
    }

    /**
     * Positional correction: once per distinct contact normal with the
     * deepest penetration only (minus slop). Summing per contact over-
     * corrects a 4-point manifold several-fold and the body bobs up and
     * down every tick — the visible jitter this fix must avoid.
     */
    private void correctPenetration(List<ObbContact.Contact> contacts) {
        List<Vec3> normals = new ArrayList<>();
        List<Double> depths = new ArrayList<>();
        for (ObbContact.Contact c : contacts) {
            double depth = c.depth() - PENETRATION_SLOP;
            if (depth <= 0.0D) {
                continue;
            }
            int found = -1;
            for (int i = 0; i < normals.size(); i++) {
                if (normals.get(i).dot(c.normal()) > 0.995D) {
                    found = i;
                    break;
                }
            }
            if (found >= 0) {
                if (depth > depths.get(found)) {
                    depths.set(found, depth);
                }
            } else {
                normals.add(c.normal());
                depths.add(depth);
            }
        }
        if (normals.isEmpty()) {
            return;
        }
        double cx = 0.0D, cy = 0.0D, cz = 0.0D;
        for (int i = 0; i < normals.size(); i++) {
            Vec3 n = normals.get(i);
            double d = depths.get(i) * (depths.get(i) > 0.25D ? 0.6D : CONTACT_CORRECTION);
            cx += n.x * d;
            cy += n.y * d;
            cz += n.z * d;
        }
        setPos(getX() + cx, getY() + cy, getZ() + cz);
    }

    /** Tiny tip toward the stable pose when a body at rest sits in perfect
     *  unstable balance (real solvers break such equilibriums with numerical
     *  noise; without this, a body balanced exactly on a corner stays). */
    private boolean balanceBreaker() {
        boolean quiet = getDeltaMovement().lengthSqr() < 0.01D
                && angularVelocity.lengthSqr() < 0.0036D;
        quietTicks = quiet ? Math.min(quietTicks + 1, 1000) : 0;
        // Guard 1 - sustained lull only. Mid-topple transients (rocks, slides)
        // must never be nudged; nudging them stutters the fall.
        if (quietTicks < 6) {
            return false;
        }
        // Guard 2 - a body whose mass hangs past its support must NEVER be
        // pulled back upright: the contact torque tips it over and it falls.
        if (!massSupported()) {
            return false;
        }
        Quat target = orientation.snappedToGrid();
        Quat dq = target.mul(orientation.conjugate());
        double angle = 2.0D * Math.acos(Math.min(1.0D, Math.abs(dq.w())));
        if (angle < BALANCE_START_ANGLE) {
            return false;
        }
        Vec3 axis = new Vec3(dq.x(), dq.y(), dq.z());
        if (dq.w() < 0.0D) {
            axis = axis.scale(-1.0D);
        }
        if (axis.lengthSqr() < 1.0E-9D) {
            return false;
        }
        axis = axis.normalize();
        // Guard 3 - downhill only: the snapped pose must not raise the centre
        // of mass. Mid-topple poses and load-bearing leans are physics-owned;
        // pulling them home would ring and rattle.
        Vec3 comLocal = body.centerOfMass();
        if (target.rotate(comLocal).subtract(orientation.rotate(comLocal)).y > 0.01D) {
            return false;
        }
        // Guard 4 - already gliding home? Extra push would pile up speed and
        // overshoot into a visible rattle.
        if (angularVelocity.dot(axis) > 0.004D) {
            return false;
        }
        // Tiny capped damped nudge: a slow natural wobble back, never a snap.
        Vec3 w = angularVelocity.scale(0.85D)
                .add(axis.scale(BALANCE_TIP * Math.min(1.0D, angle / 0.35D)));
        double wLen = w.length();
        if (wLen > 0.012D) {
            w = w.scale(0.012D / wLen);
        }
        angularVelocity = w;
        return true;
    }

    /** True when the mass rests over the supporting blocks (small margin).
     *  An overhanging body must never hard-rest — its own contact torque has
     *  to be able to tip it off the edge and fall. */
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
        // The mass is supported while the centre-of-mass column hangs over the
        // support span (tiny margin past the edge). Past that span the body
        // must topple - never frozen, never pulled back upright. The span
        // test works for long hulls whose anchor block sits nowhere near the
        // actual keel supports.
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
     * Safety net only: the contact solver resolves overlaps every substep, so
     * this fires just for pathological burials (a body left deep inside
     * terrain after a punch/tumble) — roll back, lift out, or surface drop.
     */
    private void rescueIfBuried() {
        if (!overlapsSolid()) {
            lastSafePos = position();
            return;
        }
        if (!isEmbedded()) {
            return; // shallow overlap: the solver pushes it out
        }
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
        wake();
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
        tag.putBoolean("asleep", asleep);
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
        this.asleep = tag.getBoolean("asleep");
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
