package awszqsedxzaw.cloudarchive.gui;

import fi.dy.masa.malilib.gui.GuiBase;
import net.minecraft.client.gui.DrawContext;

public final class GuiMainMenu extends GuiBase {
    private static final int CONTENT_WIDTH = 420;
    private static final int CONTENT_HEIGHT = 240;
    private static final int BORDER_COLOR = 0xFF626262;

    public GuiMainMenu() {
        this.title = "CloudArchive";
    }

    @Override
    protected void drawContents(DrawContext drawContext, int mouseX, int mouseY, float partialTicks) {
        int panelWidth = Math.min(CONTENT_WIDTH, this.width - 32);
        int panelHeight = Math.min(CONTENT_HEIGHT, this.height - 56);
        int left = (this.width - panelWidth) / 2;
        int top = Math.max(34, (this.height - panelHeight) / 2);

        drawContext.fill(left, top, left + panelWidth, top + 1, BORDER_COLOR);
        drawContext.fill(left, top + panelHeight - 1, left + panelWidth, top + panelHeight, BORDER_COLOR);
        drawContext.fill(left, top, left + 1, top + panelHeight, BORDER_COLOR);
        drawContext.fill(left + panelWidth - 1, top, left + panelWidth, top + panelHeight, BORDER_COLOR);
    }
}
