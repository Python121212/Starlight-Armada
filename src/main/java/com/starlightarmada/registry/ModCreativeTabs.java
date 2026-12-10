package com.starlightarmada.registry;

import com.starlightarmada.StarlightArmada;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.RegistryObject;

/** Creative mode tab of Starlight Armada. */
public final class ModCreativeTabs {
    private ModCreativeTabs() {
    }

    public static final DeferredRegister<CreativeModeTab> CREATIVE_MODE_TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, StarlightArmada.MOD_ID);

    public static final RegistryObject<CreativeModeTab> STARLIGHT_ARMADA_TAB =
            CREATIVE_MODE_TABS.register("starlight_armada_tab", () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup.starlightarmada"))
                    .icon(() -> new ItemStack(ModItems.STARLIGHT_SHARD.get()))
                    .displayItems((parameters, output) -> {
                        output.accept(ModItems.STARLIGHT_SHARD.get());
                        output.accept(ModBlocks.STARLIGHT_ORE_ITEM.get());
                        output.accept(ModBlocks.STARLIGHT_BLOCK_ITEM.get());
                    })
                    .withTabsAfter(CreativeModeTabs.INGREDIENTS)
                    .build());

    public static void register(IEventBus modEventBus) {
        CREATIVE_MODE_TABS.register(modEventBus);
    }
}
