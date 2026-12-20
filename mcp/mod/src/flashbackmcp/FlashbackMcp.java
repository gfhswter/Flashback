package flashbackmcp;

import net.fabricmc.api.ClientModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FlashbackMcp implements ClientModInitializer {

    public static final Logger LOGGER = LoggerFactory.getLogger("FlashbackMCP");

    @Override
    public void onInitializeClient() {
        try {
            Game.register();
            Bridge.start();
        } catch (Throwable t) {
            // The game must start even when the bridge can't
            LOGGER.error("Unable to start the MCP bridge", t);
        }
    }
}
