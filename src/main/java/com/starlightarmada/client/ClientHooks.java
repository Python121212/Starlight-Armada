package com.starlightarmada.client;

import com.starlightarmada.entity.PhysicsBodyEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;

/**
 * Client-only entry points referenced from common code behind
 * {@code level.isClientSide} guards (never loaded on dedicated servers).
 */
public final class ClientHooks {
    private ClientHooks() {
    }

    /** Lever GUI for a placed assembler block. */
    public static void openBlockLever(BlockPos pos) {
        Minecraft.getInstance().setScreen(new AssemblerLeverScreen(pos));
    }

    /** Lever GUI for a physics body (drag up = add blocks, down = disassemble). */
    public static void openBodyLever(int entityId) {
        Minecraft.getInstance().setScreen(new AssemblerLeverScreen(entityId));
    }

    /** Keep the local player standing on a body (their movement is client-owned). */
    public static void supportLocalRider(PhysicsBodyEntity body) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null) {
            body.supportRider(minecraft.player);
        }
    }
}
