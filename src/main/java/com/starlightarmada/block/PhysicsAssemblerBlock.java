package com.starlightarmada.block;

import com.starlightarmada.StarlightArmada;
import com.starlightarmada.client.ClientHooks;
import com.starlightarmada.entity.PhysicsBodyEntity;
import com.starlightarmada.physics.BlockPhysicsProperties;
import com.starlightarmada.physics.BodyData;
import com.starlightarmada.registry.ModEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.List;

/**
 * Physics Assembler — the block that turns a single block into a physics
 * body (Create Aeronautics behaviour).
 *
 * <p>Placement: right-click a surface — the assembler attaches to it and
 * {@link #FACING} points away from the supporting block. The block it is
 * placed on is the "target block".</p>
 *
 * <p>Activation (hold right-click → lever GUI, a deployer, or a redstone
 * pulse):</p>
 * <ul>
 *   <li>Lever up — the single target block becomes a physics body and the
 *       assembler travels along with it (glue-free rule: exactly one block;
 *       super/honey glue groups arrive later).</li>
 *   <li>Lever up on an existing body — the normal blocks touching the body
 *       are added to it, so everything acts as a single object.</li>
 *   <li>Lever down on a body — disassemble (grid-align rules live in
 *       {@link PhysicsBodyEntity#tryDisassemble()}).</li>
 * </ul>
 */
public class PhysicsAssemblerBlock extends Block {

    /** Outward direction: away from the supporting (target) block. */
    public static final DirectionProperty FACING = DirectionalBlock.FACING;
    public static final BooleanProperty POWERED = BlockStateProperties.POWERED;

    /** Official per-assembly block limit (build in stages on top of it). */
    public static final int MAX_BLOCKS = 512;

    private static final VoxelShape SHAPE = Shapes.box(
            0.0D, 0.0D, 0.0D, 1.0D, 1.0625D, 1.0D);

    public PhysicsAssemblerBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any()
                .setValue(FACING, Direction.UP)
                .setValue(POWERED, false));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, POWERED);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        Direction face = context.getClickedFace();
        return defaultBlockState().setValue(FACING, face);
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPE;
    }

    @Override
    public VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return Shapes.block();
    }

    @Override
    public boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
        Direction facing = state.getValue(FACING);
        BlockPos supportPos = pos.relative(facing.getOpposite());
        BlockState support = level.getBlockState(supportPos);
        return support.isFaceSturdy(level, supportPos, facing);
    }

    // ------------------------------------------------------------------
    // Activation
    // ------------------------------------------------------------------

    @Override
    public InteractionResult use(BlockState state, Level level, BlockPos pos,
                                 Player player, InteractionHand hand, BlockHitResult hit) {
        if (player != null && player.isSpectator()) {
            return InteractionResult.PASS;
        }
        if (level.isClientSide) {
            ClientHooks.openBlockLever(pos);
            return InteractionResult.SUCCESS;
        }
        // Automation (deployers use a fake player): assemble immediately.
        if (player == null || player instanceof net.minecraftforge.common.util.FakePlayer) {
            activate(level, pos);
            return InteractionResult.CONSUME;
        }
        // Real players act through the lever GUI packet.
        return InteractionResult.CONSUME;
    }

    @Override
    public void neighborChanged(BlockState state, Level level, BlockPos pos,
                                Block fromBlock, BlockPos fromPos, boolean isMoving) {
        super.neighborChanged(state, level, pos, fromBlock, fromPos, isMoving);
        if (level.isClientSide) {
            return;
        }
        if (!state.canSurvive(level, pos)) {
            dropResources(state, level, pos);
            level.removeBlock(pos, false);
            return;
        }
        boolean powered = level.hasNeighborSignal(pos);
        if (powered && !state.getValue(POWERED)) {
            level.setBlock(pos, state.setValue(POWERED, true), 2);
            activate(level, pos);
        } else if (!powered && state.getValue(POWERED)) {
            level.setBlock(pos, state.setValue(POWERED, false), 2);
        }
    }

    /** True when a block may join a physics body at all. */
    public static boolean isMovable(BlockState state, BlockGetter level, BlockPos pos) {
        return !state.isAir()
                && state.getFluidState().isEmpty()
                && state.getDestroySpeed(level, pos) >= 0.0F;
    }

    /**
     * Assemble the single target block this assembler is attached to
     * (plus the assembler itself) into a physics body — or add them to a
     * touching body. Called by the lever GUI, deployers and redstone.
     */
    public static void activate(Level level, BlockPos pos) {
        if (level.isClientSide) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof PhysicsAssemblerBlock)) {
            return;
        }
        Direction facing = state.getValue(FACING);
        BlockPos targetPos = pos.relative(facing.getOpposite());
        BlockState targetState = level.getBlockState(targetPos);

        if (!isMovable(targetState, level, targetPos)) {
            level.playSound(null, pos, SoundEvents.LEVER_CLICK, SoundSource.BLOCKS, 0.8F, 0.6F);
            return;
        }

        // A body already touching the target block or the assembler absorbs
        // both: "add blocks to a physics block → act as a single object".
        List<PhysicsBodyEntity> touching = level.getEntitiesOfClass(PhysicsBodyEntity.class,
                new AABB(targetPos).inflate(1.0D, 1.0D, 1.0D),
                body -> (body.isAdjacentTo(targetPos) || body.isAdjacentTo(pos))
                        && !body.containsBlock(targetPos) && !body.containsBlock(pos));

        if (!touching.isEmpty()) {
            PhysicsBodyEntity main = touching.get(0);
            if (main.getBody().size() + 2 > MAX_BLOCKS) {
                announceLimit(level, pos);
                return;
            }
            main.absorb(targetPos, targetState, touching);
            main.absorb(pos, state, List.of());
            // Assembler first: removing the target would otherwise pop it off.
            level.removeBlock(pos, false);
            level.removeBlock(targetPos, false);
            level.playSound(null, pos, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS, 1.0F, 1.4F);
            return;
        }

        // Fresh body: the single target block is the anchor, the assembler
        // rides along at its offset (glue-free rule: exactly one block).
        int dx = pos.getX() - targetPos.getX();
        int dy = pos.getY() - targetPos.getY();
        int dz = pos.getZ() - targetPos.getZ();
        BodyData data = BodyData.of(List.of(
                entry(0, 0, 0, targetState, level, targetPos),
                entry(dx, dy, dz, state, level, pos)));
        PhysicsBodyEntity body = new PhysicsBodyEntity(ModEntities.PHYSICS_BODY.get(), level);
        body.placeAt(targetPos, data);
        // Assembler first: removing the target would otherwise pop it off.
        level.removeBlock(pos, false);
        level.removeBlock(targetPos, false);
        level.addFreshEntity(body);
        level.playSound(null, targetPos, SoundEvents.AMETHYST_BLOCK_PLACE, SoundSource.BLOCKS, 1.0F, 1.6F);
    }

    private static BodyData.Entry entry(int x, int y, int z, BlockState state, BlockGetter level, BlockPos worldPos) {
        return new BodyData.Entry(x, y, z, state,
                BlockPhysicsProperties.massOf(state, level, worldPos),
                BlockPhysicsProperties.restitutionOf(state, level, worldPos),
                BlockPhysicsProperties.frictionOf(state, level, worldPos));
    }

    private static void announceLimit(Level level, BlockPos pos) {
        Player nearest = level.getNearestPlayer(pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D,
                32.0D, entity -> true);
        if (nearest instanceof ServerPlayer serverPlayer) {
            serverPlayer.displayClientMessage(Component.translatable("starlightarmada.limit"), true);
        }
        level.playSound(null, pos, SoundEvents.LEVER_CLICK, SoundSource.BLOCKS, 0.8F, 0.6F);
    }
}
