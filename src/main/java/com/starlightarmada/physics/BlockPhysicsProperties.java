package com.starlightarmada.physics;

import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.material.MapColor;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Physical properties of individual blocks (mass, friction, bounciness), used
 * when a block becomes part of a {@link BodyData} physics body.
 *
 * <p>Built-in values follow the official Create Aeronautics / Sable block
 * classification (mass 0.25 / 0.5 / 1.0 / 2.0 / 4.0 / 1000 classes, friction
 * 0.0 ice to 1.65 sticky, restitution 0.5 slime), re-implemented from scratch
 * as our own table — no Sable code is used.</p>
 *
 * <p>Values can be overridden by datapack JSON files in
 * {@code data/<namespace>/physics_properties/*.json}:</p>
 * <pre>{@code
 * {
 *   "selector": "minecraft:ice",       // or "#namespace:tag"
 *   "priority": 100,                   // optional, higher wins
 *   "mass": 0.9,                       // optional
 *   "friction": 0.02,                  // optional
 *   "restitution": 0.2                 // optional
 * }
 * }</pre>
 */
public final class BlockPhysicsProperties {
    /** Density of water in "blocks per cubic block" units; used for buoyancy. */
    public static final double WATER_DENSITY = 1.0D;

    // --- official mass classes ---
    public static final double SUPER_LIGHT = 0.25D;
    public static final double LIGHT = 0.5D;
    public static final double NORMAL = 1.0D;
    public static final double HEAVY = 2.0D;
    public static final double SUPER_HEAVY = 4.0D;

    private static final Set<Block> SUPER_HEAVY_STORAGE = Set.of(
            Blocks.IRON_BLOCK, Blocks.GOLD_BLOCK, Blocks.DIAMOND_BLOCK, Blocks.EMERALD_BLOCK,
            Blocks.NETHERITE_BLOCK, Blocks.LAPIS_BLOCK, Blocks.REDSTONE_BLOCK, Blocks.COAL_BLOCK,
            Blocks.QUARTZ_BLOCK, Blocks.RAW_IRON_BLOCK, Blocks.RAW_GOLD_BLOCK, Blocks.RAW_COPPER_BLOCK);

    private static final Set<Block> STONE_FAMILY = Set.of(
            Blocks.STONE, Blocks.COBBLESTONE, Blocks.MOSSY_COBBLESTONE,
            Blocks.STONE_BRICKS, Blocks.MOSSY_STONE_BRICKS, Blocks.CRACKED_STONE_BRICKS, Blocks.CHISELED_STONE_BRICKS,
            Blocks.SMOOTH_STONE, Blocks.GRANITE, Blocks.POLISHED_GRANITE, Blocks.DIORITE, Blocks.POLISHED_DIORITE,
            Blocks.ANDESITE, Blocks.POLISHED_ANDESITE, Blocks.CALCITE, Blocks.TUFF, Blocks.DRIPSTONE_BLOCK,
            Blocks.DEEPSLATE, Blocks.COBBLED_DEEPSLATE, Blocks.POLISHED_DEEPSLATE,
            Blocks.DEEPSLATE_BRICKS, Blocks.DEEPSLATE_TILES, Blocks.CRACKED_DEEPSLATE_BRICKS, Blocks.CRACKED_DEEPSLATE_TILES,
            Blocks.CHISELED_DEEPSLATE, Blocks.BASALT, Blocks.POLISHED_BASALT, Blocks.SMOOTH_BASALT,
            Blocks.BLACKSTONE, Blocks.POLISHED_BLACKSTONE, Blocks.GILDED_BLACKSTONE,
            Blocks.POLISHED_BLACKSTONE_BRICKS, Blocks.CRACKED_POLISHED_BLACKSTONE_BRICKS, Blocks.CHISELED_POLISHED_BLACKSTONE,
            Blocks.OBSIDIAN, Blocks.CRYING_OBSIDIAN,
            Blocks.SANDSTONE, Blocks.CUT_SANDSTONE, Blocks.CHISELED_SANDSTONE, Blocks.SMOOTH_SANDSTONE,
            Blocks.RED_SANDSTONE, Blocks.CUT_RED_SANDSTONE, Blocks.CHISELED_RED_SANDSTONE, Blocks.SMOOTH_RED_SANDSTONE,
            Blocks.BRICKS, Blocks.PRISMARINE, Blocks.PRISMARINE_BRICKS, Blocks.DARK_PRISMARINE,
            Blocks.NETHER_BRICKS, Blocks.RED_NETHER_BRICKS, Blocks.END_STONE_BRICKS, Blocks.QUARTZ_BRICKS,
            Blocks.PURPUR_BLOCK, Blocks.PURPUR_PILLAR);

    /** One data-driven override loaded from a datapack JSON file. */
    public record Override(int priority, boolean tag, ResourceLocation target,
                           Double mass, Double friction, Double restitution) {
        public boolean matches(BlockState state) {
            if (tag) {
                return state.is(TagKey.create(Registries.BLOCK, target));
            }
            Block block = ForgeRegistries.BLOCKS.getValue(target);
            return block != null && state.getBlock() == block;
        }
    }

    private static volatile List<Override> overrides = List.of();
    private static volatile List<Override> runtime = List.of();

    private BlockPhysicsProperties() {
    }

    /** Called by the datapack reload listener. */
    public static void applyOverrides(List<Override> loaded) {
        List<Override> sorted = new ArrayList<>(loaded);
        sorted.sort(Comparator.comparingInt(Override::priority));
        overrides = List.copyOf(sorted);
    }

    /** Debug command: add an override at runtime (wins over datapack values). */
    public static void addRuntimeOverride(Override o) {
        List<Override> next = new ArrayList<>(runtime);
        next.add(o);
        runtime = List.copyOf(next);
    }

    /** Debug command: drop all runtime overrides. */
    public static void clearRuntimeOverrides() {
        runtime = List.of();
    }

    private static Double lookup(BlockState state, java.util.function.Function<Override, Double> get) {
        Double v = null;
        for (Override o : overrides) {
            Double value = get.apply(o);
            if (value != null && o.matches(state)) {
                v = value;
            }
        }
        for (Override o : runtime) {
            Double value = get.apply(o);
            if (value != null && o.matches(state)) {
                v = value;
            }
        }
        return v;
    }

    // ------------------------------------------------------------------
    // Public lookups
    // ------------------------------------------------------------------

    /** Mass of one cubic block (1.0 = the official "normal" class). */
    public static double massOf(BlockState state, BlockGetter level, net.minecraft.core.BlockPos pos) {
        Double v = lookup(state, Override::mass);
        return v != null ? v : builtinMass(state, level, pos);
    }

    /** Surface friction (0 = frictionless ice, 1.65 = sticky, 1.0 = standard). */
    public static double frictionOf(BlockState state, BlockGetter level, net.minecraft.core.BlockPos pos) {
        Double v = lookup(state, Override::friction);
        return v != null ? v : builtinFriction(state);
    }

    /** Restitution (bounciness), 0..1. */
    public static double restitutionOf(BlockState state, BlockGetter level, net.minecraft.core.BlockPos pos) {
        Double v = lookup(state, Override::restitution);
        return v != null ? v : builtinRestitution(state);
    }

    // ------------------------------------------------------------------
    // Built-in classification (official values)
    // ------------------------------------------------------------------

    private static double builtinMass(BlockState state, BlockGetter level, net.minecraft.core.BlockPos pos) {
        Block block = state.getBlock();
        if (block == Blocks.BEDROCK) {
            return 1000.0D;
        }
        if (state.is(BlockTags.ANVIL) || SUPER_HEAVY_STORAGE.contains(block)) {
            return SUPER_HEAVY;
        }
        if (isThin(state)) {
            return SUPER_LIGHT;
        }
        if (state.is(BlockTags.WOOL) || state.is(BlockTags.LEAVES) || state.is(BlockTags.SAPLINGS)) {
            return SUPER_LIGHT;
        }
        if (state.is(BlockTags.WOODEN_SLABS) || state.is(BlockTags.WOODEN_STAIRS)) {
            return SUPER_LIGHT;
        }
        if (state.is(BlockTags.SLABS) || state.is(BlockTags.STAIRS)) {
            return builtinMaterialMass(state, level, pos) * 0.5D;
        }
        if (state.is(BlockTags.PLANKS) || state.is(BlockTags.LOGS) || state.is(BlockTags.BAMBOO_BLOCKS)
                || block == Blocks.CHEST || block == Blocks.TRAPPED_CHEST || block == Blocks.BARREL
                || block == Blocks.CRAFTING_TABLE) {
            return LIGHT;
        }
        // official "removed from super heavy" quirks
        if (block == Blocks.COPPER_BLOCK || block == Blocks.SLIME_BLOCK || block == Blocks.BONE_BLOCK) {
            return NORMAL;
        }
        return builtinMaterialMass(state, level, pos);
    }

    private static double builtinMaterialMass(BlockState state, BlockGetter level, net.minecraft.core.BlockPos pos) {
        if (STONE_FAMILY.contains(state.getBlock())) {
            return HEAVY;
        }
        MapColor color = state.getMapColor(level, pos);
        if (color == MapColor.WOOD) {
            return LIGHT;
        }
        if (color == MapColor.STONE) {
            return HEAVY;
        }
        if (color == MapColor.METAL) {
            return SUPER_HEAVY;
        }
        if (color == MapColor.SAND) {
            return 1.25D;
        }
        return NORMAL;
    }

    private static boolean isThin(BlockState state) {
        Block block = state.getBlock();
        return block instanceof net.minecraft.world.level.block.CrossCollisionBlock
                || block instanceof net.minecraft.world.level.block.DoorBlock
                || block instanceof net.minecraft.world.level.block.TrapDoorBlock
                || block instanceof net.minecraft.world.level.block.FenceBlock
                || block instanceof net.minecraft.world.level.block.FenceGateBlock
                || block instanceof net.minecraft.world.level.block.CarpetBlock
                || block instanceof net.minecraft.world.level.block.CandleBlock
                || block instanceof net.minecraft.world.level.block.ButtonBlock
                || block instanceof net.minecraft.world.level.block.PressurePlateBlock
                || block instanceof net.minecraft.world.level.block.LadderBlock
                || block instanceof net.minecraft.world.level.block.ChainBlock
                || block instanceof net.minecraft.world.level.block.LanternBlock
                || block instanceof net.minecraft.world.level.block.FlowerPotBlock
                || block instanceof net.minecraft.world.level.block.EndRodBlock
                || block instanceof net.minecraft.world.level.block.LightningRodBlock
                || block instanceof net.minecraft.world.level.block.DiodeBlock
                || block instanceof net.minecraft.world.level.block.CocoaBlock
                || block instanceof net.minecraft.world.level.block.SeaPickleBlock
                || block instanceof net.minecraft.world.level.block.BigDripleafBlock
                || block instanceof net.minecraft.world.level.block.TurtleEggBlock
                || block == Blocks.MOSS_CARPET || block == Blocks.LILY_PAD
                || block == Blocks.SNOW || block == Blocks.BAMBOO;
    }

    private static double builtinFriction(BlockState state) {
        Block block = state.getBlock();
        if (state.is(BlockTags.ICE)) {
            return 0.0D;
        }
        if (block == Blocks.GRINDSTONE) {
            return 0.05D;
        }
        if (block == Blocks.MUD) {
            return 0.25D;
        }
        if (block == Blocks.SOUL_SAND || block == Blocks.SOUL_SOIL
                || block == Blocks.HONEY_BLOCK || block == Blocks.CACTUS) {
            return 1.65D;
        }
        return 1.0D;
    }

    private static double builtinRestitution(BlockState state) {
        return state.getBlock() == Blocks.SLIME_BLOCK ? 0.5D : 0.0D;
    }

    /** Debug helper: serialize a property (used by tests/tools). */
    public static String describe(BlockState state) {
        StringBuilder sb = new StringBuilder();
        for (Property<?> property : state.getBlock().getStateDefinition().getProperties()) {
            sb.append(property.getName()).append('=').append(state.getValue(property)).append(' ');
        }
        return sb.toString().trim();
    }
}
