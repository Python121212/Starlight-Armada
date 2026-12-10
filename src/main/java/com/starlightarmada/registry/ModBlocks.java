package com.starlightarmada.registry;

import com.starlightarmada.StarlightArmada;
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

/** Blocks of Starlight Armada. */
public final class ModBlocks {
    private ModBlocks() {
    }

    public static final DeferredRegister<Block> BLOCKS =
            DeferredRegister.create(ForgeRegistries.BLOCKS, StarlightArmada.MOD_ID);
    public static final DeferredRegister<Item> BLOCK_ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, StarlightArmada.MOD_ID);

    public static final RegistryObject<Block> STARLIGHT_ORE = BLOCKS.register("starlight_ore",
            () -> new Block(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.STONE)
                    .strength(3.0F, 3.0F)
                    .requiresCorrectToolForDrops()
                    .sound(SoundType.STONE)
                    .lightLevel(state -> 7)));

    public static final RegistryObject<Block> STARLIGHT_BLOCK = BLOCKS.register("starlight_block",
            () -> new Block(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_LIGHT_BLUE)
                    .strength(4.0F, 6.0F)
                    .requiresCorrectToolForDrops()
                    .sound(SoundType.METAL)
                    .lightLevel(state -> 9)));

    public static final RegistryObject<Item> STARLIGHT_ORE_ITEM = BLOCK_ITEMS.register("starlight_ore",
            () -> new BlockItem(STARLIGHT_ORE.get(), new Item.Properties()));
    public static final RegistryObject<Item> STARLIGHT_BLOCK_ITEM = BLOCK_ITEMS.register("starlight_block",
            () -> new BlockItem(STARLIGHT_BLOCK.get(), new Item.Properties()));

    public static void register(IEventBus modEventBus) {
        BLOCKS.register(modEventBus);
        BLOCK_ITEMS.register(modEventBus);
    }
}
