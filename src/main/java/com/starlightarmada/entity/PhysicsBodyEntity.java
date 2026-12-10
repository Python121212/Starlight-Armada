package com.starlightarmada.entity;

import com.starlightarmada.physics.BlockPhysicsProperties;
import com.starlightarmada.physics.BodyData;
import com.starlightarmada.registry.ModItems;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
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
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * A physics body: an assembled cluster of blocks that falls, floats, slides
 * and can be pushed around as a single rigid-ish object.
 *
 * <p>Physics here is a compact independent implementation (gravity, drag,
 * buoyancy vs. water, per-axis collision response, impulse on hits) — the
 * rigid-body concepts follow the Sable "sub-level" model, but none of its
 * code is used (Sable is PolyForm Shield licensed and relies on native
 * physics engines).</p>
 */
public class PhysicsBodyEntity extends Entity {

    private static final EntityDataAccessor<CompoundTag> DATA_BODY =
            SynchedEntityData.defineId(PhysicsBodyEntity.class, EntityDataSerializers.COMPOUND_TAG);

    // --- tuning constants (per tick, blocks and ticks as units) ---
    private static final double GRAVITY = 0.045D;
    private static final double AIR_DRAG = 0.995D;
    private static final double WATER_DRAG = 0.86D;
    private static final double WATER_BUOYANCY = 0.022D;
    private static final double GROUND_FRICTION = 0.72D;
    private static final double MIN_BOUNCE_SPEED = 0.03D;

    /** Server-side body description; clients parse the synced tag instead. */
    private BodyData body = BodyData.load(new CompoundTag());

    // Client-side render cache, keyed by tag identity.
    private CompoundTag cachedTag;
    private List<BodyData.Entry> renderCache = List.of();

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

    /** True when this body already contains the given anchor-relative position. */
    public boolean containsBlock(BlockPos worldPos) {
        BlockPos anchor = blockPosition();
        return body.contains(worldPos.getX() - anchor.getX(), worldPos.getY() - anchor.getY(), worldPos.getZ() - anchor.getZ());
    }

    /** True when any block of the body is face-adjacent to the given world position. */
    public boolean isAdjacentTo(BlockPos worldPos) {
        BlockPos anchor = blockPosition();
        return body.touches(worldPos.getX() - anchor.getX(), worldPos.getY() - anchor.getY(), worldPos.getZ() - anchor.getZ());
    }

    /**
     * Absorb one block (and optionally other bodies) so that everything acts
     * as a single object afterwards.
     */
    public void absorb(BlockPos worldPos, net.minecraft.world.level.block.state.BlockState state, List<PhysicsBodyEntity> absorbed) {
        BlockPos anchor = blockPosition();
        BodyData merged = body.withBlock(
                worldPos.getX() - anchor.getX(), worldPos.getY() - anchor.getY(), worldPos.getZ() - anchor.getZ(),
                state, level(), worldPos);
        for (PhysicsBodyEntity other : absorbed) {
            if (other == this || other.isRemoved()) {
                continue;
            }
            BlockPos otherAnchor = other.blockPosition();
            merged = merged.union(other.getBody(),
                    new BlockPos(otherAnchor.getX() - anchor.getX(), otherAnchor.getY() - anchor.getY(), otherAnchor.getZ() - anchor.getZ()));
            other.discard();
        }
        setBody(merged);
    }

    /** Turn the body back into static blocks and remove the entity. */
    public void disassemble() {
        if (level().isClientSide) {
            return;
        }
        BlockPos anchor = blockPosition();
        for (BodyData.Entry entry : body.entries()) {
            level().setBlockAndUpdate(anchor.offset(entry.x(), entry.y(), entry.z()), entry.state());
        }
        level().playSound(null, blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS, 0.8F, 0.6F);
        discard();
    }

    // ------------------------------------------------------------------
    // Physics
    // ------------------------------------------------------------------

    @Override
    public void tick() {
        super.tick();
        if (level().isClientSide) {
            return;
        }

        Vec3 velocity = getDeltaMovement();

        // gravity
        velocity = velocity.subtract(0.0D, GRAVITY, 0.0D);

        // buoyancy + drag in water
        if (isInWater()) {
            double density = Math.max(0.05D, body.averageDensity());
            double buoyancy = (BlockPhysicsProperties.WATER_DENSITY - density) * WATER_BUOYANCY;
            velocity = velocity.add(0.0D, buoyancy, 0.0D).scale(WATER_DRAG);
        } else {
            velocity = velocity.scale(AIR_DRAG);
        }

        setDeltaMovement(velocity);

        // collision-aware move, then per-axis response
        Vec3 attempted = velocity;
        Vec3 before = position();
        move(MoverType.SELF, attempted);
        Vec3 actual = position().subtract(before);

        double restitution = Mth.clamp(body.averageRestitution(), 0.0D, 1.0D);
        double vx = velocity.x, vy = velocity.y, vz = velocity.z;
        if (Math.abs(actual.x) < Math.abs(attempted.x) - 1.0E-4D) {
            vx = bounce(vx, restitution);
        }
        if (Math.abs(actual.y) < Math.abs(attempted.y) - 1.0E-4D) {
            vy = bounce(vy, restitution);
        }
        if (Math.abs(actual.z) < Math.abs(attempted.z) - 1.0E-4D) {
            vz = bounce(vz, restitution);
        }
        if (onGround()) {
            vx *= GROUND_FRICTION;
            vz *= GROUND_FRICTION;
        }
        setDeltaMovement(new Vec3(vx, vy, vz));

        refreshBodyBox();
    }

    private static double bounce(double v, double restitution) {
        double bounced = -v * restitution;
        return Math.abs(bounced) < MIN_BOUNCE_SPEED ? 0.0D : bounced;
    }

    /** Keep the bounding box in sync with the block cluster extents. */
    private void refreshBodyBox() {
        if (this.body == null) {
            return;
        }
        AABB local = body.localBounds();
        Vec3 pos = position();
        setBoundingBox(new AABB(
                pos.x + local.minX, pos.y + local.minY, pos.z + local.minZ,
                pos.x + local.maxX, pos.y + local.maxY, pos.z + local.maxZ));
    }

    @Override
    public void setPos(double x, double y, double z) {
        super.setPos(x, y, z);
        refreshBodyBox();
    }

    // ------------------------------------------------------------------
    // Interaction
    // ------------------------------------------------------------------

    /** Punting the body with an attack applies an impulse inversely tied to mass. */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (level().isClientSide) {
            return true;
        }
        Entity attacker = source.getEntity();
        if (attacker instanceof Player player) {
            double strength = 1.25D / Math.max(0.5D, body.totalMass());
            Vec3 push = player.getLookAngle().scale(strength).add(0.0D, strength * 0.35D, 0.0D);
            setDeltaMovement(getDeltaMovement().add(push));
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
                disassemble();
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

    // ------------------------------------------------------------------
    // Sync + persistence
    // ------------------------------------------------------------------

    @Override
    public void defineSynchedData() {
        this.entityData.define(DATA_BODY, new CompoundTag());
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        tag.put("body", body.save());
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        this.body = BodyData.load(tag.getCompound("body"));
        this.entityData.set(DATA_BODY, this.body.save());
        refreshBodyBox();
    }

    /** Convenience used by the assembler item. */
    public void placeAt(BlockPos pos, BodyData data) {
        setPos(pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D);
        setBody(data);
    }

    /** All anchor-relative positions currently occupied, as world positions. */
    public List<BlockPos> worldBlocks() {
        BlockPos anchor = blockPosition();
        List<BlockPos> list = new ArrayList<>(body.size());
        for (BodyData.Entry e : body.entries()) {
            list.add(anchor.offset(e.x(), e.y(), e.z()));
        }
        return list;
    }
}
