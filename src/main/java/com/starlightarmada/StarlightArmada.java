package com.starlightarmada;

import com.starlightarmada.registry.ModBlocks;
import com.starlightarmada.registry.ModCreativeTabs;
import com.starlightarmada.registry.ModItems;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

/**
 * Starlight Armada - a starlight-themed Minecraft Forge mod for 1.20.1.
 */
@Mod(StarlightArmada.MOD_ID)
public class StarlightArmada {
    public static final String MOD_ID = "starlightarmada";

    public StarlightArmada() {
        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();

        ModItems.register(modEventBus);
        ModBlocks.register(modEventBus);
        ModCreativeTabs.register(modEventBus);
    }
}
