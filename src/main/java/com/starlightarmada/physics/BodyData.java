package com.starlightarmada.physics;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Immutable description of a physics body: a set of blocks with integer
 * offsets relative to an anchor block, plus derived mass properties.
 *
 * <p>The anchor is the block the body was first created from; the entity
 * position always represents the anchor block's center. Independent
 * implementation (clean-room) — design concepts inspired by Sable
 * "sub-levels" and Create Aeronautics physics blocks.</p>
 */
public final class BodyData {

    /** One block inside the body. Offsets are relative to the anchor block. */
    public record Entry(int x, int y, int z, BlockState state, double mass, double restitution) {
        public BlockPos offset() {
            return new BlockPos(x, y, z);
        }
    }

    private final List<Entry> entries;
    private final double totalMass;
    private final double avgRestitution;
    /** Center of mass in anchor-block-center coordinates. */
    private final Vec3 centerOfMass;
    /** Bounds in anchor-block-center coordinates (entity-relative). */
    private final AABB localBounds;

    private BodyData(List<Entry> entries) {
        this.entries = List.copyOf(entries);
        double mass = 0.0D;
        double rest = 0.0D;
        double cx = 0.0D, cy = 0.0D, cz = 0.0D;
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (Entry e : this.entries) {
            mass += e.mass();
            rest += e.restitution() * e.mass();
            cx += e.mass() * (e.x() + 0.5D);
            cy += e.mass() * (e.y() + 0.5D);
            cz += e.mass() * (e.z() + 0.5D);
            minX = Math.min(minX, e.x());
            minY = Math.min(minY, e.y());
            minZ = Math.min(minZ, e.z());
            maxX = Math.max(maxX, e.x());
            maxY = Math.max(maxY, e.y());
            maxZ = Math.max(maxZ, e.z());
        }
        if (mass <= 0.0D) {
            mass = 1.0D;
        }
        this.totalMass = mass;
        this.avgRestitution = rest / mass;
        this.centerOfMass = this.entries.isEmpty() ? Vec3.ZERO : new Vec3(cx / mass, cy / mass, cz / mass);
        this.localBounds = this.entries.isEmpty()
                ? new AABB(-0.5D, -0.5D, -0.5D, 0.5D, 0.5D, 0.5D)
                : new AABB(minX - 0.5D, minY - 0.5D, minZ - 0.5D,
                        maxX + 0.5D, maxY + 0.5D, maxZ + 0.5D);
    }

    /** A body made of a single block. */
    public static BodyData single(BlockState state, BlockGetter level, BlockPos pos) {
        return new BodyData(List.of(new Entry(0, 0, 0, state,
                BlockPhysicsProperties.massOf(state, level, pos),
                BlockPhysicsProperties.restitutionOf(state, level, pos))));
    }

    /** Union of this body with {@code other}, whose offsets are shifted by {@code shift}. */
    public BodyData union(BodyData other, BlockPos shift) {
        List<Entry> merged = new ArrayList<>(this.entries);
        for (Entry e : other.entries) {
            merged.add(new Entry(e.x() + shift.getX(), e.y() + shift.getY(), e.z() + shift.getZ(),
                    e.state(), e.mass(), e.restitution()));
        }
        return new BodyData(merged);
    }

    /** Union of this body with one extra block at an anchor-relative offset. */
    public BodyData withBlock(int x, int y, int z, BlockState state, BlockGetter level, BlockPos worldPos) {
        List<Entry> merged = new ArrayList<>(this.entries);
        merged.add(new Entry(x, y, z, state,
                BlockPhysicsProperties.massOf(state, level, worldPos),
                BlockPhysicsProperties.restitutionOf(state, level, worldPos)));
        return new BodyData(merged);
    }

    /** True when any block of this body is face-adjacent to (or at) the anchor-relative position. */
    public boolean touches(int x, int y, int z) {
        for (Entry e : entries) {
            int dx = Math.abs(e.x() - x);
            int dy = Math.abs(e.y() - y);
            int dz = Math.abs(e.z() - z);
            if (dx + dy + dz <= 1) {
                return true;
            }
        }
        return false;
    }

    public boolean contains(int x, int y, int z) {
        for (Entry e : entries) {
            if (e.x() == x && e.y() == y && e.z() == z) {
                return true;
            }
        }
        return false;
    }

    public List<Entry> entries() {
        return entries;
    }

    public int size() {
        return entries.size();
    }

    public double totalMass() {
        return totalMass;
    }

    /** Average density (mass per cubic block), used for buoyancy. */
    public double averageDensity() {
        return totalMass / Math.max(1, entries.size());
    }

    public double averageRestitution() {
        return avgRestitution;
    }

    public Vec3 centerOfMass() {
        return centerOfMass;
    }

    public AABB localBounds() {
        return localBounds;
    }

    // ------------------------------------------------------------------
    // Serialization (shared by save data and network sync)
    // ------------------------------------------------------------------

    public CompoundTag save() {
        ListTag blocks = new ListTag();
        for (Entry e : entries) {
            CompoundTag tag = new CompoundTag();
            tag.putInt("x", e.x());
            tag.putInt("y", e.y());
            tag.putInt("z", e.z());
            tag.putString("block", ForgeRegistries.BLOCKS.getKey(e.state().getBlock()).toString());
            tag.putDouble("mass", e.mass());
            tag.putDouble("rest", e.restitution());
            CompoundTag props = new CompoundTag();
            for (Property<?> property : e.state().getBlock().getStateDefinition().getProperties()) {
                props.putString(property.getName(), String.valueOf(e.state().getValue(property)));
            }
            tag.put("props", props);
            blocks.add(tag);
        }
        CompoundTag tag = new CompoundTag();
        tag.put("blocks", blocks);
        return tag;
    }

    public static BodyData load(CompoundTag tag) {
        ListTag blocks = tag.getList("blocks", Tag.TAG_COMPOUND);
        List<Entry> entries = new ArrayList<>(blocks.size());
        for (int i = 0; i < blocks.size(); i++) {
            CompoundTag blockTag = blocks.getCompound(i);
            Block block = ForgeRegistries.BLOCKS.getValue(new ResourceLocation(blockTag.getString("block")));
            if (block == null) {
                continue;
            }
            BlockState state = block.defaultBlockState();
            CompoundTag props = blockTag.getCompound("props");
            for (String name : props.getAllKeys()) {
                Property<?> property = block.getStateDefinition().getProperty(name);
                if (property != null) {
                    state = apply(state, property, props.getString(name));
                }
            }
            entries.add(new Entry(blockTag.getInt("x"), blockTag.getInt("y"), blockTag.getInt("z"),
                    state, blockTag.getDouble("mass"), blockTag.getDouble("rest")));
        }
        return new BodyData(entries);
    }

    private static <T extends Comparable<T>> BlockState apply(BlockState state, Property<T> property, String name) {
        Optional<T> value = property.getValue(name);
        return value.map(t -> state.setValue(property, t)).orElse(state);
    }

    /** Convenience: turn a collection of anchor-relative entries into a body. */
    public static BodyData of(Collection<Entry> entries) {
        return new BodyData(new ArrayList<>(entries));
    }

    /** Anchor block position of a body given the entity position (anchor center). */
    public static BlockPos anchorOf(Vec3 entityPos) {
        return new BlockPos(Mth.floor(entityPos.x), Mth.floor(entityPos.y), Mth.floor(entityPos.z));
    }
}
