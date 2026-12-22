package awszqsedxzaw.cloudarchive;

import net.minecraft.client.MinecraftClient;
import awszqsedxzaw.cloudarchive.config.CloudArchiveConfig;
import awszqsedxzaw.cloudarchive.config.Hotkeys;
import awszqsedxzaw.cloudarchive.gui.GuiMainMenu;
import awszqsedxzaw.cloudarchive.input.InputHandler;
import awszqsedxzaw.cloudarchive.client.ArchiveClientService;
import fi.dy.masa.malilib.config.ConfigManager;
import fi.dy.masa.malilib.event.InputEventHandler;
import fi.dy.masa.malilib.interfaces.IInitializationHandler;

public final class CloudArchiveInitHandler implements IInitializationHandler {
    @Override
    public void registerModHandlers() {
        ArchiveClientService.register();
        ConfigManager.getInstance().registerConfigHandler(
                CloudArchiveMod.MOD_ID, new CloudArchiveConfig());
        InputEventHandler.getKeybindManager().registerKeybindProvider(InputHandler.INSTANCE);
        Hotkeys.OPEN_GUI.getKeybind().setCallback((action, key) -> {
            MinecraftClient.getInstance().setScreen(new GuiMainMenu());
            return true;
        });
    }
}
