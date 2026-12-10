package com.starlightarmada.registry;

import com.starlightarmada.StarlightArmada;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * Blocks of Starlight Armada.
 *
 * <p>Register new blocks here (and their BlockItem in BLOCK_ITEMS), for example:</p>
 * <pre>{@code
 * public static final RegistryObject<Block> EXAMPLE_BLOCK = BLOCKS.register("example_block",
 *         () -> new Block(BlockBehaviour.Properties.of()));
 *
 * public static final RegistryObject<Item> EXAMPLE_BLOCK_ITEM = BLOCK_ITEMS.register("example_block",
 *         () -> new BlockItem(EXAMPLE_BLOCK.get(), new Item.Properties()));
 * }</pre>
 */
public final class ModBlocks {
    private ModBlocks() {
    }

    public static final DeferredRegister<Block> BLOCKS =
            DeferredRegister.create(ForgeRegistries.BLOCKS, StarlightArmada.MOD_ID);
    public static final DeferredRegister<Item> BLOCK_ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, StarlightArmada.MOD_ID);

    public static void register(IEventBus modEventBus) {
        BLOCKS.register(modEventBus);
        BLOCK_ITEMS.register(modEventBus);
    }
}
