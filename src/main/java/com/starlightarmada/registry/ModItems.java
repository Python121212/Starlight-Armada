package com.starlightarmada.registry;

import com.starlightarmada.StarlightArmada;
import net.minecraft.world.item.Item;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * Items of Starlight Armada.
 *
 * <p>Register new items here, for example:</p>
 * <pre>{@code
 * public static final RegistryObject<Item> EXAMPLE_ITEM = ITEMS.register("example_item",
 *         () -> new Item(new Item.Properties()));
 * }</pre>
 */
public final class ModItems {
    private ModItems() {
    }

    public static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, StarlightArmada.MOD_ID);

    public static void register(IEventBus modEventBus) {
        ITEMS.register(modEventBus);
    }
}
