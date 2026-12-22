package awszqsedxzaw.cloudarchive;

import net.fabricmc.api.ModInitializer;
import fi.dy.masa.malilib.event.InitializationHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CloudArchiveMod implements ModInitializer {
    public static final String MOD_ID = "cloudarchive";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        InitializationHandler.getInstance().registerInitializationHandler(new CloudArchiveInitHandler());
        LOGGER.info("CloudArchive initialized");
    }
}
