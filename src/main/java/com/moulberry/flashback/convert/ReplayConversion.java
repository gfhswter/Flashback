package com.moulberry.flashback.convert;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.moulberry.flashback.Flashback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;
import org.jetbrains.annotations.Nullable;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Converting older replays from inside the game (replay list, DevBridge). One conversion at a time. */
public final class ReplayConversion {

    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static volatile String status = "idle";
    private static volatile float progress = 0f;
    private static volatile ReplayProtocolConverter.Result lastResult = null;
    private static volatile String lastError = null;

    private ReplayConversion() {
    }

    public static ReplayProtocolConverter.Target currentTarget() {
        return new ReplayProtocolConverter.Target(SharedConstants.getProtocolVersion(),
            SharedConstants.getCurrentVersion().dataVersion().version(), FabricLoader.getInstance().getRawGameVersion());
    }

    public static boolean canConvert(int protocolVersion) {
        try {
            return ReplayProtocolConverter.canConvert(protocolVersion, SharedConstants.getProtocolVersion());
        } catch (Throwable t) {
            return false;
        }
    }

    public static Path viaDataFolder() {
        return FabricLoader.getInstance().getConfigDir().resolve("flashback").resolve("viaversion");
    }

    /** Next to the original inside the replay folder; a file from elsewhere (e.g. Lunar's folder) goes into it. */
    public static Path defaultOutput(Path input) {
        Path folder = Flashback.getReplayFolder().toAbsolutePath().normalize();
        Path absolute = input.toAbsolutePath().normalize();
        Path base = absolute.startsWith(folder) ? absolute : folder.resolve(input.getFileName().toString());
        return ReplayProtocolConverter.defaultOutput(base, currentTarget().versionName());
    }

    /** The id of the copy that converting the recording with this id gives. */
    public static java.util.UUID copyId(java.util.UUID original) {
        return ReplayProtocolConverter.convertedUuid(original.toString(), SharedConstants.getProtocolVersion());
    }

    /** The replay's recorded protocol and version name, or null when it is not a readable Flashback replay. */
    public static @Nullable ReplayVersion readVersion(Path replay) {
        try (ZipFile zip = new ZipFile(replay.toFile())) {
            ZipEntry entry = zip.getEntry("metadata.json");
            if (entry == null) {
                return null;
            }
            try (InputStream in = zip.getInputStream(entry)) {
                JsonObject meta = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                int protocol = meta.has("protocol_version") ? meta.get("protocol_version").getAsInt() : 0;
                String name = meta.has("version_string") ? meta.get("version_string").getAsString() : null;
                return new ReplayVersion(protocol, name);
            }
        } catch (Exception e) {
            return null;
        }
    }

    public record ReplayVersion(int protocol, @Nullable String name) {
        /** Recorded on another version that can be converted (protocol 0 = an old replay without the field). */
        public boolean needsConversion() {
            return this.protocol != 0 && this.protocol != SharedConstants.getProtocolVersion() && canConvert(this.protocol);
        }
    }

    public static boolean isRunning() {
        return RUNNING.get();
    }

    public static String status() {
        return status;
    }

    public static float progress() {
        return progress;
    }

    public static ReplayProtocolConverter.Result lastResult() {
        return lastResult;
    }

    public static String lastError() {
        return lastError;
    }

    /** Starts converting in the background; fails at once when another conversion runs. */
    public static CompletableFuture<ReplayProtocolConverter.Result> start(Path input, Path output) {
        if (!RUNNING.compareAndSet(false, true)) {
            return CompletableFuture.failedFuture(new IllegalStateException("Another replay is being converted"));
        }
        status = "starting";
        progress = 0f;
        lastError = null;
        CompletableFuture<ReplayProtocolConverter.Result> future = new CompletableFuture<>();
        Thread thread = new Thread(() -> {
            try {
                ReplayProtocolConverter.Result result = ReplayProtocolConverter.convert(input, output, currentTarget(),
                    viaDataFolder(), (fraction, stage) -> {
                        progress = fraction;
                        status = stage;
                    });
                lastResult = result;
                status = "done";
                Flashback.LOGGER.info("Converted replay {} (protocol {}) to {}: {} packets, {} dropped, {} added, {} chunks ({} failed)",
                    input.getFileName(), result.sourceProtocol(), result.output().getFileName(), result.packets(),
                    result.dropped(), result.added(), result.chunks(), result.failedChunks());
                for (String warning : result.warnings()) {
                    Flashback.LOGGER.warn("Replay conversion: {}", warning);
                }
                future.complete(result);
            } catch (Throwable t) {
                lastError = String.valueOf(t);
                status = "failed";
                Flashback.LOGGER.error("Failed to convert replay {}", input, t);
                future.completeExceptionally(t);
            } finally {
                RUNNING.set(false);
            }
        }, "Flashback replay converter");
        thread.setDaemon(true);
        thread.start();
        return future;
    }

}
