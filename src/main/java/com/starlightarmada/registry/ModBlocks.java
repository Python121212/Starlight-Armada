package com.starlightarmada.registry;

import com.starlightarmada.StarlightArmada;
import com.starlightarmada.block.PhysicsAssemblerBlock;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/**
 * Blocks of Starlight Armada (and their BlockItems).
 */
public final class ModBlocks {
    private ModBlocks() {
    }

    public static final DeferredRegister<Block> BLOCKS =
            DeferredRegister.create(ForgeRegistries.BLOCKS, StarlightArmada.MOD_ID);
    public static final DeferredRegister<Item> BLOCK_ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, StarlightArmada.MOD_ID);

    /** Physics Assembler block — placed on a surface, activates via the lever GUI. */
    public static final RegistryObject<Block> PHYSICS_ASSEMBLER = BLOCKS.register("physics_assembler",
            () -> new PhysicsAssemblerBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.METAL)
                    .strength(3.5F)
                    .sound(SoundType.METAL)
                    .requiresCorrectToolForDrops()));

    /** The Physics Assembler item (places the block). Registry id stays "physics_assembler". */
    public static final RegistryObject<Item> PHYSICS_ASSEMBLER_ITEM = BLOCK_ITEMS.register("physics_assembler",
            () -> new BlockItem(PHYSICS_ASSEMBLER.get(), new Item.Properties().stacksTo(1)));

    public static void register(IEventBus modEventBus) {
        BLOCKS.register(modEventBus);
        BLOCK_ITEMS.register(modEventBus);
    }
}
