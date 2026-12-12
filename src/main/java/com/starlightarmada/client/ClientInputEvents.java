package com.starlightarmada.client;

import com.starlightarmada.StarlightArmada;
import com.starlightarmada.entity.PhysicsBodyEntity;
import com.starlightarmada.network.ModNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Tap = punch (the shove/combo), hold = mine the targeted block of a physics
 * body. The default attack is intercepted only when the crosshair is on a
 * body — everywhere else vanilla attack/mining is untouched.
 */
@Mod.EventBusSubscriber(modid = StarlightArmada.MOD_ID, value = Dist.CLIENT)
public final class ClientInputEvents {

    /** A press shorter than this punches; a longer hold mines. */
    private static final int TAP_TICKS = 8;

    private static boolean intercepted;
    private static int pressedBodyId = -1;
    private static int heldTicks;

    private ClientInputEvents() {
    }

    @SubscribeEvent
    public static void onClickInput(InputEvent.InteractionKeyMappingTriggered event) {
        if (!event.isAttack()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (!(minecraft.hitResult instanceof EntityHitResult hit)) {
            return;
        }
        if (!(hit.getEntity() instanceof PhysicsBodyEntity)) {
            return;
        }
        event.setCanceled(true);
        intercepted = true;
        pressedBodyId = hit.getEntity().getId();
        heldTicks = 0;
        if (minecraft.player != null) {
            minecraft.player.swing(InteractionHand.MAIN_HAND);
        }
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !intercepted) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level == null) {
            intercepted = false;
            return;
        }
        if (!minecraft.options.keyAttack.isDown()) {
            // Released: a quick tap punches, a completed hold just mined.
            if (heldTicks < TAP_TICKS && pressedBodyId != -1) {
                ModNetwork.sendToServer(new ModNetwork.PunchMessage(pressedBodyId));
            }
            intercepted = false;
            pressedBodyId = -1;
            heldTicks = 0;
            return;
        }
        heldTicks++;
        if (heldTicks < TAP_TICKS || pressedBodyId == -1) {
            return;
        }
        if ((heldTicks & 3) == 0) {
            minecraft.player.swing(InteractionHand.MAIN_HAND);
        }
        Entity entity = minecraft.level.getEntity(pressedBodyId);
        if (entity instanceof PhysicsBodyEntity body) {
            int index = body.pickEntry(minecraft.player.getEyePosition(1.0F), minecraft.player.getLookAngle());
            if (index >= 0) {
                ModNetwork.sendToServer(new ModNetwork.MiningMessage(pressedBodyId, index));
            }
        }
    }
}
