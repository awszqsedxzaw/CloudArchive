package awszqsedxzaw.cloudarchive.input;

import java.util.List;
import awszqsedxzaw.cloudarchive.config.Hotkeys;
import fi.dy.masa.malilib.hotkeys.IHotkey;
import fi.dy.masa.malilib.hotkeys.IKeybindManager;
import fi.dy.masa.malilib.hotkeys.IKeybindProvider;

public final class InputHandler implements IKeybindProvider {
    public static final InputHandler INSTANCE = new InputHandler();
    private static final List<IHotkey> HOTKEYS = List.of(Hotkeys.OPEN_GUI);

    private InputHandler() {
    }

    @Override
    public void addKeysToMap(IKeybindManager manager) {
        for (IHotkey hotkey : HOTKEYS) {
            manager.addKeybindToMap(hotkey.getKeybind());
        }
    }

    @Override
    public void addHotkeys(IKeybindManager manager) {
        manager.addHotkeysForCategory("CloudArchive", "cloudarchive.hotkeys", HOTKEYS);
    }
}
