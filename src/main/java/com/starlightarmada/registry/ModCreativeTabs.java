package com.starlightarmada.registry;

import com.starlightarmada.StarlightArmada;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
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
                    .icon(() -> new ItemStack(ModItems.PHYSICS_ASSEMBLER.get()))
                    .displayItems((parameters, output) -> output.accept(ModItems.PHYSICS_ASSEMBLER.get()))
                    // NOTE: no withTabsBefore/After on purpose. Forge's tab sorter chains the
                    // last vanilla tab to the first mod tab, so an ordering constraint on the
                    // first mod tab closes a cycle and crashes at startup (CyclePresentException).
                    // Without a constraint the tab is appended after the vanilla tabs anyway.
                    .build());

    public static void register(IEventBus modEventBus) {
        CREATIVE_MODE_TABS.register(modEventBus);
    }
}
