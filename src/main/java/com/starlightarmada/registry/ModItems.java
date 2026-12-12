package com.starlightarmada.registry;

import com.starlightarmada.StarlightArmada;
import net.minecraft.world.item.Item;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/** Items of Starlight Armada. */
public final class ModItems {
    private ModItems() {
    }

    public static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, StarlightArmada.MOD_ID);

    /**
     * Physics Assembler — now a {@link net.minecraft.world.item.BlockItem} for
     * {@code ModBlocks.PHYSICS_ASSEMBLER}; the item places the block and the
     * block's lever GUI does the assembling/disassembling.
     */
    public static final RegistryObject<Item> PHYSICS_ASSEMBLER = ModBlocks.PHYSICS_ASSEMBLER_ITEM;

    public static void register(IEventBus modEventBus) {
        ITEMS.register(modEventBus);
    }
}
