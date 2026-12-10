package com.starlightarmada.client;

import com.starlightarmada.StarlightArmada;
import com.starlightarmada.registry.ModEntities;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Client-only setup: entity renderers. Never loaded on dedicated servers. */
@Mod.EventBusSubscriber(modid = StarlightArmada.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class ClientSetup {
    private ClientSetup() {
    }

    @SubscribeEvent
    public static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(ModEntities.PHYSICS_BODY.get(), PhysicsBodyRenderer::new);
    }
}
