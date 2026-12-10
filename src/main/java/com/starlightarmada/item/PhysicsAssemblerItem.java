package com.starlightarmada.item;

import com.starlightarmada.entity.PhysicsBodyEntity;
import com.starlightarmada.physics.BodyData;
import com.starlightarmada.registry.ModEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import java.util.List;

/**
 * Physics Assembler — turns blocks into physics bodies and back.
 *
 * <p>Usage (mirrors the Create Aeronautics Physics Assembler behaviour):</p>
 * <ul>
 *   <li>Right-click a block → it becomes a physics body (falls, can be pushed).</li>
 *   <li>Right-click a block that touches an existing body → the block joins
 *       that body (multiple bodies bridged by one block merge into one).</li>
 *   <li>Right-click a physics body while holding this item → it turns back
 *       into normal blocks.</li>
 * </ul>
 */
public class PhysicsAssemblerItem extends Item {

    public PhysicsAssemblerItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Level level = context.getLevel();
        BlockPos pos = context.getClickedPos();
        Player player = context.getPlayer();

        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }

        BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return InteractionResult.PASS;
        }

        // Merge into any body already touching this position.
        List<PhysicsBodyEntity> touching = level.getEntitiesOfClass(PhysicsBodyEntity.class,
                new AABB(pos).inflate(1.0D), body -> body.isAdjacentTo(pos) && !body.containsBlock(pos));

        if (!touching.isEmpty()) {
            PhysicsBodyEntity main = touching.get(0);
            main.absorb(pos, state, touching);
            level.removeBlock(pos, false);
            level.playSound(null, pos, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS, 1.0F, 1.4F);
            swingHand(player, context.getHand());
            return InteractionResult.CONSUME;
        }

        // Otherwise: create a fresh physics body from this single block.
        PhysicsBodyEntity body = new PhysicsBodyEntity(ModEntities.PHYSICS_BODY.get(), level);
        body.placeAt(pos, BodyData.single(state, level, pos));
        level.removeBlock(pos, false);
        level.addFreshEntity(body);
        level.playSound(null, pos, SoundEvents.AMETHYST_BLOCK_PLACE, SoundSource.BLOCKS, 1.0F, 1.6F);
        swingHand(player, context.getHand());
        return InteractionResult.CONSUME;
    }

    private static void swingHand(Player player, InteractionHand hand) {
        if (player != null) {
            player.swing(hand);
        }
    }
}
