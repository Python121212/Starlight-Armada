package com.starlightarmada;

import com.starlightarmada.command.StarlightArmadaCommand;
import com.starlightarmada.network.ModNetwork;
import com.starlightarmada.physics.PhysicsPropertiesLoader;
import com.starlightarmada.registry.ModBlocks;
import com.starlightarmada.registry.ModCreativeTabs;
import com.starlightarmada.registry.ModEntities;
import com.starlightarmada.registry.ModItems;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.AddReloadListenerEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

/**
 * Starlight Armada - a Minecraft Forge mod for 1.20.1.
 *
 * <p>Long-term goal: build ships and space battleships, travel seamlessly
 * from planets to space, and battle in multiplayer. Current milestone:
 * the Physics Assembler and physics bodies (M1).</p>
 */
@Mod(StarlightArmada.MOD_ID)
public class StarlightArmada {
    public static final String MOD_ID = "starlightarmada";

    public StarlightArmada() {
        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();

        ModItems.register(modEventBus);
        ModBlocks.register(modEventBus);
        ModEntities.register(modEventBus);
        ModCreativeTabs.register(modEventBus);
        ModNetwork.register();

        MinecraftForge.EVENT_BUS.addListener(this::onAddReloadListeners);
        MinecraftForge.EVENT_BUS.addListener(StarlightArmadaCommand::register);
    }

    /** Datapack-driven block physics overrides (data/<ns>/physics_properties/*.json). */
    private void onAddReloadListeners(AddReloadListenerEvent event) {
        event.addListener(new PhysicsPropertiesLoader());
    }
}
