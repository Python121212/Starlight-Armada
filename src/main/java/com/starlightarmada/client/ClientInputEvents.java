package com.starlightarmada.client;

import com.starlightarmada.StarlightArmada;
import com.starlightarmada.entity.PhysicsBodyEntity;
import com.starlightarmada.network.ModNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Tap = punch (a plain vanilla attack — PhysicsBodyEntity.hurt() does the
 * shove/combo, untouched and reliable on every input device), hold = mine the
 * targeted block of a physics body. The two coexist: holding simply starts
 * mining after a short grace period, and the hold's initial punch is the
 * natural shove. Vanilla input is never intercepted or cancelled.
 */
@Mod.EventBusSubscriber(modid = StarlightArmada.MOD_ID, value = Dist.CLIENT)
public final class ClientInputEvents {

    /** Attack held this long (on a body) starts mining; shorter = punch only. */
    private static final int HOLD_TICKS = 8;

    private static int heldTicks;
    private static int heldBodyId = -1;

    private ClientInputEvents() {
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level == null) {
            heldTicks = 0;
            heldBodyId = -1;
            return;
        }
        if (!minecraft.options.keyAttack.isDown()) {
            heldTicks = 0;
            heldBodyId = -1;
            return;
        }
        if (!(minecraft.hitResult instanceof EntityHitResult hit)
                || !(hit.getEntity() instanceof PhysicsBodyEntity body)) {
            heldTicks = 0;
            heldBodyId = -1;
            return;
        }
        if (heldBodyId != body.getId()) {
            heldBodyId = body.getId();
            heldTicks = 0;
        }
        heldTicks++;
        if (heldTicks < HOLD_TICKS) {
            return;
        }
        if ((heldTicks & 3) == 0) {
            minecraft.player.swing(InteractionHand.MAIN_HAND);
        }
        int index = body.pickEntry(minecraft.player.getEyePosition(1.0F), minecraft.player.getLookAngle());
        if (index >= 0) {
            ModNetwork.sendToServer(new ModNetwork.MiningMessage(body.getId(), index));
        }
    }
}
