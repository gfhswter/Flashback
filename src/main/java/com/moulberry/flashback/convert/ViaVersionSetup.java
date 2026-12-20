package com.moulberry.flashback.convert;

import com.viaversion.viaversion.ViaAPIBase;
import com.viaversion.viaversion.ViaManagerImpl;
import com.viaversion.viaversion.api.Via;
import com.viaversion.viaversion.api.configuration.ViaVersionConfig;
import com.viaversion.viaversion.api.connection.UserConnection;
import com.viaversion.viaversion.api.platform.ViaInjector;
import com.viaversion.viaversion.api.platform.ViaPlatform;
import com.viaversion.viaversion.api.platform.ViaPlatformLoader;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import com.viaversion.viaversion.commands.ViaCommandHandler;
import com.viaversion.viaversion.configuration.AbstractViaConfig;
import com.viaversion.viaversion.libs.gson.JsonObject;
import com.viaversion.viaversion.protocol.ProtocolManagerImpl;
import io.netty.buffer.ByteBuf;

import java.io.File;
import java.nio.file.Path;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.logging.Logger;

/**
 * ViaVersion started as a plain library (no server, no network), only to rewrite recorded packets from an older
 * protocol to the current one. Mirrors what ViaLoader does for standalone use.
 */
public final class ViaVersionSetup {

    private static boolean initialized = false;

    private ViaVersionSetup() {
    }

    public static synchronized void ensureInitialized(Path dataFolder) {
        if (initialized) {
            return;
        }
        Platform platform = new Platform(dataFolder.toFile());
        ViaManagerImpl manager = ViaManagerImpl.builder()
            .platform(platform)
            .injector(new Injector())
            .loader(ViaPlatformLoader.NOOP)
            .commandHandler(new ViaCommandHandler(false))
            .build();
        Via.init(manager);
        Via.getConfig().reload();
        manager.init();
        manager.onServerLoaded();
        manager.getProtocolManager().setMaxProtocolPathSize(Integer.MAX_VALUE);
        manager.getProtocolManager().setMaxPathDeltaIncrease(-1);
        ((ProtocolManagerImpl) manager.getProtocolManager()).refreshVersions();
        initialized = true;
    }

    /**
     * Stops ViaVersion's executor threads ("Via Async Scheduler"/"Via Async Task"), which are not daemons and would
     * keep the game process alive after it closes.
     */
    public static synchronized void shutdown() {
        if (!initialized) {
            return;
        }
        try {
            Via.getManager().getScheduler().shutdown();
        } catch (Throwable t) {
            Logger.getLogger("Flashback/ViaVersion").warning("Failed to stop the ViaVersion scheduler: " + t);
        }
    }

    private static final class Platform implements ViaPlatform<UserConnection> {
        private final Logger logger = Logger.getLogger("Flashback/ViaVersion");
        private final File dataFolder;
        private final AbstractViaConfig config;
        private final Api api = new Api();

        Platform(File dataFolder) {
            this.dataFolder = dataFolder;
            this.dataFolder.mkdirs();
            this.config = new Config(new File(dataFolder, "viaversion.yml"), this.logger);
        }

        @Override
        public Logger getLogger() {
            return this.logger;
        }

        @Override
        public String getPlatformName() {
            return "Flashback";
        }

        @Override
        public String getPlatformVersion() {
            return "replay-converter";
        }

        @Override
        public boolean isProxy() {
            return true;
        }

        @Override
        public Api getApi() {
            return this.api;
        }

        @Override
        public ViaVersionConfig getConf() {
            return this.config;
        }

        @Override
        public File getDataFolder() {
            return this.dataFolder;
        }

        @Override
        public boolean hasPlugin(String name) {
            return false;
        }

        @Override
        public boolean couldBeReloading() {
            return false;
        }
    }

    private static final class Config extends AbstractViaConfig {
        Config(File file, Logger logger) {
            super(file, logger);
        }

        @Override
        public boolean isCheckForUpdates() {
            return false;
        }

        @Override
        public boolean logEntityDataErrors() {
            return false;
        }

        @Override
        public boolean logOtherConversionWarnings() {
            return false;
        }

        @Override
        public boolean logTextComponentConversionErrors() {
            return false;
        }
    }

    private static final class Api extends ViaAPIBase<UserConnection> {
        @Override
        public ProtocolVersion getPlayerProtocolVersion(UserConnection connection) {
            return connection.getProtocolInfo().protocolVersion();
        }

        @Override
        public void sendRawPacket(UserConnection connection, ByteBuf packet) {
            connection.scheduleSendRawPacket(packet);
        }
    }

    private static final class Injector implements ViaInjector {
        @Override
        public void inject() {
        }

        @Override
        public void uninject() {
        }

        @Override
        public ProtocolVersion getServerProtocolVersion() {
            return this.getServerProtocolVersions().first();
        }

        @Override
        public SortedSet<ProtocolVersion> getServerProtocolVersions() {
            return new TreeSet<>(ProtocolVersion.getProtocols());
        }

        @Override
        public JsonObject getDump() {
            return new JsonObject();
        }
    }

}
