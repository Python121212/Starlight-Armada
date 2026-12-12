package com.starlightarmada.client;

import com.starlightarmada.network.ModNetwork;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/**
 * The Physics Assembler lever ("Hold and drag to assemble"): a movable
 * indicator on a vertical track. Drag the lever UP to assemble / add
 * blocks, DOWN to disassemble. Works with mouse and touch drag.
 */
public class AssemblerLeverScreen extends Screen {

    private static final int TAP_THRESHOLD = 46;

    private final BlockPos pos;      // block mode (null for body mode)
    private final int entityId;      // body mode (< 0 for block mode)

    private double handleY;
    private boolean dragging;

    public AssemblerLeverScreen(BlockPos pos) {
        super(Component.translatable("starlightarmada.lever.title.block"));
        this.pos = pos;
        this.entityId = -1;
    }

    public AssemblerLeverScreen(int entityId) {
        super(Component.translatable("starlightarmada.lever.title.body"));
        this.pos = BlockPos.ZERO;
        this.entityId = entityId;
    }

    private boolean bodyMode() {
        return entityId >= 0;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(guiGraphics);
        int cx = width / 2;
        int cy = height / 2;

        // Panel
        guiGraphics.fill(cx - 112, cy - 84, cx + 112, cy + 74, 0xE61B1D22);
        guiGraphics.fill(cx - 110, cy - 82, cx + 110, cy + 72, 0xFF2E3138);

        // Title + hints
        guiGraphics.drawCenteredString(font, title, cx, cy - 72, 0xFFE8EAF0);
        String upKey = bodyMode()
                ? "starlightarmada.lever.hint.absorb"
                : "starlightarmada.lever.hint.assemble";
        guiGraphics.drawCenteredString(font, Component.translatable(upKey), cx, cy - 52, 0xFF9FD8FF);
        guiGraphics.drawCenteredString(font,
                Component.translatable("starlightarmada.lever.hint.disassemble"), cx, cy + 56, 0xFFFFB08A);

        // Lever track + knob
        guiGraphics.fill(cx - 6, cy - 44, cx + 6, cy + 44, 0xFF17181C);
        guiGraphics.fill(cx - 3, cy - 42, cx + 3, cy + 42, 0xFF4A4D52);
        int knobY = cy + (int) handleY;
        guiGraphics.fill(cx - 26, knobY - 9, cx + 26, knobY + 9, 0xFF55585E);
        guiGraphics.fill(cx - 24, knobY - 7, cx + 24, knobY + 7, 0xFF8F9299);
        guiGraphics.fill(cx - 24, knobY - 7, cx + 24, knobY - 3, 0xFFB9BCC2);

        super.render(guiGraphics, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        int cx = width / 2;
        int cy = height / 2;
        if (Math.abs(mouseX - cx) <= 34.0D && Math.abs(mouseY - (cy + handleY)) <= 18.0D) {
            dragging = true;
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (dragging) {
            handleY = Mth.clamp(mouseY - (height / 2.0D), -60.0D, 60.0D);
            if (handleY <= -TAP_THRESHOLD) {
                fire(true);
            } else if (handleY >= TAP_THRESHOLD) {
                fire(false);
            }
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        dragging = false;
        if (Math.abs(handleY) < TAP_THRESHOLD) {
            handleY = 0.0D;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    private void fire(boolean up) {
        dragging = false;
        if (bodyMode()) {
            ModNetwork.sendToServer(new ModNetwork.AssemblerActionMessage(
                    up ? ModNetwork.ACTION_ABSORB : ModNetwork.ACTION_DISASSEMBLE,
                    BlockPos.ZERO, entityId));
        } else if (up) {
            ModNetwork.sendToServer(new ModNetwork.AssemblerActionMessage(
                    ModNetwork.ACTION_ASSEMBLE, pos, entityId));
        }
        onClose();
    }
}
