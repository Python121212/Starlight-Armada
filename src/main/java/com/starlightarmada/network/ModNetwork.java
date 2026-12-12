package com.starlightarmada.network;

import com.starlightarmada.StarlightArmada;
import com.starlightarmada.block.PhysicsAssemblerBlock;
import com.starlightarmada.entity.PhysicsBodyEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * Client → server packets for the assembler lever GUI and the tap/hold
 * punch-or-mine interaction. There is no other traffic here: body motion
 * sync uses vanilla entity data.
 */
public final class ModNetwork {
    private ModNetwork() {
    }

    private static final String PROTOCOL = "1";

    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(StarlightArmada.MOD_ID, "main"),
            () -> PROTOCOL, PROTOCOL::equals, PROTOCOL::equals);

    /** Lever actions sent by {@link com.starlightarmada.client.AssemblerLeverScreen}. */
    public static final int ACTION_ASSEMBLE = 0;   // block: assemble target + assembler
    public static final int ACTION_ABSORB = 1;     // body: add touching blocks
    public static final int ACTION_DISASSEMBLE = 2; // body: grid-align and convert back

    private static int nextId = 0;

    public static void register() {
        CHANNEL.registerMessage(nextId++, AssemblerActionMessage.class,
                AssemblerActionMessage::encode, AssemblerActionMessage::decode,
                AssemblerActionMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, MiningMessage.class,
                MiningMessage::encode, MiningMessage::decode,
                MiningMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, PunchMessage.class,
                PunchMessage::encode, PunchMessage::decode,
                PunchMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
    }

    public static void sendToServer(Object message) {
        CHANNEL.sendToServer(message);
    }

    // ------------------------------------------------------------------

    public static final class AssemblerActionMessage {
        private final int action;
        private final BlockPos pos;   // for ACTION_ASSEMBLE
        private final int entityId;   // for ACTION_ABSORB / ACTION_DISASSEMBLE

        public AssemblerActionMessage(int action, BlockPos pos, int entityId) {
            this.action = action;
            this.pos = pos;
            this.entityId = entityId;
        }

        static void encode(AssemblerActionMessage msg, FriendlyByteBuf buf) {
            buf.writeVarInt(msg.action);
            buf.writeBlockPos(msg.pos);
            buf.writeVarInt(msg.entityId);
        }

        static AssemblerActionMessage decode(FriendlyByteBuf buf) {
            return new AssemblerActionMessage(buf.readVarInt(), buf.readBlockPos(), buf.readVarInt());
        }

        static void handle(AssemblerActionMessage msg, Supplier<net.minecraftforge.network.NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer sender = ctx.get().getSender();
                if (sender == null) {
                    return;
                }
                Level level = sender.level();
                switch (msg.action) {
                    case ACTION_ASSEMBLE -> {
                        if (sender.distanceToSqr(msg.pos.getX() + 0.5D, msg.pos.getY() + 0.5D, msg.pos.getZ() + 0.5D) < 64.0D
                                && level.getBlockState(msg.pos).getBlock() instanceof PhysicsAssemblerBlock) {
                            PhysicsAssemblerBlock.activate(level, msg.pos);
                        }
                    }
                    case ACTION_ABSORB -> {
                        Entity entity = level.getEntity(msg.entityId);
                        if (entity instanceof PhysicsBodyEntity body && sender.distanceTo(body) < 8.0F) {
                            body.absorbAdjacent(sender);
                        }
                    }
                    case ACTION_DISASSEMBLE -> {
                        Entity entity = level.getEntity(msg.entityId);
                        if (entity instanceof PhysicsBodyEntity body && sender.distanceTo(body) < 8.0F) {
                            body.disassembleWithFeedback(sender);
                        }
                    }
                    default -> {
                    }
                }
            });
            ctx.get().setPacketHandled(true);
        }
    }

    /** Sent every tick while the attack key is held on a physics body. */
    public static final class MiningMessage {
        private final int entityId;
        private final int entryIndex;

        public MiningMessage(int entityId, int entryIndex) {
            this.entityId = entityId;
            this.entryIndex = entryIndex;
        }

        static void encode(MiningMessage msg, FriendlyByteBuf buf) {
            buf.writeVarInt(msg.entityId);
            buf.writeVarInt(msg.entryIndex);
        }

        static MiningMessage decode(FriendlyByteBuf buf) {
            return new MiningMessage(buf.readVarInt(), buf.readVarInt());
        }

        static void handle(MiningMessage msg, Supplier<net.minecraftforge.network.NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer sender = ctx.get().getSender();
                if (sender == null) {
                    return;
                }
                Entity entity = sender.level().getEntity(msg.entityId);
                if (entity instanceof PhysicsBodyEntity body && sender.distanceTo(body) < 8.0F) {
                    body.handleMining(sender, msg.entryIndex, sender.getMainHandItem());
                }
            });
            ctx.get().setPacketHandled(true);
        }
    }

    /** A quick tap: the punch that rolls/shoves the body. */
    public static final class PunchMessage {
        private final int entityId;

        public PunchMessage(int entityId) {
            this.entityId = entityId;
        }

        static void encode(PunchMessage msg, FriendlyByteBuf buf) {
            buf.writeVarInt(msg.entityId);
        }

        static PunchMessage decode(FriendlyByteBuf buf) {
            return new PunchMessage(buf.readVarInt());
        }

        static void handle(PunchMessage msg, Supplier<net.minecraftforge.network.NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer sender = ctx.get().getSender();
                if (sender == null) {
                    return;
                }
                Entity entity = sender.level().getEntity(msg.entityId);
                if (entity instanceof PhysicsBodyEntity body && sender.distanceTo(body) < 8.0F) {
                    body.punchFrom(sender);
                }
            });
            ctx.get().setPacketHandled(true);
        }
    }
}
