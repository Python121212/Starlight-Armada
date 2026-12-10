package com.starlightarmada.client;

import com.starlightarmada.entity.PhysicsBodyEntity;
import com.starlightarmada.physics.BodyData;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;

/**
 * Renders a physics body by drawing every block of the cluster at its
 * offset from the entity position. The body has no rotation yet (M1);
 * blocks stay axis-aligned.
 */
public class PhysicsBodyRenderer extends EntityRenderer<PhysicsBodyEntity> {

    private final BlockRenderDispatcher blockRenderer;

    public PhysicsBodyRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.blockRenderer = context.getBlockRenderDispatcher();
        this.shadowRadius = 0.4F;
    }

    @Override
    public void render(PhysicsBodyEntity entity, float entityYaw, float partialTick,
                       PoseStack poseStack, MultiBufferSource buffers, int packedLight) {
        for (BodyData.Entry entry : entity.getRenderEntries()) {
            poseStack.pushPose();
            // Block models span (0,0,0)-(1,1,1); entry offsets are block centers.
            poseStack.translate(entry.x() - 0.5D, entry.y() - 0.5D, entry.z() - 0.5D);
            blockRenderer.renderSingleBlock(entry.state(), poseStack, buffers, packedLight, OverlayTexture.NO_OVERLAY);
            poseStack.popPose();
        }
    }

    @Override
    public ResourceLocation getTextureLocation(PhysicsBodyEntity entity) {
        return InventoryMenu.BLOCK_ATLAS;
    }
}
