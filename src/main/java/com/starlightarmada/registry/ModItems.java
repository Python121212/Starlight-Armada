package com.starlightarmada.registry;

import com.starlightarmada.StarlightArmada;
import com.starlightarmada.item.PhysicsAssemblerItem;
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

    /** Physics Assembler - turns blocks into physics bodies and back. */
    public static final RegistryObject<Item> PHYSICS_ASSEMBLER = ITEMS.register("physics_assembler",
            () -> new PhysicsAssemblerItem(new Item.Properties().stacksTo(1)));

    public static void register(IEventBus modEventBus) {
        ITEMS.register(modEventBus);
    }
}
