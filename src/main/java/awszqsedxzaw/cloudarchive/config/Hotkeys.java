package awszqsedxzaw.cloudarchive.config;

import java.util.List;
import fi.dy.masa.malilib.config.options.ConfigHotkey;
import fi.dy.masa.malilib.hotkeys.KeybindSettings;

public final class Hotkeys {
    public static final ConfigHotkey OPEN_GUI = new ConfigHotkey(
            "openGuiMainMenu",
            "N",
            KeybindSettings.RELEASE_EXCLUSIVE,
            "Open the CloudArchive main menu");
    public static final List<ConfigHotkey> ALL = List.of(OPEN_GUI);

    private Hotkeys() {
    }
}
