package com.starlightarmada.registry;

import com.starlightarmada.StarlightArmada;
import com.starlightarmada.entity.PhysicsBodyEntity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/** Entity types of Starlight Armada. */
public final class ModEntities {
    private ModEntities() {
    }

    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, StarlightArmada.MOD_ID);

    public static final RegistryObject<EntityType<PhysicsBodyEntity>> PHYSICS_BODY =
            ENTITY_TYPES.register("physics_body", () -> EntityType.Builder.of(PhysicsBodyEntity::new, MobCategory.MISC)
                    .sized(0.5F, 0.5F)
                    .clientTrackingRange(10)
                    .updateInterval(1)
                    .build("physics_body"));

    public static void register(IEventBus modEventBus) {
        ENTITY_TYPES.register(modEventBus);
    }
}
