package com.starlightarmada.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.starlightarmada.entity.PhysicsBodyEntity;
import com.starlightarmada.physics.BlockPhysicsProperties;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.Comparator;
import java.util.List;

/**
 * Debug commands for when physics misbehaves ({@code /starlightarmada},
 * alias {@code /sarm}).
 *
 * <ul>
 *   <li>{@code info} — nearest body stats (mass, motion, spin)</li>
 *   <li>{@code freeze} — stop the nearest body's motion</li>
 *   <li>{@code reset} — stand the nearest body upright and stop it</li>
 *   <li>{@code remove} — delete the nearest body</li>
 *   <li>{@code restore} — force-disassemble even when blocked</li>
 *   <li>{@code props <mass|friction|restitution> <block|#tag> <value>} —
 *       runtime property override (handy for tuning)</li>
 *   <li>{@code clearprops} — drop runtime overrides</li>
 *   <li>{@code reload} — reload datapack physics property JSONs</li>
 * </ul>
 */
public final class StarlightArmadaCommand {

    private static final double SEARCH_RADIUS = 16.0D;

    private StarlightArmadaCommand() {
    }

    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(build("starlightarmada"));
        event.getDispatcher().register(build("sarm"));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> build(String name) {
        return Commands.literal(name)
                .then(Commands.literal("info")
                        .executes(ctx -> info(ctx.getSource())))
                .then(Commands.literal("freeze")
                        .requires(s -> s.hasPermission(2))
                        .executes(ctx -> freeze(ctx.getSource())))
                .then(Commands.literal("reset")
                        .requires(s -> s.hasPermission(2))
                        .executes(ctx -> reset(ctx.getSource())))
                .then(Commands.literal("remove")
                        .requires(s -> s.hasPermission(2))
                        .executes(ctx -> remove(ctx.getSource())))
                .then(Commands.literal("restore")
                        .requires(s -> s.hasPermission(2))
                        .executes(ctx -> restore(ctx.getSource())))
                .then(Commands.literal("props")
                        .requires(s -> s.hasPermission(2))
                        .then(prop("mass", 0.0D, Double.MAX_VALUE))
                        .then(prop("friction", 0.0D, 10.0D))
                        .then(prop("restitution", 0.0D, 1.0D)))
                .then(Commands.literal("clearprops")
                        .requires(s -> s.hasPermission(2))
                        .executes(ctx -> clearProps(ctx.getSource())))
                .then(Commands.literal("reload")
                        .requires(s -> s.hasPermission(2))
                        .executes(ctx -> reload(ctx.getSource())));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> prop(String key, double min, double max) {
        return Commands.literal(key)
                .then(Commands.argument("selector", StringArgumentType.word())
                        .then(Commands.argument("value", DoubleArgumentType.doubleArg(min, max))
                                .executes(ctx -> setProp(ctx.getSource(), key,
                                        StringArgumentType.getString(ctx, "selector"),
                                        DoubleArgumentType.getDouble(ctx, "value")))));
    }

    // ------------------------------------------------------------------
    // Implementations
    // ------------------------------------------------------------------

    private static PhysicsBodyEntity nearest(CommandSourceStack source) {
        Vec3 pos = source.getPosition();
        AABB box = new AABB(pos, pos).inflate(SEARCH_RADIUS);
        List<PhysicsBodyEntity> bodies = source.getLevel().getEntitiesOfClass(PhysicsBodyEntity.class, box);
        return bodies.stream().min(Comparator.comparingDouble(b -> b.distanceToSqr(pos))).orElse(null);
    }

    private static int info(CommandSourceStack source) {
        PhysicsBodyEntity body = nearest(source);
        if (body == null) {
            source.sendFailure(Component.literal("No physics body within " + (int) SEARCH_RADIUS + " blocks."));
            return 0;
        }
        Vec3 p = body.position();
        Vec3 v = body.getDeltaMovement();
        Vec3 w = body.getAngularVelocity();
        source.sendSuccess(() -> Component.literal(String.format(
                "Body at %.1f %.1f %.1f: blocks=%d mass=%.2f", p.x, p.y, p.z,
                body.getBody().size(), body.getBody().totalMass())), false);
        source.sendSuccess(() -> Component.literal(String.format(
                "velocity=(%.3f %.3f %.3f) spin=(%.3f %.3f %.3f)",
                v.x, v.y, v.z, w.x, w.y, w.z)), false);
        return 1;
    }

    private static int freeze(CommandSourceStack source) {
        PhysicsBodyEntity body = nearest(source);
        if (body == null) {
            source.sendFailure(Component.literal("No physics body within " + (int) SEARCH_RADIUS + " blocks."));
            return 0;
        }
        body.clearMotion();
        source.sendSuccess(() -> Component.literal("Body motion stopped."), true);
        return 1;
    }

    private static int reset(CommandSourceStack source) {
        PhysicsBodyEntity body = nearest(source);
        if (body == null) {
            source.sendFailure(Component.literal("No physics body within " + (int) SEARCH_RADIUS + " blocks."));
            return 0;
        }
        body.resetOrientation();
        source.sendSuccess(() -> Component.literal("Body uprighted and stopped."), true);
        return 1;
    }

    private static int remove(CommandSourceStack source) {
        PhysicsBodyEntity body = nearest(source);
        if (body == null) {
            source.sendFailure(Component.literal("No physics body within " + (int) SEARCH_RADIUS + " blocks."));
            return 0;
        }
        body.discard();
        source.sendSuccess(() -> Component.literal("Body removed."), true);
        return 1;
    }

    private static int restore(CommandSourceStack source) {
        PhysicsBodyEntity body = nearest(source);
        if (body == null) {
            source.sendFailure(Component.literal("No physics body within " + (int) SEARCH_RADIUS + " blocks."));
            return 0;
        }
        boolean done = body.forceDisassemble();
        if (done) {
            source.sendSuccess(() -> Component.literal("Body restored to blocks."), true);
        } else {
            source.sendFailure(Component.literal("Could not map blocks (overlapping offsets). Try reset first."));
        }
        return done ? 1 : 0;
    }

    private static int setProp(CommandSourceStack source, String key, String selector, double value) {
        boolean tag = selector.startsWith("#");
        String target = tag ? selector.substring(1) : selector;
        ResourceLocation id;
        try {
            id = new ResourceLocation(target);
        } catch (Exception e) {
            source.sendFailure(Component.literal("Bad selector: " + selector));
            return 0;
        }
        if (!tag && ForgeRegistries.BLOCKS.getValue(id) == null) {
            source.sendFailure(Component.literal("Unknown block: " + id));
            return 0;
        }
        Double mass = key.equals("mass") ? value : null;
        Double friction = key.equals("friction") ? value : null;
        Double restitution = key.equals("restitution") ? value : null;
        BlockPhysicsProperties.addRuntimeOverride(
                new BlockPhysicsProperties.Override(1000, tag, id, mass, friction, restitution));
        source.sendSuccess(() -> Component.literal(
                key + " of " + selector + " set to " + value + " (runtime)"), true);
        return 1;
    }

    private static int clearProps(CommandSourceStack source) {
        BlockPhysicsProperties.clearRuntimeOverrides();
        source.sendSuccess(() -> Component.literal("Runtime physics overrides cleared."), true);
        return 1;
    }

    private static int reload(CommandSourceStack source) {
        MinecraftServer server = source.getServer();
        server.reloadResources(server.getPackRepository().getSelectedIds());
        source.sendSuccess(() -> Component.literal("Reloading datapacks (physics properties re-read)."), true);
        return 1;
    }
}
