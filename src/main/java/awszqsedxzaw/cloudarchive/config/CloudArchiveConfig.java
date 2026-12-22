package awszqsedxzaw.cloudarchive.config;

import java.io.File;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import awszqsedxzaw.cloudarchive.CloudArchiveMod;
import fi.dy.masa.malilib.config.ConfigUtils;
import fi.dy.masa.malilib.config.IConfigHandler;
import fi.dy.masa.malilib.util.FileUtils;
import fi.dy.masa.malilib.util.JsonUtils;

public final class CloudArchiveConfig implements IConfigHandler {
    private static final String CONFIG_FILE_NAME = CloudArchiveMod.MOD_ID + ".json";

    @Override
    public void load() {
        File configFile = new File(FileUtils.getConfigDirectory(), CONFIG_FILE_NAME);
        if (!configFile.isFile() || !configFile.canRead()) {
            return;
        }

        JsonElement element = JsonUtils.parseJsonFile(configFile);
        if (element != null && element.isJsonObject()) {
            ConfigUtils.readConfigBase(element.getAsJsonObject(), "Hotkeys", Hotkeys.ALL);
        }
    }

    @Override
    public void save() {
        File configDirectory = FileUtils.getConfigDirectory();
        if (!configDirectory.exists() && !configDirectory.mkdirs()) {
            CloudArchiveMod.LOGGER.warn("Could not create config directory {}", configDirectory);
            return;
        }

        JsonObject root = new JsonObject();
        ConfigUtils.writeConfigBase(root, "Hotkeys", Hotkeys.ALL);
        JsonUtils.writeJsonToFile(root, new File(configDirectory, CONFIG_FILE_NAME));
    }
}
