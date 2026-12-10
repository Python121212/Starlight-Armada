package com.starlightarmada.physics;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;

/**
 * Physical properties of individual blocks (mass, bounciness), used when a
 * block becomes part of a {@link BodyData} physics body.
 *
 * <p>Design is inspired by the data-driven "physics block properties" idea
 * from the Sable mod, but this is an independent implementation. Values are
 * keyed off the block's map color as a simple material heuristic.</p>
 */
public final class BlockPhysicsProperties {
    /** Density of water in "blocks per cubic block" units; used for buoyancy. */
    public static final double WATER_DENSITY = 1.0D;

    private BlockPhysicsProperties() {
    }

    /** Mass of one cubic block, in arbitrary units (1.0 = a light block). */
    public static double massOf(BlockState state, net.minecraft.world.level.BlockGetter level, net.minecraft.core.BlockPos pos) {
        MapColor color = state.getMapColor(level, pos);
        if (color == MapColor.WOOD) return 0.6D;
        if (color == MapColor.PLANT || color == MapColor.GRASS) return 0.35D;
        if (color == MapColor.STONE) return 2.4D;
        if (color == MapColor.METAL) return 3.2D;
        if (color == MapColor.ICE) return 0.9D;
        if (color == MapColor.SAND) return 1.4D;
        if (color == MapColor.QUARTZ) return 1.8D;
        return 1.2D;
    }

    /** Restitution (bounciness) of one cubic block, 0..1. */
    public static double restitutionOf(BlockState state, net.minecraft.world.level.BlockGetter level, net.minecraft.core.BlockPos pos) {
        MapColor color = state.getMapColor(level, pos);
        if (color == MapColor.METAL) return 0.3D;
        if (color == MapColor.WOOD) return 0.25D;
        return 0.15D;
    }

    /** Surface friction of one cubic block, 0..1 (higher grips more, ice is slippery). */
    public static double frictionOf(BlockState state, net.minecraft.world.level.BlockGetter level, net.minecraft.core.BlockPos pos) {
        MapColor color = state.getMapColor(level, pos);
        if (color == MapColor.ICE) return 0.12D;
        if (color == MapColor.METAL) return 0.35D;
        if (color == MapColor.SAND) return 0.75D;
        if (color == MapColor.STONE || color == MapColor.QUARTZ) return 0.7D;
        return 0.55D;
    }
}
